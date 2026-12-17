package atrapos.dmach.patch.state

import atrapos.dmach.data.InstrumentPreset
import atrapos.dmach.data.Patch

sealed class Action

data class ImportInstrumentAction(
    val preset: InstrumentPreset
) : Action()

data class ImportPatchAction(
    val patch: Patch
) : Action()

data class FileErrorAction(
    val error: Throwable
) : Action()

data object LoadAction : Action()

data object RetrySnapshotAction : Action()

data class DiscardChangesAction(
    val title: String,
    val bank: String
) : Action()

data class SaveBeforeLoadAction(
    val title: String,
    val bank: String
) : Action()

data object DismissAction : Action()

data class ConfirmOverwriteAction(
    val title: String,
    val bank: String
) : Action()

data class ConfirmDeleteAction(
    val title: String,
    val bank: String
) : Action()

data class SavePatchAction(
    val title: String,
    val bank: String = "User",
    val beforeLoad: Boolean = false
) : Action()

data class DeletePatchAction(
    val title: String,
    val bank: String = "User"
) : Action()

data class SelectPatchAction(
    val title: String,
    val bank: String = "User"
) : Action()

data class ChangeBankFilterAction(
    val filter: String
) : Action()
