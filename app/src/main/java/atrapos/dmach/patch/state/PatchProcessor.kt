package atrapos.dmach.patch.state

import atrapos.dmach.data.InstrumentPreset
import atrapos.dmach.db.InstrumentRepository
import atrapos.dmach.db.PatchBank
import atrapos.dmach.db.PatchRepository
import atrapos.dmach.playback.PlaybackController
import atrapos.dmach.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapConcat
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

class PatchProcessor(
    private val patchRepository: PatchRepository,
    private val settingsRepository: SettingsRepository? = null,
    private val instruments: InstrumentRepository? = null,
    private val initialBank: String? = null,
    private val playbackController: PlaybackController? = null
) : (Flow<Action>) -> Flow<Result> {

    private var pendingLoad: Pair<String, String>? = null
    private data class OverwriteTarget(
        val title: String,
        val bank: String,
        val instrument: InstrumentPreset?
    )

    private var pendingOverwrite: OverwriteTarget? = null
    private var pendingDelete: DeletePatchAction? = null

    // Preset operations are finite. Keep pending confirmation state and its
    // corresponding repository operation in the order received from the UI.
    override fun invoke(actions: Flow<Action>): Flow<Result> = actions.flatMapConcat(::processAction)

    private fun processAction(action: Action): Flow<Result> = when (action) {
        is FileErrorAction -> flowOf(ErrorResult(action.error))
        is ImportInstrumentAction -> flowOf(action).computeResult {
            val imported = checkNotNull(instruments).importPreset(action.preset)
            pendingLoad = null
            pendingOverwrite = null
            var recalled = false
            try {
                patchRepository.recallInstrument(imported)
                recalled = true
                settingsRepository?.updatePresetBankFilter(imported.bank)
                ImportInstrumentResult(imported.title, imported.bank)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                StoredImportIssue(imported.title, imported.bank, error, recalled)
            }
        }
        is ImportPatchAction -> flowOf(action).computeResult {
            val title = patchRepository.importPatch(action.patch)
            pendingLoad = null
            pendingOverwrite = null
            var preferenceSaved = false
            try {
                settingsRepository?.updatePresetBankFilter("User")
                preferenceSaved = true
                val workingBank = requestSelection(title, "User")
                ImportPatchResult(title, workingBank)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                StoredImportIssue(title, "User", error, preferenceFailed = !preferenceSaved)
            }
        }
        is DiscardChangesAction -> if (pendingLoad == (action.title to action.bank)) {
            flowOf(action).computeResult {
                selectPatchOrThrow(action.title, action.bank)
                pendingLoad = null
                SelectPatchResult
            }
        } else {
            emptyFlow()
        }
        is SaveBeforeLoadAction -> if (pendingLoad == (action.title to action.bank)) {
            flowOf(SaveBeforeLoadResult)
        } else {
            emptyFlow()
        }
        LoadAction -> load(flowOf(LoadAction))
        RetrySnapshotAction -> flowOf(action).computeResult { SnapshotResult(!snapshot()) }
        is ChangeBankFilterAction -> flowOf(action).computeResult {
            settingsRepository?.updatePresetBankFilter(action.filter)
            BankFilterResult(action.filter)
        }
        DismissAction -> dismiss(flowOf(DismissAction))
        is ConfirmOverwriteAction -> confirmOverwrite(action)
        is ConfirmDeleteAction -> confirmDelete(action)
        is SavePatchAction -> savePatch(flowOf(action))
        is DeletePatchAction -> deletePatch(flowOf(action))
        is SelectPatchAction -> selectPatch(flowOf(action))
    }

    private suspend fun snapshot(): Boolean = try {
        patchRepository.snapshotWorkingPatch()
        true
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        false
    }

    private val load: (Flow<LoadAction>) -> Flow<Result> = { actions ->
        actions.map {
            try {
                val bank = initialBank ?: (settingsRepository?.settings?.first()?.presetBankFilter ?: "User")
                    .takeIf { it in setOf("Factory", "User") } ?: "User"
                val copied = snapshot()
                // A failed cold database open may have no draft to await.
                val patch = patchRepository.workingPatch ?: return@map BrowserUnavailable
                LoadResult(patch.title, bank, snapshotFailed = !copied)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                BrowserUnavailable
            }
        }
    }

    private val dismiss: (Flow<DismissAction>) -> Flow<Result> = { actions ->
        actions
            .computeResult {
                pendingLoad = null
                pendingOverwrite = null
                pendingDelete = null
                DismissResult
            }
    }

    private fun confirmOverwrite(action: ConfirmOverwriteAction): Flow<Result> {
        val target = pendingOverwrite ?: return emptyFlow()
        if (target.title != action.title || target.bank != action.bank) return emptyFlow()
        pendingOverwrite = null
        return flowOf(target).computeResult {
            if (it.instrument != null) {
                check(checkNotNull(instruments).save(it.instrument, overwrite = true)) { "Preset overwrite failed" }
            } else {
                check(patchRepository.replacePatch(it.title, it.bank) > 0) { "Preset overwrite failed" }
                updatePlaybackInfo()
            }
            finishPendingLoad() ?: ConfirmOverwriteResult
        }
    }

    private fun confirmDelete(action: ConfirmDeleteAction): Flow<Result> {
        val target = pendingDelete ?: return emptyFlow()
        if (target.title != action.title || target.bank != action.bank) return emptyFlow()
        pendingDelete = null
        return flowOf(target).computeResult {
            val source = patchRepository.draftRevision
            val deleted = if (InstrumentPreset.isInstrumentBank(it.bank)) {
                checkNotNull(instruments).delete(it.bank, it.title)
            } else {
                patchRepository.deletePatch(it.title, it.bank)
            }
            check(deleted > 0) { "Preset deletion failed" }
            val cancelPending = source != patchRepository.draftRevision || pendingLoad == (it.title to it.bank)
            if (cancelPending) {
                pendingLoad = null
                pendingOverwrite = null
            }
            ConfirmDeleteResult(patchRepository.unsavedPatch().title, cancelPending)
        }
    }

    private val savePatch: (Flow<SavePatchAction>) -> Flow<Result> = { actions ->
        actions
            .computeResult { action ->
                check(!action.beforeLoad || pendingLoad != null) { "Save destination changed" }
                // Saving before a pending load belongs to the working preset,
                // regardless of which bank the browser currently displays.
                val bank = if (pendingLoad != null) patchRepository.unsavedPatch().bank else action.bank
                val saveTitle = PatchBank.saveTitle(action.title, bank)
                val instrument = if (InstrumentPreset.isInstrumentBank(bank)) {
                    InstrumentPreset.capture(patchRepository.unsavedPatch(), saveTitle, bank)
                } else {
                    null
                }
                val saved = if (instrument != null) {
                    checkNotNull(instruments).save(instrument)
                } else {
                    patchRepository.insertPatch(saveTitle, bank)
                }
                pendingOverwrite = if (saved) null else OverwriteTarget(saveTitle, bank, instrument)
                if (saved && instrument == null) updatePlaybackInfo()
                if (saved) finishPendingLoad()?.let { return@computeResult it }
                SavePatchResult(!saved, saveTitle, bank)
            }
    }

    private val deletePatch: (Flow<DeletePatchAction>) -> Flow<Result> = { actions ->
        actions
            .computeResult { action ->
                pendingDelete = action
                DeletePatchResult(action.title, action.bank)
            }
    }

    private val selectPatch: (Flow<SelectPatchAction>) -> Flow<Result> = { actions ->
        actions
            .computeResult { action ->
                if (InstrumentPreset.isInstrumentBank(action.bank)) {
                    patchRepository.recallInstrument(checkNotNull(instruments).find(action.bank, action.title))
                    SelectPatchResult
                } else {
                    val workingBank = requestSelection(action.title, action.bank)
                    if (workingBank == null) {
                        SelectPatchResult
                    } else {
                        UnsavedChangesResult(action.title, action.bank, workingBank)
                    }
                }
            }
    }

    private suspend fun requestSelection(title: String, bank: String): String? {
        val workingBank = patchRepository.selectIfClean(title, bank)
        pendingLoad = if (workingBank == null) null else title to bank
        return workingBank
    }

    private suspend fun updatePlaybackInfo() {
        patchRepository.workingPatch?.let { playbackController?.updateInfo(it.title, it.tempo) }
    }

    // A final machine edit may have arrived just after the save committed.
    private suspend fun finishPendingLoad(): UnsavedChangesResult? {
        val (title, bank) = pendingLoad ?: return null
        val workingBank = requestSelection(title, bank) ?: return null
        return UnsavedChangesResult(title, bank, workingBank)
    }

    private suspend fun selectPatchOrThrow(title: String, bank: String) {
        check(patchRepository.selectPatch(title, bank) > 0) { "Preset not found: $bank/$title" }
    }

    private fun <T> Flow<T>.computeResult(mapper: suspend (T) -> Result): Flow<Result> = map { action ->
        try {
            mapper(action)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ErrorResult(error)
        }
    }
}
