package atrapos.dmach.machine.ui

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import atrapos.dmach.R
import atrapos.dmach.core.AppIcons
import atrapos.dmach.data.BassPitch
import atrapos.dmach.data.FocusEffect
import atrapos.dmach.data.Patch
import atrapos.dmach.data.PresetKey
import atrapos.dmach.data.Synth
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.ChangeEffectsAction
import atrapos.dmach.machine.state.ChannelTapAction
import atrapos.dmach.machine.state.DrumHitAction
import atrapos.dmach.machine.state.DrumHitGesture
import atrapos.dmach.machine.state.LiveArm
import atrapos.dmach.machine.state.LiveArmAction
import atrapos.dmach.machine.state.LiveDrumAction
import atrapos.dmach.machine.state.LiveNotesAction
import atrapos.dmach.machine.state.SelectChannelAction
import atrapos.dmach.machine.state.TrackVolumeAction
import atrapos.dmach.machine.state.ViewState
import atrapos.dmach.machine.state.VoiceSends
import atrapos.dmach.playback.NativeSequencer
import atrapos.dmach.playback.RatchetCommand
import kotlin.math.roundToInt

private const val PITCH_BEND_RANGE_CENTS = 200f
private val channelNameFontSize = 11.5.sp

private val livePadNames = listOf("BD", "SD", "CLP", "TOM", "COW", "HH", "BASS", "POLY")

internal class LiveNoteContacts {
    private var pad: Int? = null
    private var keys: List<Int> = emptyList()

    fun padChanged(note: Int?): List<Int> {
        pad = note
        if (note == null || note in keys) return if (keys.size <= 8) keys else keys.takeLast(8)
        return (keys + note).takeLast(8)
    }

    fun keysChanged(notes: List<Int>): List<Int> {
        // syncNotes supplies a fresh snapshot of distinct pitches. Keep all keys
        // until merging the pad, which takes precedence only on key changes.
        keys = notes
        val held = pad ?: return if (notes.size <= 8) notes else notes.takeLast(8)
        return (listOf(held) + notes).distinct().takeLast(8)
    }
}

private val liveSendEffects = listOf(
    FocusEffect.PLATEAU to "Rev",
    FocusEffect.DELAY to "Dly",
    FocusEffect.SAT to "Sat",
    FocusEffect.MODAL to "Mod"
)

internal class LiveKnobMeterState {
    var level by mutableFloatStateOf(0f)
    var touches by mutableIntStateOf(0)
        private set

    fun start(value: Float) {
        level = value
        touches++
    }
}

@Composable
private fun LiveKnobMeter(meter: LiveKnobMeterState, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(50)
    val flash = remember(meter) { Animatable(0f) }
    val touches = meter.touches
    LaunchedEffect(meter, touches) {
        if (touches > 0) {
            flash.snapTo(1f)
            flash.animateTo(0f, tween(220))
        }
    }
    Canvas(modifier.clip(shape).background(colors.surfaceContainer)) {
        val height = size.height * meter.level.coerceIn(0f, 1f)
        drawRect(colors.primary, Offset(0f, size.height - height), Size(size.width, height))
        val stroke = 1.dp.toPx()
        val inset = stroke / 2
        drawRoundRect(
            lerp(colors.outline, colors.onSurface, flash.value),
            topLeft = Offset(inset, inset),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius((size.width - stroke) / 2),
            style = Stroke(stroke)
        )
    }
}

