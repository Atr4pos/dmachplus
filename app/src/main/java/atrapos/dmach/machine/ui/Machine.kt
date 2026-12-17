package atrapos.dmach.machine.ui

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.dropUnlessResumed
import atrapos.dmach.R
import atrapos.dmach.core.AppIcons
import atrapos.dmach.core.DarkMediumText
import atrapos.dmach.core.DarkSmallLabel
import atrapos.dmach.core.OptionsDialog
import atrapos.dmach.core.PredictiveBackProgress
import atrapos.dmach.core.hapticClick
import atrapos.dmach.data.Channel
import atrapos.dmach.data.FocusEffect
import atrapos.dmach.data.LfoDestinations
import atrapos.dmach.data.Pan
import atrapos.dmach.data.Patch
import atrapos.dmach.data.StepExpression
import atrapos.dmach.data.Steps
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.ArmStepAction
import atrapos.dmach.machine.state.BassTouchesAction
import atrapos.dmach.machine.state.ChangeLfoAction
import atrapos.dmach.machine.state.ChangePanAction
import atrapos.dmach.machine.state.ChangePatchAction
import atrapos.dmach.machine.state.ChangePositionAction
import atrapos.dmach.machine.state.ChangeSequenceAction
import atrapos.dmach.machine.state.ChangeSettingsAction
import atrapos.dmach.machine.state.ChangeStepsAction
import atrapos.dmach.machine.state.ChangeSwingAction
import atrapos.dmach.machine.state.ChangeTempoAction
import atrapos.dmach.machine.state.ChannelTapAction
import atrapos.dmach.machine.state.ConfigAction
import atrapos.dmach.machine.state.CopyStepAction
import atrapos.dmach.machine.state.CutEffectsAction
import atrapos.dmach.machine.state.DebugAction
import atrapos.dmach.machine.state.DismissAction
import atrapos.dmach.machine.state.ExportAction
import atrapos.dmach.machine.state.ExportFileAction
import atrapos.dmach.machine.state.FocusAction
import atrapos.dmach.machine.state.PanicAction
import atrapos.dmach.machine.state.PasteStepAction
import atrapos.dmach.machine.state.PlayPauseAction
import atrapos.dmach.machine.state.RatchetRateAction
import atrapos.dmach.machine.state.ReleaseBassPadAction
import atrapos.dmach.machine.state.ResumeAction
import atrapos.dmach.machine.state.SelectChannelAction
import atrapos.dmach.machine.state.SelectSettingAction
import atrapos.dmach.machine.state.SelectStepAction
import atrapos.dmach.machine.state.SetEffectBypassAction
import atrapos.dmach.machine.state.StepGainDragAction
import atrapos.dmach.machine.state.StepNoteAction
import atrapos.dmach.machine.state.TrackLengthAction
import atrapos.dmach.machine.state.TrackVolumeAction
import atrapos.dmach.machine.state.ViewState
import atrapos.dmach.playback.RatchetCommand
import atrapos.dmach.settings.BooleanSetting
import atrapos.dmach.settings.Settings
import atrapos.dmach.theme.AppTheme
import atrapos.dmach.theme.MutedChannel
import atrapos.dmach.theme.PresetOutline
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList

@Composable
private fun patchConfirmation(settings: Settings, reset: Boolean): String {
    val scope = listOfNotNull(
        if (settings.sequenceEnabled) stringResource(R.string.scope_sequence) else null,
        if (settings.soundEnabled) {
            stringResource(if (reset) R.string.scope_sound else R.string.scope_random_sound)
        } else {
            null
        },
        if (settings.panEnabled) stringResource(R.string.scope_pan) else null,
        if (reset) stringResource(R.string.scope_effects) else null
    )
    if (scope.isEmpty()) return stringResource(R.string.nothing_randomized)
    return stringResource(
        if (reset) R.string.confirm_reset_patch else R.string.confirm_randomize_patch,
        scope.joinToString(", ")
    )
}

