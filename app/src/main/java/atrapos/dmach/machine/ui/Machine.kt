package atrapos.dmach.machine.ui

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings as SettingsIcon
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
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
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.dropUnlessResumed
import atrapos.dmach.R
import atrapos.dmach.core.AppIcons
import atrapos.dmach.core.PredictiveBackProgress
import atrapos.dmach.core.hapticClick
import atrapos.dmach.data.Channel
import atrapos.dmach.data.FocusEffect
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Steps
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.ArmStepAction
import atrapos.dmach.machine.state.ArmedStep
import atrapos.dmach.machine.state.BassTouchesAction
import atrapos.dmach.machine.state.ChangeLfoAction
import atrapos.dmach.machine.state.ChangePatchAction
import atrapos.dmach.machine.state.ChangeSequenceAction
import atrapos.dmach.machine.state.ChangeSettingsAction
import atrapos.dmach.machine.state.ChangeStepsAction
import atrapos.dmach.machine.state.ChangeThemeAction
import atrapos.dmach.machine.state.ConfigAction
import atrapos.dmach.machine.state.CopyStepAction
import atrapos.dmach.machine.state.CutEffectsAction
import atrapos.dmach.machine.state.DebugAction
import atrapos.dmach.machine.state.DeletePageAction
import atrapos.dmach.machine.state.DisarmStepAction
import atrapos.dmach.machine.state.DismissAction
import atrapos.dmach.machine.state.DraftEdit
import atrapos.dmach.machine.state.EditAvailability
import atrapos.dmach.machine.state.EditKind
import atrapos.dmach.machine.state.ExportAction
import atrapos.dmach.machine.state.ExportFileAction
import atrapos.dmach.machine.state.FocusAction
import atrapos.dmach.machine.state.KeyboardStepAction
import atrapos.dmach.machine.state.PanicAction
import atrapos.dmach.machine.state.PasteStepAction
import atrapos.dmach.machine.state.PlayPauseAction
import atrapos.dmach.machine.state.RatchetRateAction
import atrapos.dmach.machine.state.ReleaseBassPadAction
import atrapos.dmach.machine.state.RestoreEditAction
import atrapos.dmach.machine.state.ResumeAction
import atrapos.dmach.machine.state.SelectChannelAction
import atrapos.dmach.machine.state.SetEffectBypassAction
import atrapos.dmach.machine.state.StepGainDragAction
import atrapos.dmach.machine.state.StepNoteAction
import atrapos.dmach.machine.state.TrackLengthAction
import atrapos.dmach.machine.state.ViewState
import atrapos.dmach.machine.state.VoiceSoundAction
import atrapos.dmach.playback.RatchetCommand
import atrapos.dmach.settings.BooleanSetting
import atrapos.dmach.settings.Settings
import atrapos.dmach.settings.ThemeChoice
import atrapos.dmach.theme.AppTheme
import atrapos.dmach.theme.MutedChannel

