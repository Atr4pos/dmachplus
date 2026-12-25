package atrapos.dmach.patch.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.dropUnlessResumed
import atrapos.dmach.R
import atrapos.dmach.core.OptionsDialog
import atrapos.dmach.core.hapticClick
import atrapos.dmach.data.InstrumentLfoCapacityException
import atrapos.dmach.data.InstrumentPreset
import atrapos.dmach.db.PatchBank
import atrapos.dmach.db.truncatePresetTitle
import atrapos.dmach.machine.ui.MenuDialog
import atrapos.dmach.machine.ui.sequencerFont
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
    val gap = 4.dp
    val shape = RoundedCornerShape(6.dp)
    val colors = MaterialTheme.colorScheme
    val cellWidth = AppTheme.dimens.buttonLarge
    val currentOnAction by rememberUpdatedState(onAction)
    val filteredPatches = remember(patches, state.bankFilter) { patches.filter { it.bank == state.bankFilter } }
    val saveBank = state.pendingSaveBank ?: state.bankFilter
    val instrumentBank = InstrumentPreset.isInstrumentBank(state.bankFilter)
    var listHeightPx by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    val rowHeight = with(LocalDensity.current) { (listHeightPx / 9).toDp() }
    var title by rememberSaveable(state.title, state.importRevision) { mutableStateOf(state.title) }
    val reservedTitle = PatchBank.isReservedSaveTitle(title, saveBank)

    Row(
        modifier = modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars).padding(gap),
        horizontalArrangement = Arrangement.spacedBy(gap)
    ) {
        Column(
            modifier = Modifier.width(96.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(gap)
        ) {
            Column(
                modifier = Modifier.selectableGroup().padding(bottom = gap),
                verticalArrangement = Arrangement.spacedBy(gap)
            ) {
                val banks = listOf(PatchBank.FACTORY, PatchBank.USER, InstrumentPreset.RETRO, InstrumentPreset.BASS)
                banks.forEach { bank ->
                    val selected = state.bankReady && state.bankFilter == bank
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp)
                            .clip(shape)
                            .background(if (selected) colors.primary else colors.surfaceContainerHigh)
                            .border(1.dp, if (selected) colors.primary else colors.outlineVariant, shape)
                            .selectable(selected, enabled = state.bankReady, role = Role.Tab) {
                                currentOnAction(ChangeBankFilterAction(bank))
                            },
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (selected) Text("\u25B8 ", color = colors.onPrimary)
                        Text(
                            bankLabel(bank).uppercase(),
                            color = if (selected) colors.onPrimary else colors.onSurface,
                            fontFamily = sequencerFont,
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
            PresetFileButton(R.string.share, state.bankReady) { onShare(title, saveBank) }
            PresetFileButton(R.string.preset_export_short, state.bankReady) { onExport(title, saveBank) }
            PresetFileButton(R.string.preset_import_short, state.bankReady, onImport)
        }
        Column(Modifier.weight(1f).fillMaxHeight().clip(shape).border(1.dp, colors.outlineVariant, shape)) {
            if (state.bankReady) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = gap),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(gap)
                ) {
                    val keyboardController = LocalSoftwareKeyboardController.current
                    val canSave = title.isNotBlank() && !reservedTitle
                    fun save() {
                        keyboardController?.hide()
                        if (canSave) {
                            val beforeLoad = state.pendingSaveBank != null
                            currentOnAction(SavePatchAction(title, saveBank, beforeLoad = beforeLoad))
                        }
                    }
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = truncatePresetTitle(it) },
                        modifier = Modifier.weight(1f),
                        shape = shape,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = sequencerFont),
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
                        keyboardActions = KeyboardActions(onDone = { save() })
                    )
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            stringResource(R.string.preset_save_destination, bankLabel(saveBank)),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant
                        )
                        TextButton(
                            onClick = { save() },
                            enabled = canSave,
                            modifier = Modifier.width(135.dp),
                            shape = shape,
                            colors = ButtonDefaults.buttonColors()
                        ) {
                            val label = if (InstrumentPreset.isInstrumentBank(saveBank)) {
                                R.string.sound_save
                            } else {
                                R.string.patch_save
                            }
                            Text(stringResource(label), fontFamily = sequencerFont)
                        }
                    }
                }
            }
            if (state.pendingSaveBank != null && !state.showUnsavedChanges) {
                Text(
                    stringResource(R.string.preset_pending_load, state.loadTarget, state.loadTargetBank),
                    modifier = Modifier.padding(horizontal = 12.dp),
                    color = primary,
                    style = MaterialTheme.typography.labelSmall
                )
            }
            Row(
                Modifier.fillMaxWidth().background(colors.surfaceContainerLow)
                    .padding(horizontal = 12.dp, vertical = gap)
            ) {
                PresetCell(stringResource(R.string.patch_name).uppercase(), Modifier.weight(1f), header = true)
                val labels = if (instrumentBank) {
                    listOf(
                        R.string.preset_lfos,
                        R.string.preset_reverb_send,
                        R.string.preset_delay,
                        R.string.preset_params
                    )
                } else {
                    listOf(R.string.bpm, R.string.steps, R.string.swing)
                }
                labels.forEach { label ->
                    PresetCell(stringResource(label).uppercase(), Modifier.width(cellWidth), TextAlign.End, true)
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
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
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
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth()
                    .onSizeChanged { listHeightPx = it.height }
                    .drawWithContent {
                        drawContent()
                        val total = listState.layoutInfo.totalItemsCount
                        val itemHeight = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: 0
                        val contentHeight = total * itemHeight.toFloat()
                        if (contentHeight > size.height) {
                            val start = listState.firstVisibleItemIndex * itemHeight
                            val offset = start + listState.firstVisibleItemScrollOffset
                            val scale = size.height / contentHeight
                            val x = size.width - 3.dp.toPx()
                            drawLine(
                                colors.onSurfaceVariant.copy(alpha = 0.5f),
                                Offset(x, offset * scale),
                                Offset(x, (offset + size.height) * scale),
                                strokeWidth = 3.dp.toPx()
                            )
                        }
                    }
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
                            .heightIn(min = rowHeight)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PresetCell(patch.title, Modifier.weight(1f))
                        if (patch.unreadable) {
                            PresetCell(stringResource(R.string.unreadable_preset))
                        } else {
                            val values = if (instrumentBank) {
                                listOf(
                                    patch.lfoCount.toString(),
                                    "${patch.reverbPercent}%",
                                    "${patch.delayPercent}%",
                                    patch.changedParameters.toString()
                                )
                            } else {
                                listOf(patch.tempo.toString(), patch.steps.toString(), patch.swing.toString())
                            }
                            values.forEach { value -> PresetCell(value, Modifier.width(cellWidth), TextAlign.End) }
                        }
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
            val dismiss = { currentOnAction(DismissAction) }
            MenuDialog(title = null, onDismiss = dismiss, compact = true) {
                Text(
                    text = stringResource(R.string.unsaved_preset_changes, state.loadTarget, state.loadTargetBank),
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PresetAction(stringResource(R.string.cancel), dismiss, Modifier.weight(90f))
                    PresetAction(
                        text = stringResource(R.string.discard_changes),
                        onClick = { currentOnAction(DiscardChangesAction(state.loadTarget, state.loadTargetBank)) },
                        modifier = Modifier.weight(128f)
                    )
                    PresetAction(
                        text = stringResource(R.string.save_before_load),
                        onClick = { currentOnAction(SaveBeforeLoadAction(state.loadTarget, state.loadTargetBank)) },
                        modifier = Modifier.weight(90f),
                        primary = true
                    )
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

@Composable
private fun PresetAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    TextButton(
        onClick = onClick,
        modifier = modifier.fillMaxHeight().heightIn(min = 48.dp),
        shape = MaterialTheme.shapes.small,
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (primary) colors.primary else colors.surfaceContainerHigh,
            contentColor = if (primary) colors.onPrimary else colors.onSurfaceVariant
        ),
        border = if (primary) null else BorderStroke(1.dp, colors.outlineVariant),
        contentPadding = PaddingValues(4.dp)
    ) {
        Text(text, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun bankLabel(bank: String): String = when (bank) {
    InstrumentPreset.RETRO -> "POLY"
    InstrumentPreset.BASS -> "BASS"
    else -> bank
}

@Composable
private fun PresetFileButton(label: Int, enabled: Boolean, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(6.dp),
        contentPadding = PaddingValues(4.dp)
    ) {
        Text(stringResource(label), fontFamily = sequencerFont, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PresetCell(
    text: String,
    modifier: Modifier = Modifier,
    align: TextAlign = TextAlign.Start,
    header: Boolean = false
) {
    Text(
        text,
        modifier = modifier,
        color = if (header) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        fontFamily = sequencerFont,
        style = if (header) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium,
        textAlign = align,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}
