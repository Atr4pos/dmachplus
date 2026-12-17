package atrapos.dmach.patch.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.dropUnlessResumed
import atrapos.dmach.R
import atrapos.dmach.core.DarkButton
import atrapos.dmach.core.DarkMediumLabel
import atrapos.dmach.core.DarkMediumText
import atrapos.dmach.core.OptionsDialog
import atrapos.dmach.core.hapticClick
import atrapos.dmach.data.InstrumentLfoCapacityException
import atrapos.dmach.data.InstrumentPreset
import atrapos.dmach.db.PatchBank
import atrapos.dmach.db.truncatePresetTitle
import atrapos.dmach.machine.ui.TextButton as BankButton
import atrapos.dmach.patch.PresetEntry
import atrapos.dmach.patch.state.Action
import atrapos.dmach.patch.state.ChangeBankFilterAction
import atrapos.dmach.patch.state.ConfirmDeleteAction
import atrapos.dmach.patch.state.ConfirmOverwriteAction
import atrapos.dmach.patch.state.DeletePatchAction
import atrapos.dmach.patch.state.DiscardChangesAction
import atrapos.dmach.patch.state.DismissAction
import atrapos.dmach.patch.state.LoadAction
import atrapos.dmach.patch.state.RetrySnapshotAction
import atrapos.dmach.patch.state.SaveBeforeLoadAction
import atrapos.dmach.patch.state.SavePatchAction
import atrapos.dmach.patch.state.SelectPatchAction
import atrapos.dmach.patch.state.ViewState
import atrapos.dmach.theme.AppTheme
import kotlinx.collections.immutable.ImmutableList