internal val sequencerFont = FontFamily(Font(R.font.chakra_petch_medium))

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
    val prompt = stringResource(
        if (reset) R.string.confirm_reset_patch else R.string.confirm_randomize_patch,
        scope.joinToString(", ")
    )
    return if (reset && settings.soundEnabled && !settings.sequenceEnabled) {
        "$prompt\n\n${stringResource(R.string.reset_hidden_hits)}"
    } else {
        prompt
    }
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
    confirmationSession: String = "",
    history: EditAvailability? = null
) {
    val palette = LocalSequencerPalette.current
    var showLive by rememberSaveable { mutableStateOf(false) }
    val recorder = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<LiveRecorder>()
    LiveRecordingDialog(recorder)
    val bandTint = if (showLive) palette.body else palette.buttonInk(palette.toolbar(3), palette.label)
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
    // A sequencer shortcut can open an effect even when the rail is normally hidden.
    val editingEffect = effectsPanel != null && effectsPanel != "LFO"
    val fxVisible = state.settings.focusFxVisible || editingEffect
    // A rotation keeps the ViewModel. A restored process must never revive an old confirmation.
    var showResetConfirmation by key(confirmationSession, state.lfoSource) {
        rememberSaveable { mutableStateOf(false) }
    }
    var showRandomizeConfirmation by key(confirmationSession, state.lfoSource) {
        rememberSaveable { mutableStateOf(false) }
    }
    var randomizeConfirmed by rememberSaveable { mutableStateOf(false) }
    var voiceMenu by remember(state.lfoSource) { mutableIntStateOf(-1) }
    var lastVoice by remember(state.lfoSource) { mutableIntStateOf(-1) }
    var lastVoiceTap by remember { mutableLongStateOf(0L) }
    val tapConfig = LocalViewConfiguration.current
    var bassPage by rememberSaveable { mutableIntStateOf(0) }
    var synthPage by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(state.showFocus) { if (!state.showFocus) effectsPanel = null }
    val context = LocalContext.current
    var selectedPage by rememberSaveable { mutableIntStateOf(0) }
    var waitingForPage by rememberSaveable { mutableStateOf(false) }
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
    var backProgress by remember { mutableFloatStateOf(0f) }
    val gridVisible = !state.showFocus || state.selectedChannel == Channel.NONE_ID || backProgress != 0f
    val keys = remember { SequencerKeys() }
    var recordMode by key(confirmationSession) { rememberSaveable { mutableStateOf(RecordMode.OFF) } }
    val capture = if (state.isPlaying && !state.showFocus) recordMode else RecordMode.OFF
    val staticHighlight = staticGridHighlight()
    val playhead = rememberSequencerPlayhead(
        state.isPlaying,
        state.tempo.value,
        state.swing.value,
        showLive,
        gridVisible,
        staticHighlight,
        capture != RecordMode.OFF
    )
    val manualTarget = state.armedTarget?.takeIf { capture == RecordMode.OFF && it.step < state.steps.value }

    val editor = remember(state.sequenceId, page, visibleSteps, showLive) { StepEditorState() }
    val currentEditor by rememberUpdatedState(editor)
    val follow = state.settings.follow
    LaunchedEffect(playhead, follow, showLive, lastPage) {
        if (!follow || lastPage == 0) waitingForPage = false
        if (!follow || showLive || lastPage == 0) return@LaunchedEffect
        // Observe boundaries, never fade frames. While editing, even a loop wrap cannot move the grid.
        playhead.followPages(lastPage) {
            val edit = currentEditor
            wheel?.held == true || edit.pressed != null || edit.editingStep != null
        }.collect { playing ->
            when {
                playing == PAGE_HELD -> waitingForPage = true
                playing < 0 -> Unit
                playing == selectedPage -> waitingForPage = false
                !waitingForPage -> selectedPage = playing
            }
        }
    }

    val shapeMedium = MaterialTheme.shapes.medium
    val paddingSmall = 2.dp
    val quickWidth = key(confirmationSession) { rememberSaveable { mutableFloatStateOf(0f) } }
    val quickMemory = key(confirmationSession) { rememberSaveableStateHolder() }
    val currentOnAction by rememberUpdatedState(onAction)
    var configuringTiming by rememberSaveable { mutableStateOf(false) }
    val openTiming = dropUnlessResumed {
        configuringTiming = true
        currentOnAction(ConfigAction)
    }

    LifecycleResumeEffect(Unit) {
        currentOnAction(ResumeAction)
        onPauseOrDispose {
            currentOnAction(ReleaseBassPadAction)
            currentOnAction(BassTouchesAction(emptyList()))
        }
    }

    PredictiveBackProgress(
        onProgress = { backProgress = it },
        onBack = { if (showLive) showLive = false else currentOnAction(FocusAction(false)) },
        enabled = !state.showConfig &&
            !state.showExport &&
            (state.showFocus || showLive)
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(palette.body)
            .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Vertical))
            .padding(start = paddingSmall, top = paddingSmall)
    ) {
        // Budget the shared toolbar controls using the current text scale.
        val density = LocalDensity.current
        val fontScale = density.fontScale.coerceAtLeast(1f)
        val timingWidth = 38.dp * fontScale
        val timingGap = 2.dp
        val timing = remember(state.lfoSource) { TimingDrag() }
        val toolbarButtonWidth = (maxWidth * .055f).coerceIn(36.dp, 56.dp)
        val voiceButtonWidth = (maxWidth * .06f).coerceIn(36.dp, 64.dp) - paddingSmall
        val buttonWidth = ((toolbarButtonWidth + voiceButtonWidth) / 2f * 1.1f).coerceAtLeast(48.dp)
        val fxWidth = if (state.selectedChannel in 0..5) buttonWidth - 4.dp else buttonWidth
        val voiceRailWidth = buttonWidth.coerceAtLeast(76.dp) * fontScale + paddingSmall
        val voiceGap = if (state.showFocus) 6.dp else 4.dp
        val drumWidthWithFx = maxWidth - voiceRailWidth - voiceGap - paddingSmall - fxWidth
        val controls = if (!state.showFocus && state.selectedChannel in state.voiceSettings.indices) {
            remember(quickWidth, maxWidth, voiceRailWidth, keys.open) {
                QuickPanel(quickWidth, maxWidth, voiceRailWidth + voiceGap, keys.open)
            }
        } else {
            null
        }
        val wheelRightEdge = with(density) { (maxWidth - paddingSmall - 6.dp).toPx() }
        val toolbarHeight = (maxHeight * .18f).coerceIn(56.dp, 80.dp)
        val toolbarButtonSize = toolbarHeight - paddingSmall
        val compactButtonSize = toolbarButtonSize * .9f
        val toolbarRowHeight = maxOf(compactButtonSize + paddingSmall, 48.dp * fontScale)
        val voiceRowsHeight = maxHeight - toolbarRowHeight - paddingSmall * sequencerChannelOrder.size
        val voiceRowHeight = (voiceRowsHeight / sequencerChannelOrder.size).coerceAtLeast(0.dp)
        // Keep room for the preset title on narrow displays.
        val transportWidth = (maxWidth * .054f).coerceIn(32.dp, buttonWidth - 2.dp)
        val transportSlot = Modifier.width(transportWidth).height(compactButtonSize)
        // Fit four square faces beside the seven transport slots and the timing controls.
        var presetHeight by remember { mutableStateOf(35.dp * fontScale + 8.dp) }
        val previewBudget = maxWidth - transportWidth * 7 - paddingSmall * 7 - 8.dp -
            timingWidth * 3 - timingGap * 2 - 88.dp
        val faceLimit = (previewBudget / 4 - 2.dp).coerceAtLeast(26.dp)
        val previewSide = minOf(presetHeight + 4.dp, compactButtonSize, faceLimit)
        val sliderStart = transportWidth + paddingSmall * 2
        val travel = with(density) { (maxWidth - sliderStart).toPx() }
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
            FocusTheme {
                CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.labelSmall) {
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
            }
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
                    val waitingToPlay = state.transportRequested && !state.isPlaying
                    IconButton(
                        icon = if (waitingToPlay) Icons.Filled.Close else Icons.Filled.PlayArrow,
                        description = if (waitingToPlay) R.string.cancel else R.string.description_play,
                        selected = state.isPlaying,
                        unselectedBackground = palette.panel,
                        unselectedTint = palette.label,
                        selectedBackground = palette.selection,
                        selectedTint = palette.body,
                        modifier = transportSlot,
                        iconPadding = AppTheme.dimens.paddingMedium * .9f,
                        onClick = dropUnlessResumed {
                            currentOnAction(PlayPauseAction)
                        }
                    )
                    Spacer(Modifier.width(paddingSmall))
                    val hasSelectedVoice = state.selectedChannel in ChannelName.entries.indices
                    SequencerMenu(
                        modifier = transportSlot,
                        editing = state.showFocus && !showLive,
                        history = history,
                        onRestore = { currentOnAction(RestoreEditAction(it)) },
                        doubleTapTogglesFocus = !showLive && (state.showFocus || hasSelectedVoice),
                        onVoiceSettings = if (hasSelectedVoice) {
                            { voiceMenu = state.selectedChannel }
                        } else {
                            null
                        },
                        onEdit = {
                            currentOnAction(FocusAction(showLive || !state.showFocus))
                            showLive = false
                        },
                        onTheme = { currentOnAction(ChangeThemeAction(it)) },
                        onSettings = {
                            configuringTiming = false
                            currentOnAction(ConfigAction)
                        },
                        onExport = { currentOnAction(ExportAction) },
                        onReset = { if (state.settingsReady) showResetConfirmation = true },
                        onDebug = hapticClick { currentOnAction(DebugAction(state.debug)) },
                        onRandomize = {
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
                    )
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically
                    ) transport@{
                        Spacer(Modifier.width(paddingSmall))
                        Image(
                            painter = painterResource(R.drawable.live_band),
                            contentDescription = stringResource(R.string.live_mode),
                            colorFilter = bandFilter,
                            modifier = transportSlot
                                .semantics { selected = showLive }
                                .clickable(role = Role.Button) { showLive = !showLive }
                                .background(
                                    if (showLive) palette.selection else palette.toolbar(3),
                                    MaterialTheme.shapes.small
                                )
                        )
                        if (showLive) return@transport
                        Spacer(Modifier.width(6.dp))
                        PatternControls(
                            sequence = state.sequence,
                            expression = state.performance.expression,
                            page = page,
                            length = visibleSteps.value,
                            playhead = playhead,
                            source = state.lfoSource,
                            presetKey = state.presetKey,
                            committedSteps = state.steps,
                            onPageDelete = if (state.showFocus || activeWheel != null) {
                                null
                            } else {
                                { index ->
                                    currentOnAction(DeletePageAction(index, state.steps))
                                    if (selectedPage >= index && selectedPage > 0) selectedPage--
                                }
                            },
                            onPageChange = { destination ->
                                selectedPage = destination
                                waitingForPage = follow &&
                                    (
                                        playhead.step < 0 ||
                                            playhead.step / Patch.PAGE_STEPS != destination
                                        )
                            },
                            onPageAdd = { destination ->
                                currentOnAction(
                                    ChangeStepsAction(Steps((destination + 1) * Patch.PAGE_STEPS))
                                )
                                selectedPage = destination
                                waitingForPage = follow
                            },
                            onPagePaste = { currentOnAction(it) },
                            buttonHeight = previewSide
                        )
                        Spacer(Modifier.width(2.dp))
                        Row(
                            Modifier.weight(1f).height(IntrinsicSize.Min)
                                .onSizeChanged { presetHeight = with(density) { it.height.toDp() } }
                                .clip(shapeMedium).border(1.dp, palette.edge, shapeMedium),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val presetTitle = if (bank == null) {
                                state.title
                            } else {
                                soundName ?: ChannelName.entries[state.selectedChannel].name
                            }
                            Column(
                                Modifier.weight(1f).fillMaxHeight()
                                    .combinedClickable(
                                        role = Role.Button,
                                        onClick = dropUnlessResumed { onClickPatch(bank) },
                                        onLongClick = {
                                            Toast.makeText(context, presetTitle, Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                    .padding(start = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    stringResource(R.string.preset_manager).uppercase(),
                                    color = palette.voiceLabel,
                                    fontSize = 9.sp,
                                    lineHeight = 11.sp,
                                    maxLines = 1
                                )
                                Text(
                                    text = presetTitle,
                                    color = palette.label,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = sequencerFont),
                                    overflow = TextOverflow.Ellipsis,
                                    softWrap = false,
                                    maxLines = 1
                                )
                            }
                            key(state.lfoSource) {
                                TimingColumn(
                                    TimingControl.STEPS,
                                    state.steps.value,
                                    timingWidth,
                                    travel,
                                    timing,
                                    onAction,
                                    openTiming
                                )
                                Spacer(Modifier.width(timingGap))
                                TimingColumn(
                                    TimingControl.BPM,
                                    state.tempo.value,
                                    timingWidth,
                                    travel,
                                    timing,
                                    onAction,
                                    openTiming
                                )
                                Spacer(Modifier.width(timingGap))
                                TimingColumn(
                                    TimingControl.SWING,
                                    state.swing.value,
                                    timingWidth,
                                    travel,
                                    timing,
                                    onAction,
                                    openTiming
                                )
                            }
                        }
                        Spacer(Modifier.width(paddingSmall))
                        IconButton(
                            icon = AppIcons.cut,
                            caption = "CUT",
                            description = if (state.showFocus) {
                                R.string.description_cut_effects
                            } else {
                                R.string.description_panic
                            },
                            selected = false,
                            unselectedBackground = palette.toolbar(0),
                            unselectedTint = palette.buttonInk(palette.toolbar(0), palette.label),
                            modifier = transportSlot,
                            onClick = dropUnlessResumed {
                                currentOnAction(if (state.showFocus) CutEffectsAction else PanicAction)
                            }
                        )
                        Spacer(Modifier.width(paddingSmall))
                    }
                }
                if (showLive) return@toolbar
                LfoShortcut(
                    active = state.performance.lfos.any { it.enabled },
                    selected = effectsPanel == "LFO",
                    onClick = {
                        if (!state.showFocus) currentOnAction(FocusAction(true))
                        effectsPanel = if (effectsPanel == "LFO") null else "LFO"
                    },
                    modifier = transportSlot
                )
                Spacer(Modifier.width(paddingSmall))
                RecordButton(
                    voice = null,
                    enabled = !state.showFocus,
                    recording = !state.showFocus && recordMode != RecordMode.OFF,
                    overdub = recordMode == RecordMode.OVERDUB,
                    onTap = {
                        if (recordMode == RecordMode.OFF) {
                            recordMode = RecordMode.RECORD
                        } else {
                            recordMode = RecordMode.OFF
                            currentOnAction(DisarmStepAction)
                        }
                    },
                    onHold = {
                        recordMode = if (recordMode == RecordMode.RECORD) RecordMode.OVERDUB else RecordMode.RECORD
                    },
                    modifier = transportSlot,
                    pulse = if (capture != RecordMode.OFF) playhead else null
                )
                Spacer(Modifier.width(paddingSmall))
                if (state.showFocus) {
                    val fxLabel = stringResource(if (fxVisible) R.string.hide_fx_buttons else R.string.show_fx_buttons)
                    FocusTheme {
                        TextButton(
                            text = "FX",
                            buttonGroup = 3,
                            selected = fxVisible,
                            enabled = state.settingsReady,
                            modifier = transportSlot.semantics { contentDescription = fxLabel },
                            onClick = {
                                if (editingEffect) effectsPanel = null
                                currentOnAction(ChangeSettingsAction(BooleanSetting.FOCUS_FX_VISIBLE, !fxVisible))
                            }
                        )
                    }
                } else {
                    val followLabel = stringResource(R.string.follow)
                    TextButton(
                        text = followLabel,
                        selected = follow,
                        enabled = state.settingsReady,
                        uppercase = false,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = sequencerFont),
                        enabledBackground = if (follow) palette.voiceSelected else palette.toolbar(3),
                        modifier = transportSlot.semantics { contentDescription = followLabel },
                        content = { _ -> FollowGlyph(follow) },
                        onClick = { currentOnAction(ChangeSettingsAction(BooleanSetting.FOLLOW, !follow)) }
                    )
                }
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
                    sequencerChannelOrder.forEachIndexed { row, index ->
                        val channelName = ChannelName.entries[index]
                        val isMuted = state.mutedChannels.contains(index)
                        val selected = selectedLane == index
                        val fill = palette.voiceButtonFill(selected, isMuted, row / 2)
                        val selectedInk = palette.buttonInk(fill, palette.selection)
                        val accent = if (activeWheel?.channel == index) {
                            var bright by remember(activeWheel) { mutableStateOf(true) }
                            LaunchedEffect(activeWheel) {
                                while (true) {
                                    kotlinx.coroutines.delay(350L)
                                    bright = !bright
                                }
                            }
                            if (bright) selectedInk else lerp(palette.edge, selectedInk, .55f)
                        } else {
                            selectedInk
                        }
                        TextButton(
                            text = channelName.name,
                            uppercase = false,
                            selected = selected,
                            enabledBackground = fill,
                            faceModifier = Modifier.padding(vertical = 2.dp).voiceButtonFrame(palette),
                            shape = voiceButtonShape,
                            content = {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    if (selected) {
                                        Spacer(
                                            Modifier.align(Alignment.CenterStart)
                                                .fillMaxHeight().width(3.dp).background(accent)
                                        )
                                    }
                                    Text(
                                        channelName.name,
                                        color = if (selected) accent else palette.buttonInk(fill, palette.voiceLabel),
                                        fontFamily = sequencerFont,
                                        fontSize = 15.sp,
                                        maxLines = 1
                                    )
                                }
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
                                        preview.pointer = down.position - Offset(size.width.toFloat(), size.height / 2f)
                                        wheel = preview
                                        currentOnAction(SelectChannelAction(index))
                                        wheelText = saved?.toString() ?: "Auto"
                                        var value = saved?.coerceAtMost(maximum) ?: (maximum + 1)
                                        var anchor = down.position.x
                                        var edge = 0
                                        var changed = false
                                        var repeatAt = 0L
                                        fun move(delta: Int) {
                                            // Auto follows the current global length.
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
                                                val event = if (edge == 0) {
                                                    awaitPointerEvent(PointerEventPass.Initial)
                                                } else {
                                                    val remaining = repeatAt - SystemClock.uptimeMillis()
                                                    withTimeoutOrNull(remaining.coerceAtLeast(1)) {
                                                        awaitPointerEvent(PointerEventPass.Initial)
                                                    }
                                                }
                                                if (event == null) {
                                                    move(edge)
                                                    repeatAt = SystemClock.uptimeMillis() + 130
                                                    continue
                                                }
                                                val p = event.changes.firstOrNull { it.id == down.id } ?: break
                                                val point = p.position
                                                if (p.isConsumed || !point.x.isFinite() || !point.y.isFinite()) break
                                                preview.pointer = point - Offset(size.width.toFloat(), size.height / 2f)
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
                            onClick = {
                                // Select on the first release, even while a fader is being dragged.
                                if (!selected) currentOnAction(SelectChannelAction(index))
                                val now = SystemClock.uptimeMillis()
                                val interval = now - lastVoiceTap
                                val double = lastVoice == index &&
                                    interval >= tapConfig.doubleTapMinTimeMillis &&
                                    interval <= tapConfig.doubleTapTimeoutMillis
                                lastVoiceTap = now
                                lastVoice = if (double) -1 else index
                                if (double) voiceMenu = index
                            }
                        )
                    }
                }
                Spacer(Modifier.width(voiceGap))
                Box(modifier = Modifier.weight(1f)) {
                    val focusVisible = state.showFocus && state.selectedChannel != Channel.NONE_ID
                    val sequenceId = state.sequenceId
                    StepSequencer(
                        covered = focusVisible,
                        sequenceId = sequenceId,
                        sequence = state.sequence,
                        sequenceLength = visibleSteps,
                        committedSteps = state.steps,
                        mutedChannels = state.mutedChannels,
                        laneLengths = remember(state.performance.tracks, state.steps) {
                            LaneLengths.from(state.performance.tracks, state.steps)
                        },
                        staticHighlight = staticHighlight,
                        wheel = wheel,
                        page = page,
                        playhead = if (gridVisible) playhead else null,
                        controls = controls,
                        expression = state.performance.expression,
                        editor = editor,
                        clipboardReady = state.clipboardReady,
                        keys = if (focusVisible) null else keys,
                        keyboardTarget = if (keys.open) manualTarget else state.keyboardTarget,
                        onKeyboardTap = if (keys.open) {
                            { channel, step, erase ->
                                when {
                                    capture != RecordMode.OFF -> currentOnAction(SelectChannelAction(channel))
                                    erase -> currentOnAction(KeyboardStepAction(ArmedStep(channel, step), emptyList()))
                                    else -> currentOnAction(ArmStepAction(channel, step))
                                }
                            }
                        } else {
                            null
                        },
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
                        modifier = Modifier.padding(top = 4.dp, end = quickHandleWidth + quickHandleGap, bottom = 2.dp),
                        onSequenceChange = { sequence, cell ->
                            currentOnAction(ChangeSequenceAction.Paint(sequenceId, sequence, cell))
                        }
                    )
                    if (controls != null) {
                        QuickControls(
                            state,
                            controls,
                            keys,
                            quickMemory,
                            onAction,
                            onEffect = { effect ->
                                currentOnAction(FocusAction(true))
                                effectsPanel = effect.panel
                            },
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    if (focusVisible) {
                        FocusEditor(alpha = 1f - backProgress) {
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
                                    QuickParameters.bassOutputGain.read(state, 6)
                                        ?: QuickParameters.bassOutputGain.default,
                                    onAction,
                                    Modifier.weight(1f).padding(top = paddingSmall),
                                    menuHeight = voiceRowHeight,
                                    page = bassPage.coerceAtLeast(0),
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
                                key(state.selectedChannel, state.lfoSource) {
                                    DrumControls(
                                        state,
                                        onAction,
                                        widthWithFx = drumWidthWithFx,
                                        modifier = Modifier.weight(1f).padding(top = paddingSmall)
                                    )
                                }
                            }
                        }
                    }
                    if (activeWheel != null) LaneLengthReadout(activeWheel, wheelText)
                }
                if (state.showFocus && fxVisible) {
                    FocusTheme {
                        SequenceControls(
                            modifier = Modifier.padding(start = paddingSmall).width(fxWidth),
                            effectsPanel = effectsPanel,
                            bypassedEffects = state.bypassedEffects,
                            onBypassChange = { effect, bypass ->
                                currentOnAction(SetEffectBypassAction(effect, bypass))
                            },
                            onEffectsPanel = { effect ->
                                effectsPanel = if (effectsPanel == effect) null else effect
                            }
                        )
                    }
                }
            }
        }
        if (!showLive && !state.showFocus) {
            SequencerKeyboard(
                keys,
                ((maxHeight - toolbarRowHeight - 6.dp) * .75f).coerceAtLeast(0.dp),
                controls,
                state,
                manualTarget,
                recordMode,
                onAction,
                modifier = Modifier.align(Alignment.BottomEnd)
            )
        }
        if (!showLive) {
            TimingSlider(
                timing,
                Modifier.fillMaxWidth().height(toolbarRowHeight).padding(start = sliderStart).zIndex(2f)
            )
        }
    }

    when {
        voiceMenu >= 0 -> VoiceMenu(
            voice = voiceMenu,
            onDismiss = { voiceMenu = -1 },
            onBank = { onClickPatch(if (voiceMenu == 6) "Bass" else "Retro") },
            onChange = { randomize -> currentOnAction(VoiceSoundAction(voiceMenu, randomize)) }
        )
        showResetConfirmation -> ConfirmChoice(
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
        showRandomizeConfirmation -> ConfirmChoice(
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
        state.showConfig && configuringTiming -> TimingDialog(
            configId = state.configId,
            tempo = state.tempo.value,
            swing = state.swing.value,
            steps = state.steps.value,
            onAction = { edit, gesture ->
                if (state.voiceSettings.isNotEmpty()) currentOnAction(DraftEdit(state.lfoSource, edit, gesture))
            },
            onDismiss = { currentOnAction(DismissAction) }
        )
        state.showConfig -> SettingsDialog(
            settings = state.settings,
            onChange = { setting, enabled -> currentOnAction(ChangeSettingsAction(setting, enabled)) },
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

internal val voiceButtonShape = RoundedCornerShape(6.dp)

internal fun SequencerPalette.voiceButtonFill(selected: Boolean, muted: Boolean, group: Int = 0): Color =
    if (muted) MutedChannel else button(group, selected)

internal fun Modifier.voiceButtonFrame(palette: SequencerPalette): Modifier =
    clip(voiceButtonShape).border(1.dp, palette.voiceOutline, voiceButtonShape)

@Composable
private fun FocusEditor(alpha: Float, content: @Composable RowScope.() -> Unit) {
    FocusTheme {
        Row(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.surface.copy(alpha = alpha))
                .alpha(alpha)
                // Catch panel gutters so they cannot edit the sequencer underneath.
                .pointerInput(Unit) { detectTapGestures {} },
            content = content
        )
    }
}

@Composable
internal fun RecordButton(
    voice: Int?,
    recording: Boolean,
    overdub: Boolean,
    onTap: () -> Unit,
    onHold: (() -> Unit)?,
    modifier: Modifier = Modifier,
    pulse: SequencerPlayhead? = null,
    enabled: Boolean = true
) {
    val palette = LocalSequencerPalette.current
    val configuration = LocalViewConfiguration.current
    val record = stringResource(R.string.description_record)
    val description = if (voice == null) record else "${ChannelName.entries[voice].name} $record"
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
                        voice == null -> palette.toolbar(2)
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
                    enabled = enabled,
                    role = Role.Button,
                    onLongClickLabel = holdLabel.takeIf { recording && onHold != null },
                    onLongClick = if (recording && onHold != null) hapticClick(onHold) else null,
                    onClick = dropUnlessResumed(block = onTap)
                ),
            contentAlignment = Alignment.Center
        ) {
            if (voice == null) {
                val color = when {
                    !enabled -> Color.Gray
                    !recording -> palette.buttonInk(palette.toolbar(2), palette.edge)
                    overdub -> Color(0xFF22B6FF)
                    else -> Color(0xFFFF594F)
                }
                Spacer(
                    Modifier.size(18.dp).drawBehind {
                        val alpha = if (pulse == null) 1f else .5f + pulse.glow * .5f
                        drawCircle(color, alpha = alpha)
                    }
                )
            } else {
                Spacer(Modifier.size(12.dp).background(MaterialTheme.colorScheme.onSurface, CircleShape))
            }
        }
    }
}