@Composable
fun Machine(
    exports: atrapos.dmach.machine.ExportSession,
    state: ViewState,
    onAction: (Action) -> Unit,
    onClickPatch: (String?) -> Unit,
    onRatchetCommand: (Int, RatchetCommand, Int) -> Unit,
    modifier: Modifier = Modifier,
    soundName: String? = null,
    confirmationSession: String = ""
) {
    var showLive by rememberSaveable { mutableStateOf(false) }
    val recorder = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<LiveRecorder>()
    LiveRecordingDialog(recorder)
    val bandTint = if (showLive) MaterialTheme.colorScheme.onPrimary else Color.White
    val bandFilter = remember(bandTint) {
        // Tint the grayscale ink and let the button background show through the paper.
        ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    0f, 0f, 0f, 0f, bandTint.red * 255f,
                    0f, 0f, 0f, 0f, bandTint.green * 255f,
                    0f, 0f, 0f, 0f, bandTint.blue * 255f,
                    -1f, 0f, 0f, 1f, 0f
                )
            )
        )
    }
    var effectsPanel by rememberSaveable { mutableStateOf<String?>(null) }
    // A rotation keeps the ViewModel. A restored process must never revive an old confirmation.
    var showResetConfirmation by key(confirmationSession, state.lfoSource) {
        rememberSaveable { mutableStateOf(false) }
    }
    var showRandomizeConfirmation by key(confirmationSession, state.lfoSource) {
        rememberSaveable { mutableStateOf(false) }
    }
    var randomizeConfirmed by rememberSaveable { mutableStateOf(false) }
    var bassPage by rememberSaveable { mutableIntStateOf(-1) }
    var synthPage by rememberSaveable { mutableIntStateOf(0) }
    var sequencerKeysPage by rememberSaveable { mutableStateOf<KeysDestination?>(null) }
    var sequencerReturnChannel by rememberSaveable { mutableIntStateOf(Channel.NONE_ID) }
    LaunchedEffect(state.showFocus) { if (!state.showFocus) effectsPanel = null }
    val context = LocalContext.current
    var selectedPage by rememberSaveable { mutableIntStateOf(0) }
    val lastPage = (state.steps.value - 1) / Patch.PAGE_STEPS
    var wheel by remember(state.lfoSource) { mutableStateOf<TrackLengthPreview?>(null) }
    val activeWheel = wheel?.takeIf { it.held }
    val selectedLane = activeWheel?.channel ?: state.selectedChannel
    val visibleSteps = activeWheel?.patternSteps ?: state.steps
    val page = (activeWheel?.page ?: selectedPage).coerceIn(0, (visibleSteps.value - 1) / Patch.PAGE_STEPS)
    LaunchedEffect(lastPage) {
        selectedPage = selectedPage.coerceIn(0, lastPage)
    }
    LaunchedEffect(wheel, activeWheel) {
        if (wheel != null && activeWheel == null) {
            kotlinx.coroutines.delay(TrackLengthPreview.SETTLE_MS)
            wheel = null
        }
    }
    var wheelText by remember { mutableStateOf("") }
    val playhead = rememberSequencerPlayhead(state.isPlaying, state.tempo.value, state.swing.value, showLive)

    val shapeMedium = MaterialTheme.shapes.medium
    val paddingSmall = 2.dp
    val toolbarControlGap = 2.dp
    val toolbarIconGap = toolbarControlGap + 2.5.dp + with(LocalDensity.current) { 2.toDp() }
    val toolbarGroupGap = 5.dp
    val currentOnAction by rememberUpdatedState(onAction)
    val onSettingsClick = dropUnlessResumed(block = { currentOnAction(ConfigAction) })

    LifecycleResumeEffect(Unit) {
        currentOnAction(ResumeAction)
        onPauseOrDispose {
            currentOnAction(ReleaseBassPadAction)
            currentOnAction(BassTouchesAction(emptyList()))
        }
    }

    var backProgress by remember { mutableFloatStateOf(0f) }
    PredictiveBackProgress(
        onProgress = { backProgress = it },
        onBack = { if (showLive) showLive = false else currentOnAction(FocusAction(false)) },
        enabled = !state.showConfig &&
            !state.showExport &&
            (state.showFocus || showLive)
    )

    var copiedPage by remember(state.presetKey, state.lfoSource, state.steps.value) {
        mutableStateOf<PersistentList<Int>?>(null)
    }
    var copiedExpression by remember(state.presetKey, state.lfoSource, state.steps.value) {
        mutableStateOf<StepExpression?>(null)
    }
    var copiedSource by remember(state.steps.value) { mutableIntStateOf(0) }

    val instrumentVisible = state.showFocus && effectsPanel == null
    val retroKeysVisible = instrumentVisible && state.selectedChannel == 7 && synthPage == 0
    val bassKeysVisible = instrumentVisible && state.selectedChannel == 6 && bassPage == -1
    val visibleKeysPage = when {
        retroKeysVisible -> KeysDestination.RETRO
        bassKeysVisible -> KeysDestination.BASS
        else -> null
    }
    LaunchedEffect(visibleKeysPage) {
        if (sequencerKeysPage != visibleKeysPage) sequencerKeysPage = null
    }
    val cyclingKeys = visibleKeysPage != null && visibleKeysPage == sequencerKeysPage
    val keyboardDestination = when {
        cyclingKeys -> if (retroKeysVisible) KeysDestination.BASS else KeysDestination.SEQUENCER
        retroKeysVisible || bassKeysVisible -> null
        state.showFocus && state.selectedChannel == 6 -> KeysDestination.BASS
        else -> KeysDestination.RETRO
    }
    val keyboardDescription = when (keyboardDestination) {
        KeysDestination.BASS -> R.string.description_open_bass
        KeysDestination.RETRO -> R.string.description_open_synth
        KeysDestination.SEQUENCER -> R.string.description_exit_focus
        null -> if (bassKeysVisible) R.string.description_bass_keys_active else R.string.description_retro_keys_active
    }
    val onOpenKeys: () -> Unit = {
        if (!state.showFocus) sequencerReturnChannel = state.selectedChannel
        if (!state.showFocus || cyclingKeys) sequencerKeysPage = keyboardDestination
        when (keyboardDestination) {
            KeysDestination.RETRO -> {
                effectsPanel = null
                synthPage = 0
                currentOnAction(FocusAction(show = true, channel = 7))
            }
            KeysDestination.BASS -> {
                effectsPanel = null
                bassPage = -1
                currentOnAction(FocusAction(show = true, channel = 6))
            }
            KeysDestination.SEQUENCER -> currentOnAction(FocusAction(show = false, channel = sequencerReturnChannel))
            null -> Unit
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Vertical))
            .padding(start = paddingSmall, top = paddingSmall)
    ) {
        // Budget the shared toolbar controls using the current text scale.
        val density = LocalDensity.current
        val indicatorGap = 1.dp
        val settingsStartPadding = 4.dp
        val settingsEndPadding = 1.dp + 1.dp // Outline stroke plus inner clearance.
        val progressToStepsGap = with(density) { 9.toDp() }
        val fontScale = density.fontScale.coerceAtLeast(1f)
        val measurer = rememberTextMeasurer()
        val smallStyle = MaterialTheme.typography.labelSmall
        val valueStyle = MaterialTheme.typography.bodyMedium
        fun indicatorWidth(title: String, value: String) = maxOf(
            measurer.measure(title, smallStyle).size.width,
            measurer.measure(value, valueStyle).size.width
        )
        val stepsTextWidthPx = indicatorWidth(stringResource(R.string.steps).uppercase(), "64")
        val bpmTextWidthPx = indicatorWidth(stringResource(R.string.bpm).uppercase(), "300")
        val swingWidth = indicatorWidth(stringResource(R.string.swing).uppercase(), "100%")
        val stepsWidth = with(density) { stepsTextWidthPx.toDp() }
        val bpmWidth = with(density) { bpmTextWidthPx.toDp() }
        val swingColumnWidth = with(density) { swingWidth.toDp() }
        val settingsWidth = stepsWidth + bpmWidth + swingColumnWidth + indicatorGap * 2 +
            settingsStartPadding + settingsEndPadding
        val previousProgressWidth = with(density) {
            (stepsTextWidthPx + bpmTextWidthPx).toDp() + toolbarControlGap
        } * 1.6f
        val progressLightSize =
            minOf(10.dp, (previousProgressWidth - 15.dp).coerceAtLeast(0.dp) / 16f) * 1.1f * 1.25f * 1.1f
        val pageProgressSize = (progressLightSize * 4f + 3.dp).coerceAtLeast(32.dp)
        val toolbarButtonWidth = (maxWidth * .055f).coerceIn(36.dp, 56.dp)
        val voiceButtonWidth = (maxWidth * .06f).coerceIn(36.dp, 64.dp) - paddingSmall
        val buttonWidth = ((toolbarButtonWidth + voiceButtonWidth) / 2f * 1.1f).coerceAtLeast(48.dp)
        val railWidth = buttonWidth + paddingSmall
        val voiceRailWidth = buttonWidth.coerceAtLeast(76.dp) * fontScale + paddingSmall
        val wheelRightEdge = with(density) { (maxWidth - paddingSmall - 6.dp).toPx() }
        val toolbarHeight = (maxHeight * .18f).coerceIn(56.dp, 80.dp)
        val toolbarButtonSize = toolbarHeight - paddingSmall
        val compactButtonSize = toolbarButtonSize * .9f
        val toolbarRowHeight = maxOf(compactButtonSize + paddingSmall, 48.dp * fontScale)
        val voiceRowsHeight = maxHeight - toolbarRowHeight - paddingSmall * sequencerChannelOrder.size
        val voiceRowHeight = (voiceRowsHeight / sequencerChannelOrder.size).coerceAtLeast(0.dp)
        val compactIconSize = 32.dp * .9f * 1.1f * 1.1f
        val transportWidth = buttonWidth - 2.dp
        val bank = if (state.showFocus) {
            when (state.selectedChannel) {
                6 -> "Bass"
                7 -> "Retro"
                else -> null
            }
        } else {
            null
        }
        if (showLive) {
            var liveRetracted by rememberSaveable { mutableStateOf(true) }
            val liveChannel = if (state.selectedChannel == Channel.NONE_ID) {
                LaunchedEffect(Unit) {
                    currentOnAction(SelectChannelAction(ChannelName.POLY.ordinal, onlyIfUnselected = true))
                }
                ChannelName.POLY.ordinal
            } else {
                state.selectedChannel
            }
            androidx.compose.runtime.DisposableEffect(recorder) { onDispose { recorder.stop() } }
            LiveSurface(
                state,
                liveChannel,
                playhead,
                liveRetracted,
                recorder,
                { liveRetracted = !liveRetracted },
                (transportWidth + paddingSmall) * 3,
                toolbarRowHeight,
                { voice, rate -> onAction(RatchetRateAction(state.presetKey, voice, rate)) },
                onRatchetCommand,
                currentOnAction
            )
        }
        Column(Modifier.fillMaxSize()) machineBody@{
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(toolbarRowHeight)
                    .zIndex(1f) // Page playback and paste outlines extend below this row.
                    .padding(top = paddingSmall),
                verticalAlignment = Alignment.CenterVertically
            ) toolbar@{
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(start = paddingSmall),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        icon = AppIcons.pencilTip,
                        description = if (state.showFocus && !showLive) {
                            R.string.description_exit_focus
                        } else {
                            R.string.description_focus
                        },
                        selected = state.showFocus && !showLive,
                        unselectedTint = Color.White,
                        iconOverlay = { tint ->
                            // Continue the existing stroke from its left edge in the 24-unit viewport.
                            val unit = size.minDimension / 24f
                            val strokeEdge = center + Offset(-11f * unit, 8.5f * unit)
                            drawLine(tint, strokeEdge, strokeEdge - Offset(6.dp.toPx(), 0f), strokeWidth = unit)
                        },
                        modifier = Modifier.width(transportWidth).height(compactButtonSize),
                        iconPadding = AppTheme.dimens.paddingMedium * .9f,
                        onClick = {
                            currentOnAction(FocusAction(showLive || !state.showFocus))
                            showLive = false
                        }
                    )
                    Spacer(Modifier.width(paddingSmall))
                    val waitingToPlay = state.transportRequested && !state.isPlaying
                    IconButton(
                        icon = if (waitingToPlay) Icons.Filled.Close else Icons.Filled.PlayArrow,
                        description = if (waitingToPlay) R.string.cancel else R.string.description_play,
                        selected = state.isPlaying,
                        modifier = Modifier.width(transportWidth).height(compactButtonSize),
                        iconPadding = AppTheme.dimens.paddingMedium * .9f,
                        onClick = dropUnlessResumed {
                            currentOnAction(PlayPauseAction)
                        }
                    )
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically
                    ) transport@{
                        val transportSlot = Modifier.width(transportWidth).height(compactButtonSize)
                        Spacer(Modifier.width(paddingSmall))
                        Image(
                            painter = painterResource(R.drawable.live_band),
                            contentDescription = stringResource(R.string.live_mode),
                            colorFilter = bandFilter,
                            modifier = transportSlot
                                .semantics { selected = showLive }
                                .clickable(role = Role.Button) { showLive = !showLive }
                                .background(
                                    if (showLive) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                    },
                                    MaterialTheme.shapes.small
                                )
                        )
                        if (showLive) return@transport
                        Spacer(Modifier.width(6.dp))
                        PatternControls(
                            page = page,
                            length = visibleSteps.value,
                            playhead = playhead,
                            onPageChange = { selectedPage = it },
                            onPageAdd = { destination ->
                                currentOnAction(
                                    ChangeStepsAction(Steps((destination + 1) * Patch.PAGE_STEPS))
                                )
                                selectedPage = destination
                            },
                            onPageCopy = { source ->
                                copiedSource = source
                                copiedExpression = state.performance.expression
                                copiedPage = state.sequence
                            },
                            onPagePaste = { destination ->
                                copiedPage?.let { copied ->
                                    currentOnAction(
                                        ChangeSequenceAction.Paste(
                                            state.sequenceId + 1,
                                            copied,
                                            checkNotNull(copiedExpression),
                                            sourcePage = copiedSource,
                                            destinationPage = destination
                                        )
                                    )
                                }
                            },
                            onPageCopyClear = {
                                copiedPage = null
                                copiedExpression = null
                            },
                            buttonHeight = compactButtonSize.coerceAtMost(50.dp)
                        )
                        Spacer(Modifier.width(2.dp))
                        Row(
                            Modifier.weight(1f).height(IntrinsicSize.Min)
                                .clip(shapeMedium).border(1.dp, PresetOutline, shapeMedium),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                Modifier.weight(1f).fillMaxHeight()
                                    .clickable(role = Role.Button, onClick = dropUnlessResumed { onClickPatch(bank) })
                                    .padding(start = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    stringResource(R.string.preset_manager).uppercase(),
                                    fontSize = 9.sp,
                                    lineHeight = 11.sp,
                                    maxLines = 1
                                )
                                Text(
                                    text = if (bank == null) {
                                        state.title
                                    } else {
                                        soundName ?: ChannelName.entries[state.selectedChannel].name
                                    },
                                    color = MaterialTheme.colorScheme.onSurface,
                                    style = valueStyle,
                                    softWrap = false,
                                    maxLines = 1
                                )
                            }
                            Row(
                                Modifier.width(settingsWidth).fillMaxHeight()
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = stringResource(R.string.touch_for_options),
                                        onClick = onSettingsClick
                                    )
                                    .padding(
                                        start = settingsStartPadding,
                                        end = settingsEndPadding,
                                        top = 4.dp,
                                        bottom = 4.dp
                                    ),
                                horizontalArrangement = Arrangement.spacedBy(indicatorGap, Alignment.End),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TimingColumn(R.string.steps, state.steps.value.toString(), stepsWidth)
                                TimingColumn(R.string.bpm, state.tempo.value.toString(), bpmWidth)
                                TimingColumn(R.string.swing, "${state.swing.value}%", swingColumnWidth)
                            }
                        }
                        Spacer(Modifier.width(progressToStepsGap))
                        key(state.lfoSource, state.selectedChannel) {
                            MixerKnob(
                                controlId = state.panId,
                                initialValue = state.voicePans.getOrNull(state.selectedChannel)?.value
                                    ?: state.pan?.value ?: .5f,
                                description = stringResource(R.string.description_pan_hold),
                                valueDescription = ::panLabel,
                                enabled = state.selectedChannel != Channel.NONE_ID,
                                onChange = { onAction(ChangePanAction(Pan(it), state.selectedChannel)) },
                                iconSize = pageProgressSize
                            )
                            Spacer(Modifier.width(progressToStepsGap))
                            VoiceVolumeControl(state, pageProgressSize, onAction)
                        }
                        if (state.showFocus) {
                            // Reserve the Sequencer action area, less the CUT slot beside Keyboard.
                            Spacer(Modifier.width(toolbarGroupGap + compactIconSize * 3 + toolbarIconGap * 3 - 4.dp))
                        } else {
                            Spacer(Modifier.width(toolbarGroupGap))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(toolbarIconGap),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val slot = Modifier.width(compactIconSize).height(compactButtonSize)
                                ToolbarActionIcon(AppIcons.cut, R.string.description_panic, compactIconSize, slot) {
                                    currentOnAction(PanicAction)
                                }
                                ToolbarActionIcon(
                                    AppIcons.eraser,
                                    R.string.description_reset,
                                    compactIconSize,
                                    slot,
                                    onLongClick = hapticClick { currentOnAction(DebugAction(state.debug)) }
                                ) { if (state.settingsReady) showResetConfirmation = true }
                                ToolbarActionIcon(
                                    AppIcons.fileDownload,
                                    R.string.description_export,
                                    compactIconSize,
                                    slot
                                ) {
                                    currentOnAction(ExportAction)
                                }
                                ToolbarActionIcon(
                                    AppIcons.casino,
                                    R.string.description_random,
                                    compactIconSize,
                                    slot
                                ) {
                                    when {
                                        !state.settings.isAnyEnabled -> Toast.makeText(
                                            context,
                                            R.string.nothing_randomized,
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        randomizeConfirmed || state.settings.randomizeConfirmed ->
                                            currentOnAction(ChangePatchAction.Randomize(state.settings))
                                        else -> showRandomizeConfirmation = true
                                    }
                                }
                            }
                        }
                    }
                }
                if (showLive) return@toolbar
                if (state.showFocus) {
                    Spacer(Modifier.width(4.dp))
                    ToolbarActionIcon(
                        AppIcons.cut,
                        R.string.description_cut_effects,
                        compactIconSize,
                        Modifier.width(compactIconSize).height(compactButtonSize)
                    ) { currentOnAction(CutEffectsAction) }
                }
                Spacer(Modifier.width(4.dp))
                IconButton(
                    icon = AppIcons.keyboard,
                    description = keyboardDescription,
                    selected = retroKeysVisible || bassKeysVisible,
                    unselectedBackground = Color.Transparent,
                    modifier = Modifier
                        .width(buttonWidth)
                        .height(compactButtonSize),
                    iconPadding = 0.dp,
                    onClick = onOpenKeys
                )
            }
            if (showLive) return@machineBody
            Row {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(voiceRailWidth)
                        .padding(start = paddingSmall, top = paddingSmall),
                    verticalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    sequencerChannelOrder.forEach { index ->
                        val channelName = ChannelName.entries[index]
                        val isMuted = state.mutedChannels.contains(index)
                        val colors = MaterialTheme.colorScheme
                        val selected = selectedLane == index
                        val accent = if (activeWheel?.channel == index) {
                            var bright by remember(activeWheel) { mutableStateOf(true) }
                            LaunchedEffect(activeWheel) {
                                while (true) {
                                    kotlinx.coroutines.delay(350L)
                                    bright = !bright
                                }
                            }
                            if (bright) colors.secondary else lerp(colors.outline, colors.secondary, .55f)
                        } else {
                            colors.secondary
                        }
                        val voiceShape = RoundedCornerShape(5.dp)
                        TextButton(
                            text = channelName.name,
                            uppercase = false,
                            selected = selected,
                            enabledBackground = if (isMuted) MutedChannel else colors.surfaceContainerHigh,
                            faceModifier = Modifier.padding(vertical = 1.dp)
                                .border(1.dp, if (selected) accent else colors.outline, voiceShape),
                            shape = voiceShape,
                            content = {
                                VoicePlateLabel(
                                    index,
                                    if (selected) accent else colors.onSurface,
                                    Modifier.fillMaxSize(),
                                    selectionInk = if (selected) accent else Color.Transparent,
                                    fontSize = 15.sp
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .pointerInput(
                                    index,
                                    state.steps,
                                    state.performance.tracks[index].lengthOverride,
                                    state.presetKey,
                                    state.lfoSource,
                                    wheelRightEdge
                                ) {
                                    val maximum = state.steps.value
                                    val saved = state.performance.tracks[index].lengthOverride
                                    val increment = 8.dp.toPx()
                                    awaitEachGesture {
                                        val down = awaitFirstDown(false, PointerEventPass.Initial)
                                        val cancelled = withTimeoutOrNull(500L) {
                                            while (true) {
                                                val p = awaitPointerEvent(PointerEventPass.Initial).changes
                                                    .firstOrNull { it.id == down.id } ?: break
                                                if (!p.pressed ||
                                                    (p.position - down.position).getDistance() >
                                                    viewConfiguration.touchSlop
                                                ) {
                                                    break
                                                }
                                            }
                                            true
                                        }
                                        if (cancelled == true) return@awaitEachGesture
                                        if (wheel?.held == true) return@awaitEachGesture
                                        val preview = TrackLengthPreview(index, maximum, saved)
                                        wheel = preview
                                        currentOnAction(SelectChannelAction(index))
                                        wheelText = "‹ Steps ›"
                                        var value = saved?.coerceAtMost(maximum) ?: (maximum + 1)
                                        var anchor = down.position.x
                                        var edge = 0
                                        var changed = false
                                        var nextHint = SystemClock.uptimeMillis() + 1000
                                        var repeatAt = 0L
                                        fun move(delta: Int) {
                                            // Auto occupies one wheel position immediately after the current global length.
                                            val next = (value + delta).coerceIn(1, Patch.STEPS + 1)
                                            if (next == value) return
                                            value = next
                                            val auto = next == maximum + 1
                                            val length = if (next > maximum) next - 1 else next
                                            preview.moveTo(length)
                                            changed = true
                                            wheelText = if (auto) "Auto" else length.toString()
                                        }
                                        var released = false
                                        try {
                                            while (true) {
                                                val now = SystemClock.uptimeMillis()
                                                val deadline = if (edge != 0) repeatAt else nextHint
                                                val event = if (changed && edge == 0) {
                                                    awaitPointerEvent(PointerEventPass.Initial)
                                                } else {
                                                    withTimeoutOrNull((deadline - now).coerceAtLeast(1)) {
                                                        awaitPointerEvent(PointerEventPass.Initial)
                                                    }
                                                }
                                                if (event == null) {
                                                    if (edge != 0) {
                                                        move(edge)
                                                        repeatAt = SystemClock.uptimeMillis() + 130
                                                    } else {
                                                        wheelText =
                                                            if (wheelText == "‹ Steps ›") {
                                                                "‹ Swipe ›"
                                                            } else {
                                                                "‹ Steps ›"
                                                            }
                                                        nextHint = SystemClock.uptimeMillis() + 1000
                                                    }
                                                    continue
                                                }
                                                val p = event.changes.firstOrNull { it.id == down.id } ?: break
                                                if (p.isConsumed || !p.position.x.isFinite()) break
                                                p.consume()
                                                val delta = ((p.position.x - anchor) / increment).toInt()
                                                if (delta != 0) {
                                                    move(delta)
                                                    anchor += delta * increment
                                                }
                                                if (!p.pressed) {
                                                    released = true
                                                    if (changed) {
                                                        selectedPage = preview.page
                                                        currentOnAction(
                                                            TrackLengthAction(
                                                                index,
                                                                preview.length.takeUnless { value == maximum + 1 }
                                                            )
                                                        )
                                                    }
                                                    break
                                                }
                                                val x = p.position.x
                                                val nextEdge = when {
                                                    x <= 6.dp.toPx() && x < down.position.x -> -1
                                                    x >= wheelRightEdge && x > down.position.x -> 1
                                                    else -> 0
                                                }
                                                if (nextEdge != edge) {
                                                    edge = nextEdge
                                                    repeatAt = SystemClock.uptimeMillis() + 350
                                                }
                                            }
                                        } finally {
                                            if (released) preview.release() else wheel = null
                                        }
                                    }
                                },
                            muted = isMuted,
                            onClick = { currentOnAction(ChannelTapAction(index, SystemClock.uptimeMillis())) }
                        )
                    }
                }
                Spacer(Modifier.width(if (state.showFocus) 6.dp else 4.dp))
                Box(modifier = Modifier.weight(1f)) {
                    val focusVisible = state.showFocus && state.selectedChannel != Channel.NONE_ID
                    StepSequencer(
                        sequenceId = state.sequenceId,
                        sequence = state.sequence,
                        sequenceLength = visibleSteps,
                        committedSteps = state.steps,
                        mutedChannels = state.mutedChannels,
                        tracks = remember(state.performance.tracks) { state.performance.tracks.toPersistentList() },
                        wheel = wheel,
                        wheelText = wheelText,
                        page = page,
                        playhead = if (focusVisible && backProgress == 0f) null else playhead,
                        expression = state.performance.expression,
                        selectedStepChannel = state.selectedStepChannel,
                        selectedStep = state.selectedStep,
                        keyboardTarget = state.keyboardTarget,
                        onSelectStep = { channel, step -> currentOnAction(SelectStepAction(channel, step)) },
                        onArmStep = { channel, step, copyStep ->
                            currentOnAction(ArmStepAction(channel, step, copyStep))
                        },
                        onCopyStep = { channel, step -> currentOnAction(CopyStepAction(channel, step)) },
                        onPasteStep = { channel, step -> currentOnAction(PasteStepAction(channel, step)) },
                        onGainDrag = { channel, step, delta, first ->
                            currentOnAction(StepGainDragAction(channel, step, delta, first))
                        },
                        onStepNoteChange = { channel, step, delta ->
                            currentOnAction(StepNoteAction(channel, step, delta))
                        },
                        modifier = Modifier.padding(top = 4.dp, end = 4.dp),
                        onSequenceChange = { sequence, cell ->
                            currentOnAction(ChangeSequenceAction.Paint(state.sequenceId, sequence, cell))
                        }
                    )
                    if (focusVisible) {
                        val alpha = 1f - backProgress
                        Row(
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = alpha))
                                .alpha(alpha)
                                // Catch panel gutters so they cannot edit the sequencer underneath.
                                .pointerInput(Unit) { detectTapGestures {} }
                        ) {
                            if (state.selectedChannel !in 6..7 && effectsPanel != "LFO") {
                                Column(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .width(railWidth)
                                        .padding(top = paddingSmall),
                                    verticalArrangement = Arrangement.spacedBy(paddingSmall)
                                ) {
                                    (1..6).forEachIndexed { index, name ->
                                        TextButton(
                                            text = name.toString(),
                                            selected = effectsPanel == null && state.selectedSetting == index,
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxSize(),
                                            enabled = state.settingsSize > index,
                                            radioButton = true,
                                            onClick = {
                                                effectsPanel = null
                                                currentOnAction(SelectSettingAction(index))
                                            }
                                        )
                                    }
                                }
                            }
                            val activeEffect = effectsPanel
                            if (activeEffect == "LFO") {
                                key(state.lfoSource) {
                                    LfoPanel(
                                        menuHeight = voiceRowHeight,
                                        performance = state.performance,
                                        channel = state.selectedChannel,
                                        steps = state.steps.value,
                                        tempo = state.tempo.value,
                                        onChange = { index, edit ->
                                            currentOnAction(ChangeLfoAction(index, edit, state.lfoSource))
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(top = paddingSmall)
                                    )
                                }
                            } else if (activeEffect != null) {
                                key(state.lfoSource, state.selectedChannel, activeEffect) {
                                    EffectsPanel(
                                        effect = FocusEffect.entries.first { it.panel == activeEffect },
                                        voice = state.selectedChannel,
                                        state = state,
                                        onAction = currentOnAction,
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(top = paddingSmall)
                                    )
                                }
                            } else if (state.selectedChannel == 6) {
                                BassPanel(
                                    state.performance.bass,
                                    state.settingId,
                                    state.position,
                                    onAction,
                                    Modifier.weight(1f).padding(top = paddingSmall),
                                    debug = state.debug,
                                    menuHeight = voiceRowHeight,
                                    page = bassPage,
                                    source = state.lfoSource,
                                    onPageChange = { bassPage = it }
                                )
                            } else if (state.selectedChannel == 7) {
                                SynthPanel(
                                    state.performance,
                                    onAction,
                                    Modifier.weight(1f).padding(top = paddingSmall),
                                    tempo = state.tempo.value,
                                    steps = state.steps.value,
                                    menuHeight = voiceRowHeight,
                                    page = synthPage,
                                    onPageChange = { synthPage = it }
                                )
                            } else {
                                val voice = state.selectedChannel
                                val pad = state.voiceSettings.getOrNull(voice)?.getOrNull(state.selectedSetting)
                                val names = remember(voice) { LfoDestinations.voiceTargets.getOrNull(voice)?.toMap() }
                                ChaosPad(
                                    settingId = state.settingId,
                                    position = state.position,
                                    horizontalText = pad?.let { names?.get(it.hIndex) } ?: state.hText,
                                    verticalText = pad?.let { names?.get(it.vIndex) } ?: state.vText,
                                    debug = state.debug,
                                    voice = state.selectedChannel,
                                    pad = state.selectedSetting,
                                    tempo = state.tempo.value,
                                    bassGate = state.bassGate,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(top = paddingSmall),
                                    onPositionChange = { position ->
                                        if (pad != null) {
                                            currentOnAction(
                                                ChangePositionAction(
                                                    position,
                                                    voice,
                                                    state.selectedSetting,
                                                    pad.hIndex,
                                                    pad.vIndex
                                                )
                                            )
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
                if (state.showFocus) {
                    SequenceControls(
                        modifier = Modifier.width(buttonWidth),
                        effectsPanel = effectsPanel,
                        bypassedEffects = state.bypassedEffects,
                        onBypassChange = { effect, bypass -> currentOnAction(SetEffectBypassAction(effect, bypass)) },
                        onEffectsPanel = { effect ->
                            effectsPanel = if (effectsPanel == effect) null else effect
                        }
                    )
                }
            }
        }
    }

    when {
        showResetConfirmation -> OptionsDialog(
            text = patchConfirmation(state.settings, reset = true),
            option1Text = stringResource(R.string.yes),
            option2Text = stringResource(R.string.no),
            onDismiss = { showResetConfirmation = false },
            onOption1 = {
                showResetConfirmation = false
                currentOnAction(ChangePatchAction.Reset(state.settings))
            },
            onOption2 = { showResetConfirmation = false }
        )
        showRandomizeConfirmation -> OptionsDialog(
            text = patchConfirmation(state.settings, reset = false),
            option1Text = stringResource(R.string.yes),
            option2Text = stringResource(R.string.no),
            onDismiss = { showRandomizeConfirmation = false },
            onOption1 = {
                showRandomizeConfirmation = false
                randomizeConfirmed = true
                currentOnAction(ChangePatchAction.Randomize(state.settings))
                currentOnAction(ChangeSettingsAction(BooleanSetting.RANDOMIZE_CONFIRMED, true))
            },
            onOption2 = { showRandomizeConfirmation = false }
        )
        state.showConfig -> ConfigDialog(
            configId = state.configId,
            tempo = state.tempo,
            swing = state.swing,
            steps = state.steps,
            settings = state.settings,
            onTempoChange = { currentOnAction(ChangeTempoAction(it)) },
            onSwingChange = { currentOnAction(ChangeSwingAction(it)) },
            onStepsChange = { currentOnAction(ChangeStepsAction(it)) },
            onSettingsChange = { setting, enabled -> currentOnAction(ChangeSettingsAction(setting, enabled)) },
            onDismiss = { currentOnAction(DismissAction) }
        )
        state.showExport -> ExportDialog(
            session = exports,
            onRequest = { exports.capture(state) },
            enabled = !state.startExport,
            bypassedEffects = state.bypassedEffects,
            unsupportedRate = state.exportRateUnsupported,
            renderedWave = state.renderedWave,
            waveQuality = state.waveQuality,
            waveRepetitions = state.waveRepetitions,
            waveTails = state.waveTails,
            renderGeneration = state.exportGeneration,
            failed = state.exportFailed,
            onRender = { quality, repetitions, tails, source ->
                currentOnAction(
                    ExportFileAction(state.title, state.tempo, state.steps, quality, repetitions, tails, source)
                )
            },
            onDismiss = {
                exports.clear()
                currentOnAction(DismissAction)
            }
        )
    }
}

internal enum class ChannelName { KICK, SNARE, CLAP, TOM, COWB, HIHAT, BASS, POLY }

private enum class KeysDestination { RETRO, BASS, SEQUENCER }

@Composable
private fun VoiceVolumeControl(state: ViewState, size: Dp, onAction: (Action) -> Unit) {
    val channel = state.selectedChannel
    val track = state.performance.tracks.getOrNull(channel)
    MixerKnob(
        controlId = state.panId,
        initialValue = track?.volume ?: .5f,
        description = stringResource(R.string.description_volume),
        valueDescription = { if (it == .5f) "VOL" else volumeLabel(it) },
        enabled = track != null,
        onChange = { onAction(TrackVolumeAction(channel, it)) },
        iconSize = size
    )
}

@Composable
internal fun RecordButton(
    voice: Int,
    recording: Boolean,
    overdub: Boolean,
    onTap: () -> Unit,
    onHold: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val configuration = LocalViewConfiguration.current
    val description = "${ChannelName.entries[voice].name} ${stringResource(R.string.description_record)}"
    val holdLabel = stringResource(R.string.description_overdub)
    CompositionLocalProvider(
        LocalViewConfiguration provides remember(configuration) {
            object : ViewConfiguration by configuration {
                override val longPressTimeoutMillis = 500L
            }
        }
    ) {
        Box(
            modifier = modifier.clip(MaterialTheme.shapes.small)
                .background(
                    when {
                        recording && overdub -> Color(0xFF22B6FF)
                        recording -> Color(0xFFD54C43)
                        else -> MaterialTheme.colorScheme.surfaceContainerHigh
                    }
                )
                .semantics {
                    contentDescription = description
                    selected = recording
                    if (recording && overdub) stateDescription = holdLabel
                }
                .combinedClickable(
                    role = Role.Button,
                    onLongClickLabel = holdLabel.takeIf { recording && onHold != null },
                    onLongClick = if (recording && onHold != null) hapticClick(onHold) else null,
                    onClick = dropUnlessResumed(block = onTap)
                ),
            contentAlignment = Alignment.Center
        ) {
            Spacer(
                Modifier.size(12.dp).background(MaterialTheme.colorScheme.onSurface, CircleShape)
            )
        }
    }
}

@Composable
private fun TimingColumn(label: Int, value: String, width: Dp) {
    Column(Modifier.width(width), horizontalAlignment = Alignment.CenterHorizontally) {
        DarkSmallLabel(stringResource(label).uppercase())
        DarkMediumText(value)
    }
}

@Composable
private fun ToolbarActionIcon(
    icon: ImageVector,
    description: Int,
    size: Dp,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier.clip(MaterialTheme.shapes.medium)
            .combinedClickable(
                role = Role.Button,
                onLongClick = onLongClick,
                onClick = dropUnlessResumed(block = onClick)
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = stringResource(description),
            tint = colors.onSurface,
            modifier = Modifier.size(size)
        )
    }
}
