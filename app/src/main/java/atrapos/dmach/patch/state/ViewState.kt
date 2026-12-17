package atrapos.dmach.patch.state

data class ViewState(
    val finish: Boolean = false,
    val showError: Boolean = false,
    val lfoSlotsRequired: Int? = null,
    val lfoSlotsAvailable: Int? = null,
    val loadTarget: String = "",
    val loadTargetBank: String = "User",
    val pendingSaveBank: String? = null,
    val showUnsavedChanges: Boolean = false,
    val showDelete: Boolean = false,
    val showOverwrite: Boolean = false,
    val deleteTitle: String = "",
    val deleteBank: String = "User",
    val overwriteBank: String = "User",
    val title: String = "",
    val importRevision: Long = 0L,
    val bankFilter: String = "User",
    val bankReady: Boolean = false,
    val loadFailed: Boolean = false,
    val snapshotFailed: Boolean = false,
    val storedImport: StoredImportIssue? = null
)