@Composable
private fun LaneLengthReadout(preview: TrackLengthPreview, text: String) {
    val palette = LocalSequencerPalette.current
    val row = sequencerChannelOrder.indexOf(preview.channel)
    val shape = RoundedCornerShape(6.dp)
    Text(
        ChannelName.entries[preview.channel].name + "  " + text,
        color = palette.label,
        fontFamily = sequencerFont,
        fontSize = 16.sp,
        modifier = Modifier.layout { measurable, constraints ->
            val label = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val gap = 12.dp.roundToPx()
            layout(width, height) {
                val pointer = preview.pointer
                val y = ((row + .5f) * height / Patch.CHANNELS + pointer.y).toInt()
                val above = y - gap - label.height
                label.place(
                    (pointer.x.toInt() - label.width / 2).coerceIn(0, width - label.width),
                    (if (above >= 0) above else y + gap).coerceIn(0, height - label.height)
                )
            }
        }.background(palette.panel, shape).border(1.dp, palette.selection, shape)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    )
}

@Composable
private fun LfoShortcut(active: Boolean, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalSequencerPalette.current
    val description = stringResource(R.string.preset_lfos)
    val fill = if (selected) palette.voiceSelected else palette.toolbar(1)
    TextButton(
        text = description,
        selected = selected,
        modifier = modifier.semantics { contentDescription = description },
        enabledBackground = fill,
        faceModifier = if (selected) {
            Modifier.border(1.dp, palette.selection, MaterialTheme.shapes.small)
        } else {
            Modifier
        },
        onClick = onClick,
        content = {
            Spacer(
                Modifier.fillMaxSize().padding(9.dp).drawWithCache {
                    val w = size.width
                    val y = size.height / 2f
                    val wave = Path().apply {
                        moveTo(0f, y)
                        cubicTo(w * .16f, 0f, w * .34f, 0f, w * .5f, y)
                        cubicTo(w * .66f, 2 * y, w * .84f, 2 * y, w, y)
                    }
                    val stroke = Stroke(2.dp.toPx())
                    val ink = when {
                        active -> palette.buttonInk(fill, palette.accent)
                        palette.lightMode -> palette.buttonInk(fill, palette.label).copy(alpha = .6f)
                        else -> Color.White.copy(alpha = .6f)
                    }
                    onDrawBehind { drawPath(wave, ink, style = stroke) }
                }
            )
        }
    )
}

