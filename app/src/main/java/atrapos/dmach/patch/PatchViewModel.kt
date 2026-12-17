package atrapos.dmach.patch

import android.net.Uri
import androidx.lifecycle.viewModelScope
import atrapos.dmach.StateViewModel
import atrapos.dmach.data.InstrumentPreset
import atrapos.dmach.db.InstrumentRepository
import atrapos.dmach.db.PatchRepository
import atrapos.dmach.patch.state.Action
import atrapos.dmach.patch.state.ErrorResult
import atrapos.dmach.patch.state.FileErrorAction
import atrapos.dmach.patch.state.ImportInstrumentAction
import atrapos.dmach.patch.state.ImportPatchAction
import atrapos.dmach.patch.state.LoadAction
import atrapos.dmach.patch.state.PatchProcessor
import atrapos.dmach.patch.state.PatchStateReducer
import atrapos.dmach.patch.state.Result
import atrapos.dmach.patch.state.ViewState
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

@HiltViewModel
class PatchViewModel @Inject constructor(
    processor: PatchProcessor,
    private val repository: PatchRepository,
    private val patchFiles: PatchFiles,
    private val instruments: InstrumentRepository
) : StateViewModel<Action, Result, ViewState>(
    processor = processor,
    reducer = PatchStateReducer,
    onError = { ErrorResult(it) },
    startViewState = ViewState(),
    LoadAction
) {
    private val completeEntries by lazy { repository.presetEntries() }

    fun patches(bank: String): Flow<List<PresetEntry>> = if (InstrumentPreset.isInstrumentBank(bank)) {
        instruments.entries(bank)
    } else {
        completeEntries
    }

    fun importPatch(uri: Uri) = transfer {
        when (val document = patchFiles.readDocument(uri)) {
            is PresetDocument.Complete -> onAction(ImportPatchAction(document.patch))
            is PresetDocument.Instrument -> onAction(ImportInstrumentAction(document.preset))
        }
    }

    fun exportPatch(destination: Uri, snapshot: String?) = transfer {
        patchFiles.copyExport(checkNotNull(snapshot) { "Export snapshot is unavailable" }, destination)
    }

    suspend fun prepareDocument(title: String, bank: String): File {
        val patch = repository.unsavedPatch()
        val name = title.trim().ifBlank { patch.title }
        return if (InstrumentPreset.isInstrumentBank(bank)) {
            patchFiles.snapshot(InstrumentPreset.capture(patch, name, bank))
        } else {
            patchFiles.snapshot(patch.copy(title = name))
        }
    }

    suspend fun shareUri(snapshot: File) = patchFiles.shareUri(snapshot)

    private fun transfer(block: suspend () -> Unit) = viewModelScope.launch {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            onAction(FileErrorAction(error))
        }
    }
}