@Composable
internal fun LiveSurface(
    state: ViewState,
    channel: Int,
    playhead: SequencerPlayhead,
    retracted: Boolean,
    recorder: LiveRecorder,
    onToggle: () -> Unit,
    toolbarWidth: Dp,
    toolbarHeight: Dp,
    onRatchetRate: (Int, Int) -> Unit,
    onRatchetCommand: (Int, RatchetCommand, Int) -> Unit,
    onAction: (Action) -> Unit
) {
    // LIVE always follows the global pattern, independently of Sequencer's Follow preference.
    val lastPage = (state.steps.value - 1) / Patch.PAGE_STEPS
    val pageStart = remember(playhead, lastPage) {
        derivedStateOf(structuralEqualityPolicy()) {
            (playhead.step / Patch.PAGE_STEPS).coerceIn(0, lastPage) * Patch.PAGE_STEPS
        }
    }
    val octaves = remember { Array(sequencerChannelOrder.size) { mutableIntStateOf(0) } }
    var armedMask by remember(state.presetKey) { mutableIntStateOf(0) }
    var overdubMask by remember(state.presetKey) { mutableIntStateOf(0) }
    var editingSend by remember(state.presetKey) { mutableStateOf<Pair<Int, FocusEffect>?>(null) }
    val auditions = remember { Array(sequencerChannelOrder.size) { mutableIntStateOf(0) } }
    val triggerPulses = remember { Array(sequencerChannelOrder.size) { mutableIntStateOf(0) } }
    val voicePadPresses = remember { Array(sequencerChannelOrder.size) { mutableStateOf(false) } }
    val noteContacts = remember(state.presetKey, state.lfoSource) { Array(2) { LiveNoteContacts() } }
    // Only the red latch belongs to this LIVE session. The row switches belong to the preset.
    val ratchetLatches = remember(state.lfoSource) { Array(Patch.CHANNELS) { mutableStateOf(false) } }

    var rollTarget by remember(state.presetKey) { mutableStateOf<Int?>(null) }
    var randomTarget by remember(state.presetKey) { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val currentState by rememberUpdatedState(state)
    val dispatchRatchet by rememberUpdatedState(onRatchetCommand)
    val gestures = remember(state.presetKey, state.lfoSource) {
        Array(sequencerChannelOrder.size) { voice ->
            LivePerformanceGesture(scope) { command ->
                dispatchRatchet(voice, command, currentState.performance.tracks[voice].ratchetRate)
            }
        }
    }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    // Machine supplies the 2 dp start inset. Mirror it on the right.
    val endInset = 2.dp
    val padInset = 2.dp
    // Machine's start inset mirrors endInset. Round the two layout paddings separately.
    val rollExtension = with(LocalDensity.current) { (endInset.roundToPx() + padInset.roundToPx()).toDp() }
    BoxWithConstraints(Modifier.fillMaxSize().padding(end = endInset)) {
        val instrumentHeight = minOf(69.dp, maxHeight * .28f)
        val bottomBarGap = 1.dp
        val gap = 2.dp
        val tabWidth = minOf(44.dp, maxWidth * .085f)
        val buttonGap = 4.dp
        val tabEndPadding = padInset
        val stripWidth = minOf(78.dp, maxWidth * .1f)
        val centeredWidth = maxWidth - (toolbarWidth + gap) * 2
        val besideToolbar = centeredWidth >= 364.dp
        val padsWidth = if (besideToolbar) {
            maxOf(toolbarWidth, minOf(148.dp, maxWidth * .19f))
        } else {
            minOf(toolbarWidth, maxWidth * .22f)
        }
        val groupGap = 4.dp
        val panelStart = padsWidth - padInset + groupGap
        val panelTop = if (besideToolbar) 0.dp else toolbarHeight + gap
        val panelHeight = (maxHeight - panelTop - instrumentHeight - bottomBarGap).coerceAtLeast(0.dp)
        val rowHeight = panelHeight / sequencerChannelOrder.size
        val rowBudget = (maxWidth - panelStart - endInset).coerceAtLeast(0.dp)
        val nameStyle = LocalTextStyle.current.copy(fontFamily = sequencerFont, fontSize = channelNameFontSize)
        val textMeasurer = rememberTextMeasurer()
        val widestNamePx = remember(textMeasurer, nameStyle) {
            ChannelName.entries.maxOf { channel ->
                textMeasurer.measure(channel.name, style = nameStyle, maxLines = 1).size.width
            }
        }
        // At reference size the 20.2 dp faces have 8 dp between them. The full column accepts drags.
        val scale = minOf(1f, rowBudget / 622.dp)
        val knobWidth = minOf(28.2.dp * scale, rowHeight)
        val switchStyle = LocalTextStyle.current.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold)
        val density = LocalDensity.current

        // Reserve the armed label width so toggling a switch never shifts the steps.
        @Composable
        fun switchWidth(label: String): Dp {
            val pixels = remember(textMeasurer, switchStyle, label) {
                textMeasurer.measure(label, switchStyle, maxLines = 1).size.width
            }
            val width = with(density) { pixels.toDp() } + 6.dp
            return minOf(width, 35.dp * scale, rowHeight)
        }
        val recordWidth = switchWidth("REC")
        val ratchetWidth = switchWidth("RACH")
        val randomWidth = switchWidth("RND")
        val channelSelectionWidth = (with(LocalDensity.current) { widestNamePx.toDp() } + 14.dp)
            .coerceIn(51.dp * scale, 64.dp * scale)
        val stepEdgeGap = 2.dp
        val laneFace = Modifier.fillMaxHeight(.8f)
        // Round once so the vertical and horizontal gaps match even at odd pixel counts.
        val sequencerFace = with(density) {
            val gapPx = stepEdgeGap.roundToPx()
            val topPx = gapPx / 2
            Modifier.fillMaxHeight().padding(top = topPx.toDp(), bottom = (gapPx - topPx).toDp())
        }
        val railWidth = if (retracted) tabWidth else tabWidth * 2 + buttonGap
        val instrumentWidth = (maxWidth - stripWidth - gap - railWidth - tabEndPadding).coerceAtLeast(0.dp)
        val colors = MaterialTheme.colorScheme
        val meter = remember(state.presetKey) { LiveKnobMeterState() }
        val meterGap = panelStart - toolbarWidth
        if (besideToolbar && meterGap >= 8.dp) {
            val meterWidth = minOf(10.dp, meterGap - 4.dp)
            LiveKnobMeter(
                meter,
                Modifier.offset(x = toolbarWidth + (meterGap - meterWidth) / 2, y = padInset)
                    .size(meterWidth, toolbarHeight - padInset)
            )
        }
        val channelPanel = remember { LiveChannelPanel() }
        Column(
            Modifier.align(Alignment.TopStart).offset(x = panelStart, y = panelTop)
                .size(rowBudget, panelHeight).background(colors.surface)
                .onGloballyPositioned { channelPanel.layout = it }
                .liveChannelSelectionInput(channelPanel, state.presetKey, resumed)
        ) {
            for (voice in sequencerChannelOrder) {
                var feedbackStep by remember(state.presetKey) { mutableIntStateOf(-1) }
                var velocityLabel by remember(state.presetKey) { mutableStateOf<String?>(null) }
                val track = state.performance.tracks[voice]
                val rate = track.ratchetRate
                val ratchetArmed = track.ratchetArmed
                var ratchetLatched by ratchetLatches[voice]
                var ratchetHolds by remember { mutableIntStateOf(0) }
                val available = resumed && voice !in state.mutedChannels
                val performing = available && state.isPlaying
                val canRatchet = ratchetArmed && performing
                val gesture = gestures[voice]
                DisposableEffect(gesture, performing) {
                    onDispose { gesture.cancel() }
                }
                DisposableEffect(gesture, canRatchet) {
                    onDispose {
                        if (canRatchet) {
                            gesture.cancel()
                            dispatchRatchet(voice, RatchetCommand.CLEAR, rate)
                        }
                    }
                }
                if (ratchetArmed) {
                    DisposableEffect(gesture) {
                        onDispose { ratchetLatched = false }
                    }
                }
                val holdRatchet: (Boolean) -> Unit = { held ->
                    val wasHeld = ratchetHolds > 0
                    ratchetHolds += if (held) 1 else -1
                    if (wasHeld != (ratchetHolds > 0)) {
                        val command = if (held) RatchetCommand.STEP_HOLD else RatchetCommand.STEP_RELEASE
                        dispatchRatchet(voice, command, rate)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val selected = voice == channel
                    val bit = 1 shl voice
                    RecordButton(
                        voice,
                        armedMask and bit != 0,
                        overdubMask and bit != 0,
                        onTap = {
                            armedMask = armedMask xor bit
                            overdubMask = overdubMask and bit.inv()
                        },
                        onHold = if (voice >= 6) ({ overdubMask = overdubMask xor bit }) else null,
                        modifier = laneFace.width(recordWidth)
                    )
                    Spacer(Modifier.width(groupGap))
                    androidx.compose.runtime.key(state.lfoSource) {
                        LiveMixerControls(voice, state, onAction, knobWidth, meter)
                    }
                    Spacer(Modifier.width(2.dp * scale))
                    LiveVoicePlate(
                        channelPanel,
                        voice,
                        selected,
                        voicePadPresses[voice].value,
                        triggerPulses[voice].intValue,
                        voice in state.mutedChannels,
                        { if (!selected) onAction(SelectChannelAction(voice)) },
                        { onAction(ChannelTapAction(voice, SystemClock.uptimeMillis())) },
                        sequencerFace.width(channelSelectionWidth),
                        velocityLabel
                    )
                    Spacer(Modifier.width(stepEdgeGap))
                    LiveStepStrip(
                        channel = voice,
                        state = state,
                        playhead = playhead,
                        pageStart = pageStart,
                        ratchetEnabled = canRatchet,
                        onRatchetHoldChange = holdRatchet,
                        onVelocityFeedback = { step, label ->
                            if (label != null || step == feedbackStep) {
                                feedbackStep = step
                                velocityLabel = label
                            }
                        },
                        onAction = onAction,
                        modifier = sequencerFace.weight(1f)
                    )
                    Spacer(Modifier.width(stepEdgeGap))
                    val sends = state.voiceSends.getOrElse(voice) { VoiceSends() }
                    val sendSlot = Modifier.width(knobWidth).fillMaxHeight()
                    val group = Modifier.background(colors.surfaceContainer, MaterialTheme.shapes.small)
                    Row(group) {
                        liveSendEffects.forEach { (effect, label) ->
                            androidx.compose.runtime.key(state.lfoSource) {
                                LiveSendKnob(
                                    label = label,
                                    bypassed = state.bypassedEffects and effect.bypassBit != 0,
                                    voice = voice,
                                    presetKey = state.presetKey,
                                    value = sends[effect],
                                    meter = meter,
                                    onChange = { onAction(ChangeEffectsAction(effect, -1, it, voice)) },
                                    onOpen = { if (resumed) editingSend = voice to effect },
                                    modifier = sendSlot
                                )
                            }
                        }
                    }
                    androidx.compose.runtime.key(state.lfoSource) {
                        LiveDivisionKnob(
                            voice = voice,
                            rate = rate,
                            meter = meter,
                            presetKey = state.presetKey,
                            onRate = { channel, next ->
                                onRatchetCommand(channel, RatchetCommand.RATE, next)
                                onRatchetRate(channel, next)
                            },
                            modifier = sendSlot.then(group)
                        )
                    }
                    Spacer(Modifier.width(groupGap))
                    LiveRatchetControls(
                        voice = voice,
                        armed = ratchetArmed,
                        latched = ratchetArmed && ratchetLatched,
                        onLatch = {
                            if (!ratchetArmed) onAction(LiveArmAction(state.presetKey, voice, LiveArm.RATCHET, true))
                            ratchetLatched = true
                        },
                        randomArmed = track.randomArmed,
                        onRandomChange = { armed ->
                            onAction(LiveArmAction(state.presetKey, voice, LiveArm.RANDOM, armed))
                        },
                        randomHeld = randomTarget == voice,
                        playhead = playhead,
                        onArmedChange = {
                            onAction(LiveArmAction(state.presetKey, voice, LiveArm.RATCHET, it))
                            ratchetLatched = false
                        },
                        ratchetWidth = ratchetWidth,
                        randomWidth = randomWidth,
                        modifier = laneFace
                    )
                }
            }
        }
        var heldPadVoice by remember(state.presetKey) { mutableStateOf<Int?>(null) }
        val padVoice = heldPadVoice ?: channel
        LiveVoicePads(
            state,
            padVoice,
            onAction,
            Modifier.align(Alignment.TopStart).offset(y = toolbarHeight)
                .size(padsWidth, (maxHeight - toolbarHeight - instrumentHeight).coerceAtLeast(0.dp))
                .padding(start = padInset, top = padInset, end = padInset, bottom = bottomBarGap)
                .holdLiveTarget(state.presetKey, padVoice) { heldPadVoice = it }
        )
        var heldInstrument by remember(state.presetKey) { mutableStateOf<Pair<Int, Int>?>(null) }
        val target = heldInstrument ?: (channel to octaves[channel].intValue)
        val instrumentVoice = target.first
        val voicePerformanceButton: @Composable (Int, Modifier) -> Unit = { voice, buttonModifier ->
            val gesture = gestures[voice]
            LivePerformancePad(
                livePadNames[voice],
                if (voice == 7 || voice == 5) colors.surfaceContainerHigh else colors.surfaceVariant,
                state.presetKey,
                resumed,
                onDown = { elapsed ->
                    voicePadPresses[voice].value = true
                    triggerPulses[voice].intValue++
                    val performing = state.isPlaying && voice !in state.mutedChannels
                    val track = currentState.performance.tracks[voice]
                    val effectRelease = if (performing) {
                        gesture.press(
                            ratchet = track.ratchetArmed,
                            latched = track.ratchetArmed && ratchetLatches[voice].value,
                            random = track.randomArmed,
                            elapsedMillis = elapsed
                        )
                    } else {
                        null
                    }
                    val record = performing && armedMask and (1 shl voice) != 0
                    val pitch = livePitchOffset(voice, octaves[voice].intValue)
                    if (effectRelease == null) {
                        when {
                            voice >= 6 -> onAction(
                                LiveNotesAction(
                                    voice,
                                    listOf(pitch),
                                    record,
                                    overdubMask and (1 shl voice) != 0,
                                    true,
                                    soundingNotes = noteContacts[voice - 6].padChanged(pitch)
                                )
                            )
                            record -> onAction(DrumHitAction(voice, state.presetKey, DrumHitGesture.TAP, pitch))
                            else -> onAction(LiveDrumAction(voice, pitch))
                        }
                    }
                    val release: () -> Unit = {
                        voicePadPresses[voice].value = false
                        when {
                            effectRelease != null -> effectRelease()
                            voice >= 6 -> onAction(
                                LiveNotesAction(
                                    voice,
                                    emptyList(),
                                    soundingNotes = noteContacts[voice - 6].padChanged(null)
                                )
                            )
                            else -> Unit // A side-pad tap never owns the mini-key fill.
                        }
                    }
                    release
                },
                modifier = buttonModifier,
                selected = voice == channel,
                onCancel = gesture::cancel
            ) {
                LiveLaneLamp(
                    voice,
                    playhead,
                    auditions[voice].intValue,
                    triggerPulses[voice].intValue,
                    voice == channel,
                    Modifier.size(15.dp)
                )
            }
        }
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(instrumentHeight)
                .then(
                    if (retracted) {
                        Modifier.background(colors.surfaceContainer, MaterialTheme.shapes.small)
                            .padding(horizontal = padInset)
                    } else {
                        Modifier
                    }
                )
                .padding(vertical = 2.dp)
                .holdLiveTarget(state.presetKey, target) { heldInstrument = it }
        ) {
            Row(
                Modifier.align(Alignment.CenterEnd).padding(end = if (retracted) 0.dp else tabEndPadding)
                    .width(railWidth).fillMaxHeight(),
                horizontalArrangement = Arrangement.spacedBy(buttonGap)
            ) {
                if (!retracted) {
                    var octave by octaves[instrumentVoice]
                    Column(
                        Modifier.weight(1f).fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(buttonGap)
                    ) {
                        for (shift in listOf(1, -1)) {
                            val enabled = canShiftLiveOctave(instrumentVoice, octave, shift)
                            val description = stringResource(
                                if (shift > 0) R.string.live_octave_up else R.string.live_octave_down
                            )
                            Box(
                                Modifier.weight(1f).fillMaxWidth().clip(MaterialTheme.shapes.small)
                                    .background(colors.surfaceContainerHigh)
                                    .clickable(enabled = enabled, role = Role.Button) { octave += shift }
                                    .semantics { contentDescription = description },
                                contentAlignment = Alignment.Center
                            ) {
                                BasicText(
                                    if (shift > 0) "Oct +" else "Oct −",
                                    style = LocalTextStyle.current.copy(
                                        color = colors.onSurface.copy(alpha = if (enabled) 1f else .38f)
                                    ),
                                    autoSize = TextAutoSize.StepBased(7.sp, 12.sp, .5.sp),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(buttonGap)) {
                    LiveRecordingButton(recorder, Modifier.weight(1f).fillMaxWidth())
                    IconButton(
                        icon = AppIcons.keyboard,
                        description = if (retracted) R.string.live_restore else R.string.live_retract,
                        selected = !retracted,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        iconPadding = 4.dp,
                        onClick = onToggle
                    )
                }
            }
            if (retracted) {
                val switches = remember(state.presetKey) { LiveSwitchPair() }
                val switchGap = 4.dp
                val holdWidth = minOf(48.dp, (padsWidth - padInset * 2 - switchGap).coerceAtLeast(0.dp) / 2)
                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                Row(
                    Modifier.fillMaxSize().padding(end = railWidth + 4.dp)
                        .liveSwitchInput(switches, rollExtension, switchGap, rtl),
                    horizontalArrangement = Arrangement.spacedBy(switchGap)
                ) {
                    for (random in listOf(false, true)) {
                        val heldTarget = if (random) randomTarget else rollTarget
                        val targetVoice = heldTarget ?: channel
                        val enabled = resumed && state.isPlaying && targetVoice !in state.mutedChannels
                        LivePerformancePad(
                            livePadNames[targetVoice],
                            colors.surfaceContainerHigh,
                            state.presetKey,
                            enabled,
                            onDown = {
                                val voice = channel
                                if (random) randomTarget = voice else rollTarget = voice
                                dispatchRatchet(
                                    voice,
                                    if (random) RatchetCommand.DIRECT_RANDOM_HOLD else RatchetCommand.DIRECT_HOLD,
                                    currentState.performance.tracks[voice].ratchetRate
                                )
                                val release: () -> Unit = {
                                    val command = if (random) {
                                        RatchetCommand.DIRECT_RANDOM_RELEASE
                                    } else {
                                        RatchetCommand.DIRECT_RELEASE
                                    }
                                    dispatchRatchet(
                                        voice,
                                        command,
                                        currentState.performance.tracks[voice].ratchetRate
                                    )
                                    if (random) randomTarget = null else rollTarget = null
                                }
                                release
                            },
                            modifier = Modifier.width(holdWidth),
                            switch = if (random) switches.random else switches.roll
                        ) {
                            Text(
                                if (random) "RND" else "ROLL",
                                fontSize = 10.sp,
                                color = if (heldTarget == null) colors.onSurface else colors.secondary
                            )
                        }
                    }
                    Row(
                        Modifier.weight(1f).padding(start = 2.dp, end = 1.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        for (voice in sequencerChannelOrder) {
                            voicePerformanceButton(voice, Modifier.weight(1f))
                        }
                    }
                }
            } else {
                val stripPadding = 2.dp
                val stripGap = 2.dp
                val halfStripWidth = (stripWidth - stripPadding * 2 - stripGap).coerceAtLeast(0.dp) / 2
                val pitchExtraWidth = minOf(6.dp, halfStripWidth / 2)
                Row(
                    Modifier.align(Alignment.CenterStart).width(stripWidth).fillMaxHeight()
                        .padding(horizontal = stripPadding),
                    horizontalArrangement = Arrangement.spacedBy(stripGap)
                ) {
                    androidx.compose.runtime.key(instrumentVoice) {
                        var bend by remember(instrumentVoice) { mutableFloatStateOf(.5f) }
                        LiveTouchStrip("Pitch", bend, true, instrumentVoice, { value ->
                            bend = value
                            NativeSequencer.liveBend(instrumentVoice, (2f * value - 1f) * PITCH_BEND_RANGE_CENTS)
                        }, Modifier.width(halfStripWidth + pitchExtraWidth), {
                            bend = .5f
                            NativeSequencer.liveBend(instrumentVoice, 0f)
                        })
                    }
                    val volume = state.performance.tracks[instrumentVoice].volume
                    androidx.compose.runtime.key(state.lfoSource) {
                        LiveTouchStrip(
                            "Vol",
                            (volume * 2f).coerceIn(0f, 1f),
                            false,
                            instrumentVoice,
                            { value -> onAction(TrackVolumeAction(instrumentVoice, value * .5f)) },
                            Modifier.width(halfStripWidth - pitchExtraWidth),
                            doubleTapToMaximum = true
                        )
                    }
                }
                androidx.compose.runtime.key(state.lfoSource) {
                    LiveInstrument(
                        instrumentVoice,
                        noteContacts.getOrNull(instrumentVoice - 6),
                        target.second,
                        resumed,
                        armedMask and (1 shl instrumentVoice) != 0 && instrumentVoice !in state.mutedChannels,
                        overdubMask and (1 shl instrumentVoice) != 0,
                        state.isPlaying,
                        state.presetKey,
                        onAction,
                        { auditions[instrumentVoice].intValue++ },
                        instrumentWidth,
                        Modifier.align(Alignment.CenterStart)
                            .offset(x = stripWidth)
                            .width(instrumentWidth).fillMaxHeight()
                    )
                }
            }
        }
        editingSend?.let { (voice, effect) ->
            Dialog(
                onDismissRequest = { editingSend = null },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Column(
                    Modifier.width(minOf(640.dp, maxWidth * .8f))
                        .height((maxHeight - 32.dp).coerceAtLeast(0.dp))
                        .menuFrame(LocalSequencerPalette.current)
                        .padding(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    MenuHeading("${ChannelName.entries[voice]} · ${effect.panel}") { editingSend = null }
                    androidx.compose.runtime.key(state.lfoSource) {
                        EffectsPanel(effect, voice, state, onAction, Modifier.weight(1f))
                    }
                    MenuAction("Done", { editingSend = null }, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

private fun Modifier.liveBackground(shape: Shape, color: () -> Color) = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    onDrawBehind { drawOutline(outline, color()) }
}

private fun Modifier.livePadFace(
    palette: SequencerPalette,
    face: Color,
    pressed: Boolean,
    selected: Boolean = false,
    illumination: () -> Float
) = drawWithCache {
    val depth = minOf(2.dp.toPx(), size.height * .08f)
    val radius = CornerRadius(minOf(5.dp.toPx(), size.minDimension * .14f))
    val outline = Stroke(1.dp.toPx())
    val origin = Offset(depth * .5f, if (pressed) depth else 0f)
    val bounds = Size((size.width - depth).coerceAtLeast(0f), size.height - depth)
    val bevel = Brush.linearGradient(
        listOf(lerp(face, palette.voiceLabel, .16f), face, lerp(face, palette.body, .28f)),
        start = Offset(size.width, 0f),
        end = Offset(0f, size.height)
    )
    onDrawWithContent {
        val light = illumination()
        drawRoundRect(palette.unlit, cornerRadius = radius)
        drawRoundRect(bevel, origin, bounds, radius)
        if (light > 0f) drawRoundRect(palette.selection, origin, bounds, radius, alpha = light * .18f)
        val edge = if (selected) palette.selection else lerp(palette.edge, palette.selection, light)
        drawRoundRect(edge, origin, bounds, radius, style = outline)
        translate(top = origin.y - depth / 2f) { this@onDrawWithContent.drawContent() }
    }
}

// Expand only the input layer into the start margin. The visible row keeps its original bounds.
private fun Modifier.liveSwitchInput(pair: LiveSwitchPair, inset: Dp, gap: Dp, rtl: Boolean) =
    layout { measurable, constraints ->
        val extra = inset.roundToPx()
        val row = measurable.measure(constraints.offset(horizontal = extra))
        layout(row.width - extra, row.height) { row.placeRelative(-extra, 0) }
    }.pointerInput(pair, inset, gap, rtl) {
        val margin = inset.roundToPx()
        val spacing = gap.roundToPx()
        val slop = viewConfiguration.touchSlop
        try {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    for (touch in event.changes) {
                        val x = if (rtl) size.width - touch.position.x else touch.position.x
                        val handled = pair.contact(
                            touch.id.value,
                            touch.previousPressed,
                            touch.pressed,
                            touch.isConsumed,
                            x,
                            touch.position.y,
                            size.height,
                            margin,
                            spacing,
                            slop
                        )
                        if (handled) touch.consume()
                    }
                }
            }
        } finally {
            pair.cancel()
        }
    }.padding(start = inset)

@Composable
private fun LivePerformancePad(
    label: String,
    face: Color,
    presetKey: PresetKey,
    enabled: Boolean,
    onDown: (() -> Long) -> (() -> Unit),
    modifier: Modifier = Modifier,
    onCancel: () -> Unit = {},
    selected: Boolean = false,
    switch: LiveSwitchHold? = null,
    light: @Composable () -> Unit
) {
    val press by rememberUpdatedState(onDown)
    val toggleHold = switch != null
    val cancel by rememberUpdatedState(onCancel)
    val fade = remember(presetKey) { Animatable(0f) }
    var held by remember(presetKey) { mutableStateOf(false) }
    var accessibleRelease by remember(presetKey, enabled) { mutableStateOf<(() -> Unit)?>(null) }
    DisposableEffect(presetKey, enabled) {
        onDispose {
            accessibleRelease?.invoke()
            accessibleRelease = null
        }
    }
    var presses by remember(presetKey) { mutableIntStateOf(0) }
    LaunchedEffect(held, presses) {
        if (!toggleHold && presses > 0) {
            fade.snapTo(1f)
            if (!held) fade.animateTo(0f, tween(500, easing = LinearEasing))
        }
    }
    fun flash() = when {
        held || accessibleRelease != null -> 1f
        !toggleHold -> fade.value
        else -> 0f
    }
    val palette = LocalSequencerPalette.current
    val input = if (switch != null) {
        DisposableEffect(switch, enabled) {
            if (enabled) {
                switch.start = {
                    accessibleRelease?.invoke()
                    accessibleRelease = null
                    val stop = press { 0L }
                    held = true
                    val release: () -> Unit = {
                        held = false
                        stop()
                    }
                    release
                }
            }
            onDispose {
                switch.start = null
                switch.cancel()
            }
        }
        Modifier.onSizeChanged { switch.width = it.width }
    } else {
        Modifier.pointerInput(presetKey, enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                accessibleRelease?.invoke()
                accessibleRelease = null
                presses++
                held = true
                val cancelPress = cancel
                var upTime: Long? = null
                val release = press { (upTime ?: SystemClock.uptimeMillis()) - down.uptimeMillis }
                try {
                    val up = waitForUpOrCancellation()
                    upTime = up?.uptimeMillis
                    up?.consume()
                } finally {
                    held = false
                    if (upTime == null) cancelPress()
                    release()
                }
            }
        }
    }
    Column(
        modifier.fillMaxHeight().alpha(if (enabled) 1f else .45f).semantics(mergeDescendants = true) {
            role = if (toggleHold) Role.Switch else Role.Button
            if (toggleHold) toggleableState = ToggleableState(held || accessibleRelease != null)
            onClick {
                if (!enabled || held) return@onClick false
                val stop = accessibleRelease
                if (stop != null) {
                    accessibleRelease = null
                    stop()
                } else {
                    presses++
                    val release = press { 0L }
                    if (toggleHold) accessibleRelease = release else release()
                }
                true
            }
        }.then(input).livePadFace(palette, face, held || accessibleRelease != null, selected, ::flash),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
    ) {
        light()
        BasicText(
            text = label,
            modifier = Modifier.padding(horizontal = 2.dp),
            color = { lerp(palette.label, palette.selection, flash()) },
            style = LocalTextStyle.current.copy(fontWeight = FontWeight.SemiBold),
            autoSize = TextAutoSize.StepBased(7.sp, 11.sp, .5.sp),
            softWrap = false,
            maxLines = 1
        )
    }
}

// Keep the target that received the first down until all contacts on this surface lift.
@Composable
private fun <T : Any> Modifier.holdLiveTarget(preset: PresetKey, target: T, onHold: (T?) -> Unit): Modifier {
    val currentTarget by rememberUpdatedState(target)
    val hold by rememberUpdatedState(onHold)
    return pointerInput(preset) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            hold(currentTarget)
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                } while (event.changes.any { it.pressed })
            } finally {
                hold(null)
            }
        }
    }
}

@Composable
private fun LiveTouchStrip(
    label: String,
    value: Float,
    centered: Boolean,
    channel: Int,
    onValue: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onRelease: () -> Unit = {},
    doubleTapToMaximum: Boolean = false
) {
    val update by rememberUpdatedState(onValue)
    val release by rememberUpdatedState(onRelease)
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    Box(
        modifier.fillMaxHeight().background(colors.surfaceContainerHigh, shape)
            .border(1.dp, colors.outline, shape)
            .semantics {
                contentDescription = label
                if (!centered) {
                    progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f)
                    setProgress { requested ->
                        val next = requested.coerceIn(0f, 1f)
                        if (!next.isFinite() || next == value) return@setProgress false
                        update(next)
                        true
                    }
                }
            }
            .pointerInput(channel, doubleTapToMaximum) {
                var previousTapUp: Long? = null
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val secondTap = previousTapUp?.let { up ->
                        down.uptimeMillis - up in
                            viewConfiguration.doubleTapMinTimeMillis..viewConfiguration.doubleTapTimeoutMillis
                    } == true
                    previousTapUp = null
                    var tap = doubleTapToMaximum
                    down.consume()
                    try {
                        var lastValue = (1f - down.position.y / size.height).coerceIn(0f, 1f)
                        update(lastValue)
                        do {
                            val event = awaitPointerEvent()
                            val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (finger.isConsumed || !finger.position.y.isFinite()) break
                            tap = tap &&
                                event.changes.size == 1 &&
                                (finger.position - down.position).getDistance() <= viewConfiguration.touchSlop &&
                                finger.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis
                            if (!finger.pressed && tap) {
                                if (!secondTap) {
                                    previousTapUp = finger.uptimeMillis
                                } else if (lastValue != 1f) {
                                    update(1f)
                                }
                            } else if ((finger.pressed || !centered) &&
                                finger.position.y != finger.previousPosition.y
                            ) {
                                val next = (1f - finger.position.y / size.height).coerceIn(0f, 1f)
                                if (centered || next != lastValue) {
                                    lastValue = next
                                    update(next)
                                }
                            }
                            finger.consume()
                        } while (finger.pressed)
                    } finally {
                        release()
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize().clip(shape).padding(1.dp)) {
            val y = size.height * (1f - value)
            val fillOrigin = if (centered) center.y else size.height
            val fillTop = minOf(y, fillOrigin)
            val fillBottom = maxOf(y, fillOrigin)
            drawRect(colors.primary, Offset(0f, fillTop), Size(size.width, fillBottom - fillTop))
            if (centered) drawLine(colors.outline, Offset(0f, center.y), Offset(size.width, center.y), 1.dp.toPx())
            val stripe = 1.dp.toPx().coerceAtMost(size.height / 3f)
            val handleTop = (y - stripe * 1.5f).coerceIn(0f, (size.height - stripe * 3f).coerceAtLeast(0f))
            drawRect(colors.secondary, Offset(0f, handleTop), Size(size.width, stripe * 3f))
            drawRect(colors.onSecondary, Offset(0f, handleTop + stripe), Size(size.width, stripe))
        }
        Text(
            text = label,
            modifier = if (centered) Modifier.align(Alignment.TopCenter).padding(top = 2.dp) else Modifier,
            color = if (!centered && value >= .5f) colors.onPrimary else colors.onSurface,
            fontSize = 9.sp,
            lineHeight = 9.sp,
            maxLines = 1
        )
    }
}

private class LiveChannelButton(
    val select: () -> Unit,
    val tap: () -> Unit
) {
    var layout: LayoutCoordinates? = null
}

private class LiveChannelPanel {
    var layout: LayoutCoordinates? = null
    val keys = mutableMapOf<Int, LiveChannelButton>()

    fun bounds(key: LiveChannelButton): Rect? {
        val parent = layout ?: return null
        val child = key.layout ?: return null
        return if (parent.isAttached && child.isAttached) parent.localBoundingBoxOf(child) else null
    }

    fun hit(position: Offset): LiveChannelButton? = keys.values.firstOrNull { bounds(it)?.contains(position) == true }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private fun Modifier.liveChannelSelectionInput(panel: LiveChannelPanel, preset: PresetKey, resumed: Boolean) =
    pointerInput(panel, preset, resumed) {
        if (!resumed) return@pointerInput
        // A null owner keeps a rolling finger tracked in the gap between buttons.
        val owners = mutableMapOf<PointerId, LiveChannelButton?>()
        val tapOrigins = mutableMapOf<PointerId, Pair<Offset, Long>>()
        val cuts = mutableListOf<Float>()
        fun enter(id: PointerId, next: LiveChannelButton?) {
            if (owners.put(id, next) !== next) {
                tapOrigins.remove(id)
                next?.select()
            }
        }

        fun roll(id: PointerId, start: Offset, end: Offset) {
            if (start == end) return
            val current = owners[id]
            if (current != null && panel.bounds(current)?.contains(end) == true) return
            val delta = end - start
            cuts.clear()
            fun cut(t: Float) {
                if (t > 0f && t < 1f) cuts.add(t)
            }
            // Sample each region crossed even when Android batches several rows into one move.
            for (key in panel.keys.values) {
                val rect = panel.bounds(key) ?: continue
                if (delta.y != 0f) {
                    cut((rect.top - start.y) / delta.y)
                    cut((rect.bottom - start.y) / delta.y)
                }
                if (delta.x != 0f) {
                    cut((rect.left - start.x) / delta.x)
                    cut((rect.right - start.x) / delta.x)
                }
            }
            cuts.sort()
            cuts.add(1f)
            var previous = 0f
            for (next in cuts) {
                if (next > previous) {
                    val middle = start + delta * ((previous + next) / 2f)
                    enter(id, panel.hit(middle))
                }
                previous = next
            }
            enter(id, panel.hit(end))
        }

        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                for (touch in event.changes) {
                    if (!touch.previousPressed && touch.pressed && !touch.isConsumed) {
                        val key = panel.hit(touch.position) ?: continue
                        enter(touch.id, key)
                        tapOrigins[touch.id] = touch.position to touch.uptimeMillis
                    } else if (touch.id in owners) {
                        if (!touch.isConsumed) {
                            var point = touch.previousPosition
                            for (sample in touch.historical) {
                                roll(touch.id, point, sample.position)
                                point = sample.position
                            }
                            roll(touch.id, point, touch.position)
                            tapOrigins[touch.id]?.let { (origin, started) ->
                                if ((touch.position - origin).getDistance() > viewConfiguration.touchSlop ||
                                    touch.historical.any {
                                        (it.position - origin).getDistance() > viewConfiguration.touchSlop
                                    } ||
                                    touch.uptimeMillis - started >= 500L
                                ) {
                                    tapOrigins.remove(touch.id)
                                } else if (!touch.pressed) {
                                    owners[touch.id]?.tap()
                                }
                            }
                        }
                        if (!touch.pressed || touch.isConsumed) {
                            tapOrigins.remove(touch.id)
                            owners.remove(touch.id)
                        }
                    } else {
                        continue
                    }
                    touch.consume()
                }
            }
        }
    }

@Composable
private fun LiveVoicePlate(
    panel: LiveChannelPanel,
    voice: Int,
    selected: Boolean,
    pressed: Boolean,
    pressCount: Int,
    muted: Boolean,
    onSelect: () -> Unit,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    velocityLabel: String? = null
) {
    val select by rememberUpdatedState(onSelect)
    val tap by rememberUpdatedState(onTap)
    val mutedDescription = stringResource(R.string.channel_muted)
    val button = remember(voice) { LiveChannelButton({ select() }, { tap() }) }
    DisposableEffect(panel, voice, button) {
        panel.keys[voice] = button
        onDispose { panel.keys.remove(voice) }
    }
    val palette = LocalSequencerPalette.current
    val releaseFlash = remember(voice) { Animatable(0f) }
    LaunchedEffect(pressed, pressCount) {
        if (!pressed && pressCount > 0) {
            releaseFlash.snapTo(1f)
            releaseFlash.animateTo(0f, tween(500, easing = LinearEasing))
        }
    }
    val hintPulse = remember { Animatable(1f) }
    LaunchedEffect(velocityLabel) {
        hintPulse.snapTo(1f)
        if (velocityLabel == LIVE_VELOCITY_HINT) {
            while (true) {
                hintPulse.animateTo(.55f, tween(350))
                hintPulse.animateTo(1f, tween(350))
            }
        }
    }
    val releaseInk by remember(releaseFlash, selected, palette) {
        derivedStateOf(structuralEqualityPolicy()) {
            when {
                releaseFlash.value >= .5f -> palette.body
                selected -> palette.selection
                else -> palette.voiceLabel
            }
        }
    }
    val face = palette.voiceButtonFill(selected, muted)
    Box(
        modifier.voiceButtonFrame(palette)
            .liveBackground(voiceButtonShape) {
                if (velocityLabel != null) {
                    val pulse = if (velocityLabel == LIVE_VELOCITY_HINT) hintPulse.value else 1f
                    lerp(palette.voice, palette.selection, pulse)
                } else {
                    lerp(face, palette.accent, if (pressed) 1f else releaseFlash.value)
                }
            }
            .semantics {
                role = Role.Button
                this.selected = selected
                if (muted) stateDescription = mutedDescription
                onClick {
                    tap()
                    true
                }
            }
            .onGloballyPositioned { button.layout = it },
        contentAlignment = Alignment.Center
    ) {
        if (velocityLabel != null) {
            BasicText(
                velocityLabel,
                modifier = Modifier.padding(horizontal = 1.dp),
                style = LocalTextStyle.current.copy(color = palette.body),
                autoSize = TextAutoSize.StepBased(5.sp, 16.sp, .25.sp),
                softWrap = false,
                maxLines = 1
            )
            return@Box
        }
        if (selected) {
            Spacer(Modifier.align(Alignment.CenterStart).fillMaxHeight().width(3.dp).background(palette.selection))
        }
        BasicText(
            ChannelName.entries[voice].name,
            modifier = Modifier.padding(start = 8.dp, end = 6.dp),
            style = LocalTextStyle.current.copy(
                color = if (pressed) palette.body else releaseInk,
                fontFamily = sequencerFont
            ),
            autoSize = TextAutoSize.StepBased(5.sp, channelNameFontSize, .25.sp),
            softWrap = false,
            maxLines = 1
        )
    }
}

private val whiteNotes = intArrayOf(0, 2, 4, 5, 7, 9, 11)
private val drumPadRows = listOf(-12..-5, -4..3)
private val liveDrumPitchRange = -12..12
private const val DRUM_PAD_COLUMNS = 8
private const val DEFAULT_LIVE_WHITE_KEYS = 14
private val liveWhiteKeyWidth = 42.dp
internal fun whiteNote(key: Int) = key / 7 * 12 + whiteNotes[key % 7]
internal fun hasBlackKey(boundary: Int, columns: Int) =
    boundary > 0 && boundary < columns && boundary % 7 != 3 && boundary % 7 != 0

private fun livePitchRange(channel: Int): IntRange = when (channel) {
    6 -> BassPitch.LOWEST_MIDI_NOTE..(BassPitch.LOWEST_MIDI_NOTE + BassPitch.SEMITONES)
    7 -> Synth.LOWEST_MIDI_NOTE..Synth.HIGHEST_MIDI_NOTE
    else -> liveDrumPitchRange
}

private fun livePitchOffset(channel: Int, octave: Int): Int {
    if (channel < 6) {
        val lowestOffset = liveDrumPitchRange.first - drumPadRows.first().first
        val highestOffset = liveDrumPitchRange.last - drumPadRows.last().last
        return (12 * octave).coerceIn(lowestOffset, highestOffset)
    }
    val root = when (channel) {
        6 -> 36 // C2
        7 -> 60 // C4
        else -> 0
    }
    return root + 12 * octave
}

private fun canShiftLiveOctave(channel: Int, octave: Int, shift: Int): Boolean {
    val offset = livePitchOffset(channel, octave + shift)
    if (channel < 6) return offset != livePitchOffset(channel, octave)
    val range = livePitchRange(channel)
    return offset in range && offset + 12 in range
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun LiveInstrument(
    channel: Int,
    contacts: LiveNoteContacts?,
    octave: Int,
    resumed: Boolean,
    recording: Boolean,
    overdub: Boolean,
    playing: Boolean,
    presetKey: PresetKey,
    onAction: (Action) -> Unit,
    onAttack: () -> Unit,
    instrumentWidth: Dp,
    modifier: Modifier = Modifier
) {
    val drums = channel < 6
    val pitchOffset = livePitchOffset(channel, octave)
    val pitchRange = livePitchRange(channel)
    val columns = if (drums) {
        DRUM_PAD_COLUMNS
    } else {
        // The keyboard starts on C and both synth pitch ranges end on C.
        val playableWhiteKeys = (pitchRange.last - pitchOffset) / 12 * whiteNotes.size + 1
        (instrumentWidth / liveWhiteKeyWidth).toInt()
            .coerceIn(DEFAULT_LIVE_WHITE_KEYS, maxOf(DEFAULT_LIVE_WHITE_KEYS, playableWhiteKeys))
    }
    val description = stringResource(if (drums) R.string.live_drum_pads else R.string.live_keyboard)
    val dispatch by rememberUpdatedState(onAction)
    val attack by rememberUpdatedState(onAttack)
    val recordKeys by rememberUpdatedState(recording && playing)
    val layerKeys by rememberUpdatedState(overdub)
    val recordDrums = drums && recording && playing
    var pressed by remember(channel) { mutableStateOf(emptyList<Int>()) }
    val playingSurface = modifier.semantics { contentDescription = description }
    val instrument = playingSurface.pointerInput(channel, resumed, octave, presetKey, recordDrums, columns) {
        if (!resumed) return@pointerInput
        val fingers = linkedMapOf<PointerId, Int>()
        val rowSplit = if (drums) .5f else .62f
        val xEdges = buildList {
            for (i in 0..columns) {
                add(i.toFloat())
                if (!drums && hasBlackKey(i, columns)) {
                    add(i - .3f)
                    add(i + .3f)
                }
            }
        }
        val cuts = mutableListOf<Float>()
        // Insertion order gives the most recently pressed or entered pad priority.
        val fillReadyAt = linkedMapOf<PointerId, Long>()
        var fillStarted = false
        var fillDeadline = 0L
        fun drumGesture(gesture: DrumHitGesture, pitch: Int) {
            dispatch(DrumHitAction(channel, presetKey, gesture, pitch))
        }
        fun changePad(id: PointerId, note: Int?) {
            val previous = fillReadyAt.keys.lastOrNull()
            val oldPitch = fingers[previous]
            fillReadyAt.remove(id)
            if (note != null) fillReadyAt[id] = SystemClock.uptimeMillis() + 250L
            val next = fillReadyAt.keys.lastOrNull()
            if (previous != next || id == previous) {
                if (oldPitch != null && (fillStarted || next == null)) {
                    val stop = if (next == null) DrumHitGesture.RELEASE else DrumHitGesture.PAUSE_FILL
                    drumGesture(stop, oldPitch + pitchOffset)
                }
                fillStarted = false
                fillDeadline = fillReadyAt[next] ?: 0L
            }
            if (note != null) drumGesture(DrumHitGesture.PRESS, note + pitchOffset)
        }
        fun syncNotes() {
            val notes = fingers.values.distinct()
            if (pressed == notes) return
            val newNote = contacts != null && notes.any { it !in pressed }
            pressed = notes
            if (contacts != null) {
                val pitches = notes.map { it + pitchOffset }
                val sounding = contacts.keysChanged(pitches)
                dispatch(LiveNotesAction(channel, pitches, recordKeys, layerKeys, newNote, sounding))
            }
        }
        fun visit(id: PointerId, point: Offset) {
            val x = point.x * columns / size.width
            val y = point.y / size.height
            val note = when {
                x < 0f || x >= columns || y < 0f || y >= 1f -> null
                drums -> drumPadRows[if (y < rowSplit) 0 else 1].first + x.toInt()
                else -> {
                    val boundary = x.roundToInt()
                    if (y < rowSplit && hasBlackKey(boundary, columns) && kotlin.math.abs(x - boundary) <= .3f) {
                        whiteNote(boundary) - 1
                    } else {
                        whiteNote(x.toInt())
                    }
                }
            }?.takeIf { it + pitchOffset in pitchRange }
            if (fingers[id] == note) return
            if (recordDrums) changePad(id, note)
            if (note == null) {
                fingers.remove(id)
            } else {
                fingers[id] = note
                attack()
                if (drums && !recordDrums) {
                    dispatch(LiveDrumAction(channel, note + pitchOffset))
                }
            }
            syncNotes()
        }
        fun roll(id: PointerId, start: Offset, end: Offset) {
            if (start == end) return
            val delta = end - start
            cuts.clear()
            fun cut(t: Float) {
                if (t > 0f && t < 1f) cuts.add(t)
            }
            if (delta.x != 0f) {
                for (edge in xEdges) cut((edge * size.width / columns - start.x) / delta.x)
            }
            if (delta.y != 0f) {
                cut(-start.y / delta.y)
                cut((size.height * rowSplit - start.y) / delta.y)
                cut((size.height - start.y) / delta.y)
            }
            // Sample inside each crossed region, including keys between motion events.
            cuts.sort()
            cuts.add(1f)
            var previous = 0f
            for (next in cuts) {
                if (next > previous) visit(id, start + delta * ((previous + next) / 2f))
                previous = next
            }
            visit(id, end)
        }
        try {
            awaitPointerEventScope {
                while (true) {
                    val event = if (fillReadyAt.isEmpty()) {
                        awaitPointerEvent()
                    } else {
                        val remaining = fillDeadline - SystemClock.uptimeMillis()
                        if (remaining > 0) withTimeoutOrNull(remaining) { awaitPointerEvent() } else null
                    }
                    if (event == null) {
                        val pitch = fingers.getValue(fillReadyAt.keys.last()) + pitchOffset
                        drumGesture(if (fillStarted) DrumHitGesture.COLLECT else DrumHitGesture.HOLD, pitch)
                        fillStarted = true
                        fillDeadline = SystemClock.uptimeMillis() + 60L
                        continue
                    }
                    for (touch in event.changes) {
                        if (!touch.previousPressed && touch.pressed) {
                            visit(touch.id, touch.position)
                        } else if (touch.previousPressed) {
                            var previous = touch.previousPosition
                            for (sample in touch.historical) {
                                roll(touch.id, previous, sample.position)
                                previous = sample.position
                            }
                            roll(touch.id, previous, touch.position)
                            if (!touch.pressed) {
                                if (recordDrums && touch.id in fingers) changePad(touch.id, null)
                                if (fingers.remove(touch.id) != null) syncNotes()
                            }
                        }
                        touch.consume()
                    }
                }
            }
        } finally {
            fillReadyAt.keys.lastOrNull()?.let {
                drumGesture(DrumHitGesture.RELEASE, fingers.getValue(it) + pitchOffset)
            }
            if (contacts != null && pressed.isNotEmpty()) {
                dispatch(LiveNotesAction(channel, emptyList(), soundingNotes = contacts.keysChanged(emptyList())))
            }
            pressed = emptyList()
        }
    }
    val palette = LocalSequencerPalette.current
    if (drums) {
        Column(instrument) {
            for ((index, row) in drumPadRows.withIndex()) {
                val faceInset = if (index == 0) Modifier.padding(bottom = 1.dp) else Modifier.padding(top = 1.dp)
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    for (note in row) {
                        val semitone = note + pitchOffset
                        val enabled = semitone in pitchRange
                        val active = enabled && note in pressed
                        val face = if (enabled) palette.face else palette.panel
                        Box(
                            Modifier.weight(1f).fillMaxHeight()
                                .padding(horizontal = 1.dp).then(faceInset)
                                .livePadFace(palette, face, active) { if (active) 1f else 0f },
                            contentAlignment = Alignment.Center
                        ) {
                            val label = remember(semitone, enabled) {
                                // The unshifted first pad is C1. Drum tuning is relative to the voice.
                                if (enabled) {
                                    val pitch = 24 + semitone
                                    val name = noteNames[pitch % 12]
                                    val sharp = if (name.endsWith('#')) "\u2009#" else ""
                                    "${name.first()}${pitch / 12}$sharp"
                                } else {
                                    ""
                                }
                            }
                            Text(
                                label,
                                color = if (active) palette.selection else palette.label,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    } else {
        Canvas(instrument.background(palette.body)) {
            val width = size.width / columns
            for (key in 0 until columns) {
                val x = width * key
                val note = whiteNote(key)
                val color = when {
                    note + pitchOffset !in pitchRange -> palette.edge
                    note in pressed -> palette.selection
                    else -> palette.pianoKey
                }
                drawRect(color, Offset(x, 0f), Size(width, size.height))
                drawLine(palette.body, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
            }
            for (key in 1 until columns) {
                if (hasBlackKey(key, columns)) {
                    val note = whiteNote(key) - 1
                    val color = when {
                        note + pitchOffset !in pitchRange -> palette.voice
                        note in pressed -> palette.selection
                        else -> palette.blackKey
                    }
                    drawRect(color, Offset((key - .3f) * width, 0f), Size(width * .6f, size.height * .62f))
                }
            }
        }
    }
}