@Composable
private fun FollowGlyph(active: Boolean) {
    val palette = LocalSequencerPalette.current
    Spacer(
        Modifier.fillMaxSize().padding(horizontal = 6.dp).drawWithCache {
            val unit = minOf(size.width / 32f, size.height / 24f)
            val x = size.width / 2f
            val y = size.height / 2f
            val fill = if (active) palette.voiceSelected else palette.toolbar(3)
            val ink = palette.buttonInk(fill, if (active) palette.selection else palette.voiceLabel)
            val trace = palette.buttonInk(fill, if (active) palette.accent else palette.edge)
            val gate = Path().apply {
                moveTo(x - 6 * unit, y - 10 * unit)
                lineTo(x + 6 * unit, y)
                lineTo(x - 6 * unit, y + 10 * unit)
                close()
            }
            val outline = Stroke(2 * unit)
            onDrawBehind {
                drawLine(trace, Offset(x - 16 * unit, y), Offset(x - 6 * unit, y), 2 * unit)
                drawLine(trace, Offset(x + 6 * unit, y), Offset(x + 16 * unit, y), 2 * unit)
                if (active) drawPath(gate, ink.copy(alpha = .24f))
                drawPath(gate, ink, style = outline)
                drawCircle(ink, 1.5f * unit, Offset(x - 2 * unit, y))
            }
        }
    )
}