@Composable
fun Patch(
    state: ViewState,
    patches: ImmutableList<PresetEntry>,
    loading: Boolean,
    listFailed: Boolean,
    retryList: () -> Unit,
    onAction: (Action) -> Unit,
    onImport: () -> Unit,
    onExport: (String, String) -> Unit,
    onShare: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.onSurface
    val onSurface = MaterialTheme.colorScheme.surfaceContainer
    val onSurfaceVariant = MaterialTheme.colorScheme.surfaceContainerHigh
    val paddingLarge = AppTheme.dimens.paddingLarge
    val paddingSmall = AppTheme.dimens.paddingSmall
    val controlGap = 1.dp
    val buttonLarge = AppTheme.dimens.buttonLarge
    val currentOnAction by rememberUpdatedState(onAction)
    val filteredPatches = remember(patches, state.bankFilter) { patches.filter { it.bank == state.bankFilter } }
    val saveBank = state.pendingSaveBank ?: state.bankFilter
    val instrumentBank = InstrumentPreset.isInstrumentBank(state.bankFilter)
    var listHeightPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val rowTextHeightPx = textMeasurer.measure("Preset", MaterialTheme.typography.bodyMedium).size.height
    val originalRowPaddingPx = with(density) { paddingSmall.toPx() }
    val rowPadding = with(density) {
        if (listHeightPx > 0) {
            val previousRowHeightPx = rowTextHeightPx + originalRowPaddingPx * 2
            val visibleRows = (listHeightPx / previousRowHeightPx).toInt() + 1
            // Round padding down so the extra row fits fully after pixel rounding.
            ((listHeightPx.toFloat() / visibleRows - rowTextHeightPx) / 2)
                .coerceIn(0f, originalRowPaddingPx).toInt().toDp()
        } else {
            originalRowPaddingPx.toDp()
        }
    }
    var title by rememberSaveable(state.title, state.importRevision) { mutableStateOf(state.title) }
    val reservedTitle = PatchBank.isReservedSaveTitle(title, saveBank)

    Column(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Vertical))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = paddingLarge, vertical = paddingSmall)
                .wrapContentHeight()
        ) {
            if (state.bankReady) {
                val keyboardController = LocalSoftwareKeyboardController.current
                OutlinedTextField(
                    value = title,
                    onValueChange = {
                        title = truncatePresetTitle(it)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .align(Alignment.CenterVertically)
                        .fillMaxWidth()
                        .wrapContentHeight()
                        .padding(end = paddingSmall),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = primary
                    ),
                    isError = reservedTitle,
                    label = { Text(stringResource(R.string.preset_name)) },
                    placeholder = { Text(stringResource(R.string.preset_name_hint)) },
                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, tint = primary) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions.Default.copy(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            keyboardController?.hide()
                            if (title.isNotBlank() && !reservedTitle) {
                                currentOnAction(
                                    SavePatchAction(
                                        title,
                                        saveBank,
                                        beforeLoad = state.pendingSaveBank != null
                                    )
                                )
                            }
                        }
                    )
                )
                Column(
                    modifier = Modifier.align(Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    DarkButton(
                        text = stringResource(R.string.patch_save),
                        onClick = {
                            keyboardController?.hide()
                            if (title.isNotBlank() && !reservedTitle) {
                                currentOnAction(
                                    SavePatchAction(
                                        title,
                                        saveBank,
                                        beforeLoad = state.pendingSaveBank != null
                                    )
                                )
                            }
                        }
                    )
                    Text(
                        text = stringResource(R.string.preset_save_destination, saveBank),
                        style = MaterialTheme.typography.labelSmall,
                        color = primary,
                        modifier = Modifier.padding(start = paddingSmall, top = controlGap, end = paddingSmall)
                    )
                }
            }
        }
        if (state.pendingSaveBank != null && !state.showUnsavedChanges) {
            Text(
                stringResource(R.string.preset_pending_load, state.loadTarget, state.loadTargetBank),
                modifier = Modifier.padding(horizontal = paddingLarge),
                color = primary,
                style = MaterialTheme.typography.labelSmall
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth()
                .padding(horizontal = paddingLarge, vertical = controlGap)
                .height(with(density) { rowTextHeightPx.toDp() } * 1.33f),
            horizontalArrangement = Arrangement.spacedBy(controlGap)
        ) {
            listOf("Factory", "User", "Retro", "Bass").forEach { bank ->
                BankButton(
                    text = if (bank == "Retro") "Poly" else bank,
                    enabled = state.bankReady,
                    selected = state.bankReady && state.bankFilter == bank,
                    modifier = Modifier.weight(1f),
                    onClick = { currentOnAction(ChangeBankFilterAction(bank)) }
                )
            }
            BankButton(
                text = stringResource(R.string.share),
                enabled = state.bankReady,
                selected = false,
                modifier = Modifier.weight(1f),
                onClick = { onShare(title, saveBank) }
            )
            BankButton(
                text = stringResource(R.string.preset_export_short),
                enabled = state.bankReady,
                selected = false,
                modifier = Modifier.weight(1f),
                onClick = { onExport(title, saveBank) }
            )
            BankButton(
                text = stringResource(R.string.preset_import_short),
                enabled = state.bankReady,
                selected = false,
                modifier = Modifier.weight(1f),
                onClick = onImport
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = paddingLarge, vertical = paddingSmall)
        ) {
            DarkMediumLabel(
                text = stringResource(R.string.patch_name).uppercase(),
                modifier = Modifier.weight(1f)
            )
            if (instrumentBank) {
                listOf(
                    R.string.preset_lfos,
                    R.string.preset_reverb_send,
                    R.string.preset_delay,
                    R.string.preset_params
                ).forEach { label ->
                    DarkMediumLabel(
                        text = stringResource(label).uppercase(),
                        modifier = Modifier.defaultMinSize(minWidth = buttonLarge),
                        textAlign = TextAlign.End
                    )
                }
            } else {
                DarkMediumLabel(
                    text = stringResource(R.string.swing).uppercase(),
                    modifier = Modifier.defaultMinSize(minWidth = buttonLarge),
                    textAlign = TextAlign.End
                )
                DarkMediumLabel(
                    text = stringResource(R.string.bpm).uppercase(),
                    modifier = Modifier.defaultMinSize(minWidth = buttonLarge),
                    textAlign = TextAlign.End
                )
                DarkMediumLabel(
                    text = stringResource(R.string.steps).uppercase(),
                    modifier = Modifier.defaultMinSize(minWidth = buttonLarge),
                    textAlign = TextAlign.End
                )
            }
        }
        val notice = when {
            state.loadFailed -> R.string.preset_load_failed
            listFailed -> R.string.preset_list_failed
            state.snapshotFailed -> R.string.preset_snapshot_failed
            loading -> R.string.preset_loading
            else -> null
        }
        if (notice != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = paddingLarge),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(notice),
                    Modifier.weight(1f),
                    color = primary,
                    style = MaterialTheme.typography.bodySmall
                )
                if (notice != R.string.preset_loading) {
                    TextButton(onClick = {
                        when {
                            state.loadFailed -> currentOnAction(LoadAction)
                            listFailed -> retryList()
                            else -> currentOnAction(RetrySnapshotAction)
                        }
                    }) { Text(stringResource(R.string.preset_retry)) }
                }
            }
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().onSizeChanged { listHeightPx = it.height }
        ) {
            itemsIndexed(
                items = filteredPatches,
                key = { _, patch -> "${patch.bank}:${patch.title}" }
            ) { index, patch ->
                val background = when {
                    index % 2 == 0 -> onSurface
                    else -> onSurfaceVariant
                }
                val sends = if (patch.modalPercent != null && patch.saturationPercent != null) {
                    stringResource(R.string.preset_extra_sends, patch.modalPercent, patch.saturationPercent)
                } else {
                    null
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(background)
                        .semantics { if (sends != null) stateDescription = sends }
                        .combinedClickable(
                            onClick = dropUnlessResumed {
                                currentOnAction(SelectPatchAction(patch.title, patch.bank))
                            },
                            onLongClick = hapticClick {
                                if (patch.bank != PatchBank.USER ||
                                    (patch.title != "init" && patch.title != "Untitled")
                                ) {
                                    currentOnAction(DeletePatchAction(patch.title, patch.bank))
                                }
                            }
                        )
                        .padding(horizontal = paddingLarge, vertical = rowPadding)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        DarkMediumText(text = patch.title)
                    }
                    if (patch.unreadable) {
                        DarkMediumText(text = stringResource(R.string.unreadable_preset))
                    } else if (instrumentBank) {
                        listOf(
                            patch.lfoCount.toString(),
                            "${patch.reverbPercent}%",
                            "${patch.delayPercent}%",
                            patch.changedParameters.toString()
                        ).forEach { value ->
                            DarkMediumText(
                                text = value,
                                modifier = Modifier.defaultMinSize(minWidth = buttonLarge),
                                textAlign = TextAlign.End
                            )
                        }
                    } else {
                        DarkMediumText(
                            text = patch.swing.toString(),
                            modifier = Modifier.defaultMinSize(minWidth = buttonLarge),
                            textAlign = TextAlign.End
                        )
                        DarkMediumText(
                            text = patch.tempo.toString(),
                            modifier = Modifier.defaultMinSize(minWidth = buttonLarge),
                            textAlign = TextAlign.End
                        )
                        DarkMediumText(
                            text = patch.steps.toString(),
                            modifier = Modifier.defaultMinSize(minWidth = buttonLarge),
                            textAlign = TextAlign.End
                        )
                    }
                }
            }
        }
    }
    when {
        state.showError -> {
            Dialog(onDismissRequest = { currentOnAction(DismissAction) }) {
                Surface(
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = if (state.storedImport != null) {
                                val issue = state.storedImport
                                val bank = if (issue.bank == "Retro") "POLY" else issue.bank
                                val capacity = issue.error as? InstrumentLfoCapacityException
                                val message = when {
                                    issue.recalled -> stringResource(R.string.import_preference_failed)
                                    issue.preferenceFailed -> stringResource(R.string.import_patch_preference_failed)
                                    capacity != null -> stringResource(
                                        R.string.import_slots_full,
                                        capacity.required,
                                        capacity.available
                                    )
                                    else -> stringResource(R.string.import_recall_failed)
                                }
                                stringResource(R.string.import_stored, bank, issue.title, message)
                            } else if (state.lfoSlotsRequired != null) {
                                stringResource(
                                    R.string.instrument_lfo_capacity,
                                    state.lfoSlotsRequired,
                                    state.lfoSlotsAvailable ?: 0
                                )
                            } else {
                                stringResource(R.string.preset_operation_failed)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        TextButton(
                            onClick = { currentOnAction(DismissAction) },
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text(stringResource(R.string.back), color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        }
        state.showUnsavedChanges -> {
            Dialog(onDismissRequest = { currentOnAction(DismissAction) }) {
                Surface(
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(
                                R.string.unsaved_preset_changes,
                                state.loadTarget,
                                state.loadTargetBank
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = { currentOnAction(DismissAction) }) {
                                Text(stringResource(R.string.cancel), color = MaterialTheme.colorScheme.onSurface)
                            }
                            TextButton(
                                onClick = {
                                    currentOnAction(
                                        DiscardChangesAction(state.loadTarget, state.loadTargetBank)
                                    )
                                }
                            ) {
                                Text(
                                    stringResource(R.string.discard_changes),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            TextButton(
                                onClick = {
                                    currentOnAction(
                                        SaveBeforeLoadAction(state.loadTarget, state.loadTargetBank)
                                    )
                                }
                            ) {
                                Text(
                                    stringResource(R.string.save_before_load),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }
        state.showDelete -> {
            OptionsDialog(
                text = stringResource(R.string.delete_patch, state.deleteTitle, state.deleteBank),
                option1Text = stringResource(R.string.cancel),
                option2Text = stringResource(R.string.delete),
                onDismiss = { currentOnAction(DismissAction) },
                onOption1 = { currentOnAction(DismissAction) },
                onOption2 = { currentOnAction(ConfirmDeleteAction(state.deleteTitle, state.deleteBank)) }
            )
        }
        state.showOverwrite -> {
            OptionsDialog(
                text = stringResource(R.string.overwrite_patch, state.title, state.overwriteBank),
                option1Text = stringResource(R.string.cancel),
                option2Text = stringResource(R.string.overwrite),
                onDismiss = { currentOnAction(DismissAction) },
                onOption1 = { currentOnAction(DismissAction) },
                onOption2 = { currentOnAction(ConfirmOverwriteAction(state.title, state.overwriteBank)) }
            )
        }
    }
}
