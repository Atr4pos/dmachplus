package atrapos.dmach.patch.state

sealed class Result

data class ImportInstrumentResult(
    val title: String,
    val bank: String
) : Result()

data class ImportPatchResult(
    val title: String,
    val workingBank: String?
) : Result()

data class ErrorResult(
    val error: Throwable
) : Result()

data class LoadResult(
    val title: String,
    val bankFilter: String = "User",
    val snapshotFailed: Boolean = false
) : Result()

data object BrowserUnavailable : Result()
data class SnapshotResult(
    val failed: Boolean
) : Result()

data class StoredImportIssue(
    val title: String,
    val bank: String,
    val error: Exception,
    val recalled: Boolean = false,
    val preferenceFailed: Boolean = false
) : Result()

data object DismissResult : Result()

data object ConfirmOverwriteResult : Result()

data class ConfirmDeleteResult(
    val title: String,
    val cancelPending: Boolean = false
) : Result()

data class SavePatchResult(
    val showOverwrite: Boolean,
    val title: String,
    val bank: String = "User"
) : Result()

data class DeletePatchResult(
    val deleteTitle: String,
    val bank: String = "User"
) : Result()

data object SelectPatchResult : Result()

data class UnsavedChangesResult(
    val target: String,
    val targetBank: String = "User",
    val workingBank: String = "User"
) : Result()

data class BankFilterResult(
    val filter: String
) : Result()

data object SaveBeforeLoadResult : Result()