@Composable
private fun HistoryButton(label: Int, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalSequencerPalette.current
    val redo = label == R.string.menu_redo
    Box(
        modifier.height(36.dp).clickable(
            enabled = enabled,
            role = Role.Button,
            onClick = dropUnlessResumed(block = onClick)
        ),
        contentAlignment = if (redo) Alignment.Center else Alignment.CenterStart
    ) {
        Text(
            stringResource(label),
            modifier = if (redo) Modifier else Modifier.padding(start = 10.dp),
            color = if (enabled) palette.selection else palette.voiceLabel.copy(alpha = .55f),
            fontFamily = sequencerFont,
            fontSize = 13.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun SequencerMenu(
    editing: Boolean,
    history: EditAvailability?,
    onRestore: (Boolean) -> Unit,
    doubleTapTogglesFocus: Boolean,
    onVoiceSettings: (() -> Unit)?,
    onEdit: () -> Unit,
    onTheme: (ThemeChoice) -> Unit,
    onSettings: () -> Unit,
    onExport: () -> Unit,
    onReset: () -> Unit,
    onDebug: (() -> Unit)?,
    onRandomize: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalSequencerPalette.current
    var open by remember { mutableStateOf(false) }
    var themes by remember { mutableStateOf(false) }
    Box(modifier) {
        val configuration = LocalViewConfiguration.current
        CompositionLocalProvider(
            LocalViewConfiguration provides remember(configuration) {
                object : ViewConfiguration by configuration {
                    override val longPressTimeoutMillis = 250L
                }
            }
        ) {
            IconButton(
                icon = Icons.Filled.Menu,
                description = R.string.sequencer_menu,
                selected = open,
                unselectedTint = palette.buttonInk(palette.toolbar(2), palette.label),
                selectedBackground = palette.selection,
                selectedTint = palette.body,
                modifier = Modifier.fillMaxSize(),
                unselectedBackground = palette.toolbar(2),
                onDoubleClick = if (doubleTapTogglesFocus) onEdit else null,
                onLongClick = onVoiceSettings,
                onClick = {
                    themes = false
                    open = true
                }
            )
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.width(if (themes) 320.dp else 180.dp),
            shape = RoundedCornerShape(6.dp),
            border = BorderStroke(1.dp, palette.voiceOutline),
            containerColor = palette.panel
        ) {
            @Composable
            fun Choice(label: Int, theme: ThemeChoice) {
                val option = theme.palette(palette.lightMode)
                val active = option === palette
                Row(
                    Modifier.fillMaxWidth().background(option.voice)
                        .semantics { selected = active }
                        .clickable(role = Role.RadioButton) {
                            open = false
                            if (!active) onTheme(theme)
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Spacer(Modifier.size(10.dp).background(option.selection, CircleShape))
                    Text(
                        stringResource(label),
                        modifier = Modifier.weight(1f),
                        color = option.label,
                        fontFamily = sequencerFont,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                    if (active) {
                        Icon(Icons.Filled.Check, null, Modifier.size(16.dp), tint = option.selection)
                    }
                }
            }

            @Composable
            fun Shortcut(label: Int, alternate: Boolean, action: () -> Unit, hold: (() -> Unit)? = null) {
                val submenu = label == R.string.menu_themes
                Row(
                    Modifier.width(180.dp)
                        .background(if (alternate) palette.panel else palette.voice)
                        .combinedClickable(
                            role = Role.Button,
                            onClick = dropUnlessResumed {
                                if (!submenu) open = false
                                action()
                            },
                            onLongClick = hold?.let { callback ->
                                {
                                    open = false
                                    callback()
                                }
                            }
                        )
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(label),
                        modifier = Modifier.weight(1f),
                        color = when {
                            label != R.string.menu_reset -> palette.label
                            palette.lightMode -> Color(0xFF871D22)
                            else -> Color(0xFFFFAB91)
                        },
                        fontFamily = sequencerFont,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                    val icon = when (label) {
                        R.string.menu_settings -> Icons.Filled.SettingsIcon
                        R.string.menu_themes -> null
                        R.string.export_wave_file -> AppIcons.fileDownload
                        R.string.menu_randomize -> AppIcons.casino
                        R.string.menu_reset -> AppIcons.eraser
                        else -> AppIcons.pencilTip
                    }
                    val iconSize = Modifier.size(18.dp)
                    if (icon != null) {
                        Icon(icon, null, iconSize, tint = palette.selection)
                    } else {
                        Spacer(
                            iconSize.padding(2.dp).drawBehind {
                                val stroke = 1.5.dp.toPx()
                                drawCircle(palette.selection, (size.minDimension - stroke) / 2f, style = Stroke(stroke))
                                drawArc(palette.selection, 90f, 180f, true)
                            }
                        )
                    }
                }
            }
            Shortcut(if (editing) R.string.description_exit_focus else R.string.description_focus, true, onEdit)
            val undoLabel = when (history?.kind) {
                EditKind.CONTROL -> R.string.undo_control
                EditKind.STEP -> R.string.undo_step
                EditKind.NOTE -> R.string.undo_note
                EditKind.RECORDING -> R.string.undo_recording
                EditKind.RESET -> R.string.undo_reset
                EditKind.RANDOMIZE -> R.string.undo_randomize
                null -> R.string.menu_undo
            }
            Row(Modifier.width(180.dp).background(palette.voice), verticalAlignment = Alignment.CenterVertically) {
                fun restore(redo: Boolean) {
                    open = false
                    onRestore(redo)
                }
                HistoryButton(undoLabel, history?.redo == false, { restore(false) }, Modifier.weight(1f))
                Spacer(Modifier.width(1.dp).height(18.dp).background(palette.voiceOutline))
                HistoryButton(R.string.menu_redo, history?.redo == true, { restore(true) }, Modifier.width(48.dp))
            }
            Shortcut(R.string.menu_settings, false, onSettings)
            Row {
                Column {
                    Shortcut(R.string.menu_themes, true, { themes = !themes })
                    Shortcut(R.string.export_wave_file, false, onExport)
                    Shortcut(R.string.menu_randomize, true, onRandomize)
                    Shortcut(R.string.menu_reset, false, onReset, onDebug)
                }
                if (themes) {
                    Column(Modifier.weight(1f)) {
                        Choice(R.string.theme_flint, ThemeChoice.FLINT)
                        if (palette.lightMode) {
                            Choice(R.string.theme_caldera, ThemeChoice.CALDERA)
                            Choice(R.string.theme_regatta, ThemeChoice.REGATTA)
                        } else {
                            Choice(R.string.theme_high_noon, ThemeChoice.HIGH_NOON)
                        }
                        Choice(R.string.theme_oracle, ThemeChoice.ORACLE)
                        Choice(R.string.theme_hilltop, ThemeChoice.HILLTOP)
                        Choice(R.string.theme_shore, ThemeChoice.SHORE)
                        Choice(R.string.theme_afterglow, ThemeChoice.AFTERGLOW)
                        Choice(R.string.theme_meteor, ThemeChoice.METEOR)
                        Choice(R.string.theme_starlight, ThemeChoice.STARLIGHT)
                        if (palette.lightMode) Choice(R.string.theme_high_noon, ThemeChoice.HIGH_NOON)
                        Choice(R.string.theme_copper_cove, ThemeChoice.COPPER_COVE)
                    }
                }
            }
        }
    }
}
