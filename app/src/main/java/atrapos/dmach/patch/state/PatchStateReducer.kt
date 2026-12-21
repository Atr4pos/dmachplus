package atrapos.dmach.patch.state

import atrapos.dmach.data.InstrumentLfoCapacityException
import atrapos.dmach.util.logError

object PatchStateReducer : (ViewState, Result) -> ViewState {
    override fun invoke(previousState: ViewState, result: Result): ViewState = when (result) {
        BrowserUnavailable -> previousState.copy(bankReady = false, loadFailed = true)
        is SnapshotResult -> previousState.copy(snapshotFailed = result.failed)
        is StoredImportIssue -> previousState.copy(
            showError = true,
            storedImport = result,
            bankFilter = result.bank,
            title = if (result.recalled) result.title else previousState.title,
            importRevision = previousState.importRevision + 1,
            pendingSaveBank = null,
            loadTarget = "",
            showUnsavedChanges = false,
            showOverwrite = false
        )
        is ImportInstrumentResult -> previousState.copy(
            title = result.title,
            importRevision = previousState.importRevision + 1,
            bankFilter = result.bank,
            showUnsavedChanges = false,
            loadTarget = "",
            pendingSaveBank = null
        )
        is ImportPatchResult -> previousState.copy(
            bankFilter = "User",
            finish = result.workingBank == null,
            loadTarget = result.title,
            loadTargetBank = "User",
            pendingSaveBank = result.workingBank,
            showUnsavedChanges = result.workingBank != null
        )
        is ErrorResult -> {
            logError("PatchStateReducer", "ErrorResult", result.error)
            previousState.copy(
                finish = false,
                showError = true,
                lfoSlotsRequired = (result.error as? InstrumentLfoCapacityException)?.required,
                lfoSlotsAvailable = (result.error as? InstrumentLfoCapacityException)?.available,
                showUnsavedChanges = false,
                showOverwrite = false,
                showDelete = false
            )
        }
        is UnsavedChangesResult -> previousState.copy(
            showOverwrite = false,
            loadTarget = result.target,
            loadTargetBank = result.targetBank,
            pendingSaveBank = result.workingBank,
            showUnsavedChanges = true
        )
        SaveBeforeLoadResult -> previousState.copy(showUnsavedChanges = false)
        is LoadResult -> previousState.copy(
            title = result.title,
            bankFilter = result.bankFilter,
            loadFailed = false,
            snapshotFailed = result.snapshotFailed,
            bankReady = true
        )
        is BankFilterResult -> previousState.copy(bankFilter = result.filter)
        DismissResult -> previousState.copy(
            pendingSaveBank = null,
            showError = false,
            storedImport = null,
            lfoSlotsRequired = null,
            lfoSlotsAvailable = null,
            loadTarget = "",
            loadTargetBank = "User",
            showUnsavedChanges = false,
            showDelete = false,
            showOverwrite = false
        )
        ConfirmOverwriteResult -> previousState.copy(
            finish = true,
            showOverwrite = false
        )
        is ConfirmDeleteResult -> {
            val state = if (result.cancelPending) invoke(previousState, DismissResult) else previousState
            state.copy(showDelete = false, title = result.title)
        }
        is SavePatchResult -> previousState.copy(
            finish = !result.showOverwrite,
            showOverwrite = result.showOverwrite,
            overwriteBank = result.bank,
            title = result.title
        )
        is DeletePatchResult -> previousState.copy(
            showDelete = true,
            deleteBank = result.bank,
            deleteTitle = result.deleteTitle
        )
        SelectPatchResult -> previousState.copy(
            finish = true
        )
    }
}
