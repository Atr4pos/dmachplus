package atrapos.dmach.machine.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import atrapos.dmach.R
import atrapos.dmach.core.AppIcons
import atrapos.dmach.data.Patch
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.ArmedStep
import atrapos.dmach.machine.state.DisarmStepAction
import atrapos.dmach.machine.state.DrumHitAction
import atrapos.dmach.machine.state.DrumHitGesture
import atrapos.dmach.machine.state.KeyboardStepAction
import atrapos.dmach.machine.state.LiveDrumAction
import atrapos.dmach.machine.state.LiveNotesAction
import atrapos.dmach.machine.state.ViewState
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class RecordMode { OFF, RECORD, OVERDUB }

internal val keyboardTabHeight = 24.dp * 1.25f
private val octaveWidth = 58.dp
private val chordWidth = 50.dp
internal val minimumKeyboardWidth = 128.dp + octaveWidth + chordWidth

@Stable
internal class SequencerKeys {
    var height by mutableFloatStateOf(0f)
    val open by derivedStateOf { height > 0f }
    var columns by mutableFloatStateOf(21f)
    var octave by mutableIntStateOf(3)
    var chord by mutableStateOf(false)
}

internal fun pianoNote(x: Float, y: Float, columns: Int): Int? {
    if (x < 0f || x >= columns || y < 0f || y >= 1f) return null
    val boundary = x.roundToInt()
    return if (y < .62f && hasBlackKey(boundary, columns) && abs(x - boundary) <= .3f) {
        whiteNote(boundary) - 1
    } else {
        whiteNote(x.toInt())
    }
}

@Composable
internal fun SequencerKeyboard(
    keys: SequencerKeys,
    maximum: Dp,
    controls: QuickPanel?,
    state: ViewState,
    target: ArmedStep?,
    mode: RecordMode,
    onAction: (Action) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalSequencerPalette.current
    val height = keys.height.coerceAtMost(maximum.value)
    val channel = target?.channel ?: state.selectedChannel.takeIf { it in 0..7 } ?: 7
    val drums = channel < 6
    val maxColumns by rememberUpdatedState(if (drums) 15 else 43)
    LaunchedEffect(maximum) {
        if (keys.height > maximum.value) keys.height = maximum.value
    }
    val dispatch by rememberUpdatedState(onAction)
    fun resize(next: Float) {
        if (next == 0f && keys.open) dispatch(DisarmStepAction)
        keys.height = next
    }
    fun toggle() = resize(if (keys.open) 0f else maximum.value * .65f)
    // Reserve the same trailing column as the Quick Controls handle, even while resizing.
    val panelWidth = (controls?.visible ?: 0f).dp
    Box(modifier.padding(end = panelWidth).fillMaxWidth().height(maxOf(height.dp, keyboardTabHeight))) {
        if (height > 0f) {
            val columns = keys.columns.roundToInt().coerceAtMost(maxColumns)
            val highestOctave = (if (drums) 5 else 7) - (columns + 5) / 7
            val lowestOctave = if (drums) 3 else 1
            val octave = keys.octave.coerceIn(lowestOctave, highestOctave)
            val root = 12 * (octave + 1)
            val occupied = target != null &&
                state.sequence[Patch.sequenceIndex(channel, target.step)] and Patch.sequenceMask(channel) != 0
            val stored = remember(occupied, target, state.performance.expression) {
                if (occupied) state.performance.expression.pitchedNotes(channel, target.step) else emptyList()
            }
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(height.dp).background(palette.panel)
                    .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false) } }
            ) {
                PianoKeys(
                    channel,
                    state.lfoSource,
                    root,
                    columns,
                    stored,
                    onNotes = { before, notes ->
                        performKeys(state, channel, target, mode, keys.chord, before, notes, dispatch)
                    },
                    modifier = Modifier.weight(1f).fillMaxHeight()
                )
                Column(Modifier.width(octaveWidth).fillMaxHeight()) {
                    KeyboardButton("OCT +", octave < highestOctave, { keys.octave = octave + 1 }, Modifier.weight(1f))
                    KeyboardButton("OCT −", octave > lowestOctave, { keys.octave = octave - 1 }, Modifier.weight(1f))
                }
                Column(Modifier.width(chordWidth).fillMaxHeight()) {
                    val canToggle = !drums && (!state.isPlaying || mode == RecordMode.OFF)
                    KeyboardButton("CHRD", canToggle, { keys.chord = !keys.chord }, Modifier.weight(1f), keys.chord)
                    KeyboardButton(
                        "X",
                        occupied,
                        onClick = { if (target != null) dispatch(KeyboardStepAction(target, emptyList())) },
                        modifier = Modifier.weight(1f)
                    )
                }
                Box(Modifier.width(quickHandleWidth))
            }
        }
        Icon(
            AppIcons.keyboard,
            null,
            tint = palette.accent,
            modifier = Modifier.align(Alignment.TopEnd)
                .size(quickHandleWidth, keyboardTabHeight)
                .background(palette.edge)
                .semantics {
                    contentDescription = "Resize keyboard"
                    role = Role.Button
                    onClick {
                        toggle()
                        true
                    }
                }
                .pointerInput(maximum) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        var horizontal: Boolean? = null
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            val movement = if (horizontal == null) {
                                change.position - down.position
                            } else {
                                change.positionChange()
                            }
                            if (horizontal == null && movement.getDistance() > viewConfiguration.touchSlop) {
                                horizontal = abs(movement.x) > abs(movement.y)
                            }
                            change.consume()
                            when (horizontal) {
                                true -> {
                                    val limit = maxColumns.toFloat()
                                    val next = keys.columns.coerceAtMost(limit) + movement.x / (8f * density)
                                    keys.columns = next.coerceIn(8f, limit)
                                }
                                false -> {
                                    val next = keys.height.coerceAtMost(maximum.value) - movement.y / density
                                    resize(next.coerceIn(0f, maximum.value))
                                }
                                null -> if (!change.pressed) toggle()
                            }
                            if (!change.pressed) break
                        }
                    }
                }
        )
    }
}

@Composable
private fun KeyboardButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false
) {
    val palette = LocalSequencerPalette.current
    Box(
        modifier.fillMaxWidth().background(if (selected && enabled) palette.depressed else palette.panel)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (enabled) palette.label else palette.edge,
            fontFamily = sequencerFont,
            fontSize = 12.sp,
            maxLines = 1
        )
    }
}

internal fun performKeys(
    state: ViewState,
    channel: Int,
    target: ArmedStep?,
    mode: RecordMode,
    chord: Boolean,
    before: List<Int>,
    notes: List<Int>,
    dispatch: (Action) -> Unit
) {
    val capture = state.isPlaying && mode != RecordMode.OFF
    val attack = notes.any { it !in before }
    if (channel < 6) {
        for (note in notes) {
            if (note in before) continue
            val pitch = note - 60
            if (capture) {
                dispatch(DrumHitAction(channel, state.presetKey, DrumHitGesture.TAP, pitch))
            } else {
                dispatch(LiveDrumAction(channel, pitch))
            }
        }
    } else {
        dispatch(LiveNotesAction(channel, notes, capture, mode == RecordMode.OVERDUB, attack))
        if (attack && !capture && target != null) {
            val entered = if (chord) notes.filter { it !in before } else notes
            dispatch(KeyboardStepAction(target, entered, chord))
        }
    }
}

@Composable
private fun PianoKeys(
    channel: Int,
    source: Long,
    root: Int,
    columns: Int,
    stored: List<Int>,
    onNotes: (List<Int>, List<Int>) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalSequencerPalette.current
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    val currentRoot by rememberUpdatedState(root)
    val currentColumns by rememberUpdatedState(columns)
    val send by rememberUpdatedState(onNotes)
    var pressed by remember(channel, source) { mutableStateOf(emptyList<Int>()) }
    val resources = LocalContext.current.resources
    val paint = remember(resources) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = resources.getFont(R.font.chakra_petch_medium)
            textAlign = Paint.Align.CENTER
        }
    }
    val labels = remember(root, columns) {
        Array(columns) { i ->
            val pitch = root + whiteNote(i)
            if (pitch % 12 == 0) "C${pitch / 12 - 1}" else noteNames[pitch % 12]
        }
    }
    Canvas(
        modifier.semantics { contentDescription = "Note keyboard" }
            .pointerInput(channel, source, resumed) {
                if (!resumed) return@pointerInput
                // Keep the original release destination if a voice change disposes this gesture.
                val release = onNotes
                val contacts = linkedMapOf<PointerId, Int?>()
                try {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            var changed = false
                            for (touch in event.changes) {
                                // Never adopt a finger already down when a new voice takes over.
                                if (touch.previousPressed && touch.id !in contacts) continue
                                if (touch.pressed && touch.previousPressed && touch.positionChange() == Offset.Zero) {
                                    continue
                                }
                                val note = if (touch.pressed && !touch.isConsumed) {
                                    val x = touch.position.x * currentColumns / size.width
                                    val y = touch.position.y / size.height
                                    pianoNote(x, y, currentColumns)?.plus(currentRoot)
                                } else {
                                    null
                                }
                                touch.consume()
                                val old = if (touch.pressed) contacts.put(touch.id, note) else contacts.remove(touch.id)
                                if (old != note) changed = true
                            }
                            if (!changed) continue
                            val notes = contacts.values.filterNotNull().distinct()
                            if (notes != pressed) {
                                send(pressed, notes)
                                pressed = notes
                            }
                        }
                    }
                } finally {
                    if (pressed.isNotEmpty()) {
                        release(pressed, emptyList())
                        pressed = emptyList()
                    }
                }
            }
    ) {
        val width = size.width / columns
        val gap = 1.dp.toPx()
        val white = Size((width - gap).coerceAtLeast(0f), size.height)
        val black = Size(width * .6f, size.height * .62f)
        fun key(note: Int, x: Float, bounds: Size, dark: Boolean) {
            val color = when {
                note in pressed -> palette.selection
                dark -> palette.blackKey
                else -> palette.pianoKey
            }
            drawRect(color, Offset(x, 0f), bounds)
            if (note in stored) {
                val center = Offset(x + bounds.width / 2, bounds.height * if (dark) .72f else .7f)
                val radius = minOf(4.dp.toPx(), bounds.width * .28f, bounds.height * .09f)
                drawCircle(palette.body, radius + gap, center)
                drawCircle(palette.accent, radius, center)
            }
        }
        for (i in 0 until columns) {
            val pitch = root + whiteNote(i)
            key(pitch, width * i, white, false)
            if (size.height >= 42.dp.toPx()) {
                val tonic = pitch % 12 == 0
                paint.textSize = minOf((if (tonic) 14.dp else 11.dp).toPx(), width * .58f, size.height * .18f)
                paint.color = (if (tonic) palette.body else palette.edge).toArgb()
                drawContext.canvas.nativeCanvas.drawText(labels[i], (i + .5f) * width, size.height - 4.dp.toPx(), paint)
            }
        }
        for (i in 1 until columns) {
            if (hasBlackKey(i, columns)) key(root + whiteNote(i) - 1, (i - .3f) * width, black, true)
        }
    }
}
