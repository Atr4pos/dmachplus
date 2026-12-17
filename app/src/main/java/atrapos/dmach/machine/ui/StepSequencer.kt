package atrapos.dmach.machine.ui

import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import atrapos.dmach.BuildConfig
import atrapos.dmach.data.Patch.Companion.CHANNELS
import atrapos.dmach.data.Patch.Companion.PAGE_STEPS
import atrapos.dmach.data.Patch.Companion.STEPS
import atrapos.dmach.data.Patch.Companion.sequenceIndex
import atrapos.dmach.data.Patch.Companion.sequenceMask
import atrapos.dmach.data.StepExpression
import atrapos.dmach.data.Steps
import atrapos.dmach.data.TrackSettings
import atrapos.dmach.machine.state.ArmedStep
import atrapos.dmach.util.StartupDiagnostics
import atrapos.dmach.util.toPx
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.delay

internal val noteNames = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

internal fun stepLabel(expression: StepExpression, channel: Int, step: Int, note: Int): String = if (channel < 6) {
    val pitch = expression.drumPitchOffset(channel, step)
    when {
        pitch > 0 -> "+$pitch"
        pitch < 0 -> "$pitch"
        else -> ""
    }
} else if (expression.pitchedNotes(channel, step).size > 1) {
    "CHRD"
} else {
    "${noteNames[note % 12]}${note / 12 - 1}"
}

internal fun stepFaceColor(enabled: Boolean, checked: Boolean, column: Int, velocity: Int, onSurface: Color): Color =
    when {
        !enabled -> onSurface.copy(alpha = .25f)
        checked -> velocityColor(velocity)
        column % 8 >= 4 -> Color(0xFF606A70)
        else -> Color(0xFF78858B)
    }

internal const val STEP_FLASH_BRIGHTNESS = .55f
internal const val EMPTY_FLASH_BRIGHTNESS = STEP_FLASH_BRIGHTNESS * .25f
private const val STEP_EDIT_HOLD_MILLIS = 250L
private const val STEP_EDIT_IDLE_MILLIS = 1000L

private enum class StepEditControl { PITCH, GAIN }

internal class TrackLengthPreview(
    val channel: Int,
    private val maximum: Int,
    saved: Int?
) {
    companion object {
        private const val FADE_MS = 250L
        private const val STEP_FADE_OUT_MS = 500L
        private const val MAX_STAGGER_MS = 90L
        const val SETTLE_MS = STEP_FADE_OUT_MS + MAX_STAGGER_MS
    }

    var length by mutableIntStateOf(saved?.coerceIn(1, maximum) ?: maximum)
        private set
    val page: Int get() = (length - 1) / PAGE_STEPS
    val patternSteps: Steps get() = Steps(maximum).expandedForLane(length)
    var held by mutableStateOf(true)
        private set
    private val openedAt = SystemClock.uptimeMillis()
    private var releasedAt = 0L
    private val from = FloatArray(STEPS) { if (it < length) 0f else 1f }
    private val startAt = LongArray(STEPS)

    fun dimAmount(step: Int, now: Long): Float {
        val target = if (step < length) 0f else 1f
        val duration = if (step < length) FADE_MS else STEP_FADE_OUT_MS
        val progress = ((now - startAt[step]) / duration.toFloat()).coerceIn(0f, 1f)
        return from[step] + (target - from[step]) * progress
    }

    fun moveTo(next: Int) {
        if (next == length) return
        val now = SystemClock.uptimeMillis()
        val crossed = if (next > length) length until next else length - 1 downTo next
        val intervals = (abs(next - length) - 1).coerceAtLeast(1)
        for ((order, step) in crossed.withIndex()) {
            // Sample the in-flight fade before reversing a fast swipe.
            from[step] = dimAmount(step, now)
            startAt[step] = now + minOf(order * 16L, order * MAX_STAGGER_MS / intervals)
        }
        length = next
    }

    fun release() {
        releasedAt = SystemClock.uptimeMillis()
        held = false
    }

    fun outlineAlpha(now: Long): Float {
        val pulseTime = if (held) now else releasedAt
        val phase = (pulseTime - openedAt).coerceAtLeast(0L) % 2000L
        val pulse = minOf(phase, 2000L - phase) / 1000f
        val remaining = if (held) 1f else (1f - (now - releasedAt) / FADE_MS.toFloat()).coerceIn(0f, 1f)
        return pulse * remaining
    }
}

// Display rows only; stored channel IDs and audio routing remain unchanged.
internal val sequencerChannelOrder = listOf(7, 6, 0, 1, 5, 3, 2, 4)

internal fun fitStepLabel(
    paint: android.graphics.Paint,
    label: String,
    maxTextSize: Float,
    availableWidth: Float,
    availableHeight: Float
) {
    paint.textSize = maxTextSize.coerceAtLeast(0f)
    val width = paint.measureText(label)
    val height = paint.descent() - paint.ascent()
    val widthScale = if (width > 0f) (availableWidth / width).coerceIn(0f, 1f) else 1f
    val heightScale = if (height > 0f) (availableHeight / height).coerceIn(0f, 1f) else 1f
    paint.textSize *= minOf(widthScale, heightScale)
}

internal fun stepDescription(channel: Int, step: Int, muted: Boolean, outsideLane: Boolean) = buildString {
    append(ChannelName.entries[channel].name)
    append(" step ")
    append(step + 1)
    if (muted) append(", muted")
    if (outsideLane) append(", outside lane length")
}

@Composable
internal fun StepSequencer(
    sequenceId: Int,
    sequence: PersistentList<Int>,
    sequenceLength: Steps,
    committedSteps: Steps,
    page: Int,
    playhead: SequencerPlayhead?,
    onSequenceChange: (PersistentList<Int>, Pair<Int, Int>) -> Unit,
    modifier: Modifier = Modifier,
    tracks: ImmutableList<TrackSettings> = persistentListOf(),
    mutedChannels: ImmutableSet<Int> = persistentSetOf(),
    wheel: TrackLengthPreview? = null,
    wheelText: String = "",
    expression: StepExpression = StepExpression(),
    selectedStepChannel: Int = -1,
    selectedStep: Int = -1,
    keyboardTarget: ArmedStep? = null,
    onSelectStep: (Int, Int) -> Unit = { _, _ -> },
    onCopyStep: (Int, Int) -> Unit = { _, _ -> },
    onPasteStep: (Int, Int) -> Unit = { _, _ -> },
    onGainDrag: (Int, Int, Float, Boolean) -> Unit = { _, _, _, _ -> },
    onStepNoteChange: (Int, Int, Int) -> Unit = { _, _, _ -> },
    onArmStep: (Int, Int, Boolean) -> Unit = { _, _, _ -> }
) {
    val diagnosticCompositionStart = if (StartupDiagnostics.enabled) android.os.SystemClock.uptimeMillis() else 0L
    if (StartupDiagnostics.enabled) {
        StartupDiagnostics.event("sequencer.compose.begin")
        SideEffect {
            val elapsed = android.os.SystemClock.uptimeMillis() - diagnosticCompositionStart
            StartupDiagnostics.event("sequencer.compose.commit elapsedMs=$elapsed")
        }
    }
    // PERF-19c compares grid drawing in one Debug APK without changing the shared playhead.
    val staticHighlight = if (BuildConfig.DEBUG) {
        val activity = LocalActivity.current
        remember(activity) { activity?.intent?.getBooleanExtra("dmach.staticGridHighlight", false) == true }
    } else {
        false
    }
    val firstDiagnosticDraw = remember { if (StartupDiagnostics.enabled) AtomicBoolean(false) else null }
    val currentExpression = rememberUpdatedState(expression)
    val currentCallbacks = rememberUpdatedState(
        StepSequencerCallbacks(
            onSequenceChange,
            onSelectStep,
            onArmStep,
            onCopyStep,
            onPasteStep,
            onGainDrag,
            onStepNoteChange
        )
    )
    val density = LocalDensity.current
    val onSurface = MaterialTheme.colorScheme.onSurface
    val notePaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
    }
    val noteColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val darkNoteColor = MaterialTheme.colorScheme.onSecondary.toArgb()
    val highlight = MaterialTheme.colorScheme.onSurface
    val columnGap = 1.dp.toPx()
    val rowGap = 1.5.dp.toPx().coerceAtLeast(1f)
    val editorGap = 1.dp.toPx()
    var size by remember { mutableStateOf(IntSize.Zero) }
    val steps = remember(sequenceId) { sequence.toIntArray() }
    var stepChanges by remember(sequenceId) { mutableIntStateOf(0) }
    // Both touch painting and accessibility operate on the latest local pattern.
    val toggleCell: (Pair<Int, Int>) -> Unit = remember(sequenceId) {
        var snapshot = sequence
        { cell: Pair<Int, Int> ->
            val (index, mask) = cell
            steps[index] = steps[index] xor mask
            snapshot = snapshot.set(index, steps[index])
            stepChanges++
            currentCallbacks.value.onSequenceChange(snapshot, cell)
        }
    }
    val editor = remember(sequenceId, page, sequenceLength) { StepEditorState() }
    if (editor.editingStep != null) StepEditEffects(editor)
    val stepSize = remember(size, columnGap) {
        val rowHeight = size.height.toFloat() / CHANNELS
        val availableWidth = ((size.width - (PAGE_STEPS - 1) * columnGap) / PAGE_STEPS).coerceAtLeast(0f)
        Size(availableWidth, rowHeight)
    }
    val columnPitch = stepSize.width + columnGap
    val gridLeft = ((size.width - PAGE_STEPS * stepSize.width - (PAGE_STEPS - 1) * columnGap) / 2f)
        .coerceAtLeast(0f)
    val faceSize = Size(stepSize.width, (stepSize.height - rowGap).coerceAtLeast(0f))
    val radius = faceSize.minDimension / 2f
    val stepOutline = remember(faceSize) { stepSquircle(faceSize) }

    // Geometry changes only when the editor or layout changes, never with finger movement.
    val editGeometry = remember(editor.editingStep, stepSize, columnPitch, gridLeft, editorGap) {
        editor.editingStep?.let { (channel, step) ->
            val row = sequencerChannelOrder.indexOf(channel)
            val column = step % PAGE_STEPS
            val panel = Rect(
                Offset(gridLeft + column * columnPitch, row * stepSize.height),
                stepSize
            )
            StepEditGeometry(
                panel,
                stepEditInfoBounds(panel, editorGap),
                row * PAGE_STEPS + column
            )
        }
    }
    val currentEditGeometry = rememberUpdatedState(editGeometry)
    val editLabel = remember(editor.editingStep, editor.editingControl, expression) {
        editor.editingStep?.let { (channel, step) ->
            when (editor.editingControl) {
                StepEditControl.GAIN -> "${expression.velocity(channel, step)}%"
                StepEditControl.PITCH -> if (channel < 6) {
                    val pitch = expression.drumPitchOffset(channel, step)
                    if (pitch > 0) "P+$pitch" else "P$pitch"
                } else {
                    val note = expression.note(channel, step)
                    if (note >= 0) "${noteNames[note % 12]}${note / 12 - 1}" else "—"
                }
                null -> ""
            }
        } ?: ""
    }
    val editPitchOffset = remember(editor.editingStep, editor.editingControl, editor.originalNote, expression) {
        editor.editingStep?.let { (channel, step) ->
            if (channel >= 6 && editor.editingControl == StepEditControl.PITCH && editor.originalNote >= 0) {
                val note = expression.note(channel, step)
                val offset = note - editor.originalNote
                if (note >= 0 && offset != 0) {
                    if (offset > 0) "+$offset" else "$offset"
                } else {
                    null
                }
            } else {
                null
            }
        }
    }
    val maxLabelSize = 12.dp.toPx()
    // Playhead redraws reuse label text/metrics. None of the preparation below
    // depends on glow; density and theme changes must invalidate the cache.
    val wheelColor = MaterialTheme.colorScheme.secondary
    val wheelInk = MaterialTheme.colorScheme.onSecondary
    val wheelChannel = wheel?.takeIf { it.held }?.channel ?: -1
    val wheelClock = produceState(0L, wheel) {
        if (wheel != null) {
            while (true) withFrameMillis { value = SystemClock.uptimeMillis() }
        }
    }
    var lastWheelChannel by remember { mutableIntStateOf(-1) }
    LaunchedEffect(wheelChannel) { if (wheelChannel >= 0) lastWheelChannel = wheelChannel }
    val wheelAlpha = androidx.compose.animation.core.animateFloatAsState(
        if (wheelChannel >= 0) 1f else 0f,
        androidx.compose.animation.core.tween(if (wheelChannel >= 0) 0 else 100),
        label = "Track length"
    )
    // Draws retain immutable cells. This lookup is only used while preparing a new list.
    val cells = remember(
        stepSize, page, columnPitch, gridLeft, density, noteColor, darkNoteColor, onSurface, highlight
    ) {
        arrayOfNulls<DrawableStep>(CHANNELS * PAGE_STEPS)
    }
    val drawableSteps = remember(
        steps, stepChanges, stepSize, page, sequenceLength, expression, onSurface, highlight, columnPitch, gridLeft,
        density, noteColor, darkNoteColor, tracks, committedSteps
    ) {
        List(CHANNELS * PAGE_STEPS) { cell ->
            val row = cell / PAGE_STEPS
            val channel = sequencerChannelOrder[row]
            val column = cell % PAGE_STEPS
            val step = page * PAGE_STEPS + column
            val enabled = step < sequenceLength.value
            val checked = steps[sequenceIndex(channel, step)] and sequenceMask(channel) != 0
            val velocity = expression.velocity(channel, step)
            val dimmed = step >= (tracks.getOrNull(channel)?.effectiveLength(committedSteps) ?: committedSteps.value)
            val note = if (channel >= 6) expression.note(channel, step) else -1
            val labelKey = when {
                !enabled || !checked -> Int.MIN_VALUE
                channel < 6 -> expression.drumPitchOffset(channel, step)
                note < 0 -> Int.MIN_VALUE
                channel == 6 && expression.bassChords[step].size > 1 -> -2
                channel == 7 && expression.synthChords[step].size > 1 -> -2
                else -> note
            }
            val previous = cells[cell]
            if (previous != null &&
                previous.enabled == enabled &&
                previous.checked == checked &&
                previous.velocity == velocity &&
                previous.dimmed == dimmed &&
                previous.labelKey == labelKey
            ) {
                return@List previous
            }
            val baseColor = stepFaceColor(enabled, checked, column, velocity, onSurface)
            val color = if (enabled && dimmed) lerp(baseColor, Color.Black, .55f) else baseColor
            val label = if (labelKey == Int.MIN_VALUE) {
                null
            } else {
                val ink = when {
                    channel < 6 -> Color(0xFF303030).toArgb()
                    color.luminance() > .3f -> darkNoteColor
                    else -> noteColor
                }
                val fitted = if (previous != null && previous.labelKey == labelKey) previous.label else null
                if (fitted != null) {
                    if (fitted.color == ink) fitted else fitted.copy(color = ink)
                } else {
                    val text = stepLabel(expression, channel, step, note)
                    fitStepLabel(
                        notePaint,
                        text,
                        minOf(maxLabelSize, stepSize.minDimension * .34f),
                        stepSize.minDimension * .72f,
                        stepSize.minDimension * .44f
                    )
                    StepGridLabel(text, notePaint.textSize, -(notePaint.ascent() + notePaint.descent()) / 2, ink)
                }
            }
            DrawableStep(
                baseColor = baseColor,
                color = color,
                flashColor = lerp(color, highlight, if (checked) STEP_FLASH_BRIGHTNESS else EMPTY_FLASH_BRIGHTNESS),
                offset = Offset(gridLeft + column * columnPitch, row * stepSize.height),
                channel = channel,
                step = step,
                enabled = enabled,
                checked = checked,
                velocity = velocity,
                dimmed = dimmed,
                labelKey = labelKey,
                label = label
            ).also { cells[cell] = it }
        }
    }

    Layout(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged {
                size = it
                if (StartupDiagnostics.enabled) StartupDiagnostics.event("sequencer.size ${it.width}x${it.height}")
            }
            .clipToBounds()
            .pointerInput(sequenceId, size, page, sequenceLength, committedSteps, columnGap, density) {
                handleStepGestures(
                    steps,
                    page,
                    Steps(minOf(sequenceLength.value, committedSteps.value)),
                    stepSize,
                    columnPitch,
                    gridLeft,
                    editor,
                    currentExpression,
                    currentEditGeometry,
                    currentCallbacks,
                    toggleCell
                )
            }
            .graphicsLayer()
            .drawWithContent {
                val firstDraw = size.width > 0 &&
                    size.height > 0 &&
                    firstDiagnosticDraw?.compareAndSet(false, true) == true
                val drawStart = if (firstDraw) android.os.SystemClock.uptimeMillis() else 0L
                if (firstDraw) StartupDiagnostics.event("sequencer.draw.begin")
                drawContent()
                editGeometry?.let { geometry ->
                    drawStepEditor(
                        geometry,
                        drawableSteps,
                        stepOutline,
                        highlight,
                        notePaint,
                        noteColor,
                        darkNoteColor,
                        editor.editingControl,
                        editLabel,
                        editPitchOffset
                    )
                }
                val row = sequencerChannelOrder.indexOf(if (wheelChannel >= 0) wheelChannel else lastWheelChannel)
                if (row >= 0 && wheelAlpha.value > 0f) {
                    val origin = drawableSteps[row * PAGE_STEPS].offset
                    drawCircle(
                        wheelColor,
                        (radius - 1.dp.toPx()).coerceAtLeast(0f),
                        origin + stepSize.center,
                        alpha = wheelAlpha.value
                    )
                    if (wheelChannel >= 0) {
                        fitStepLabel(
                            notePaint,
                            wheelText,
                            maxLabelSize,
                            stepSize.minDimension - 2.dp.toPx(),
                            stepSize.minDimension
                        )
                        notePaint.color = wheelInk.toArgb()
                        drawIntoCanvas { canvas ->
                            canvas.nativeCanvas.drawText(
                                wheelText,
                                origin.x + stepSize.width / 2,
                                origin.y + (stepSize.height - notePaint.ascent() - notePaint.descent()) / 2,
                                notePaint
                            )
                        }
                    }
                }
                if (wheel != null && (wheel.length - 1) / PAGE_STEPS == page) {
                    val endpointRow = sequencerChannelOrder.indexOf(wheel.channel)
                    val cell = drawableSteps[endpointRow * PAGE_STEPS + (wheel.length - 1) % PAGE_STEPS]
                    drawCircle(
                        Color.Black,
                        (radius - 1.dp.toPx()).coerceAtLeast(0f),
                        cell.offset + stepSize.center,
                        alpha = wheel.outlineAlpha(wheelClock.value),
                        style = Stroke(2.dp.toPx())
                    )
                }
                if (firstDraw) {
                    StartupDiagnostics.event(
                        "sequencer.draw.end elapsedMs=${android.os.SystemClock.uptimeMillis() - drawStart}"
                    )
                }
            },
        content = {
            repeat(PAGE_STEPS) { column ->
                val step = page * PAGE_STEPS + column
                val activeChannels = remember(playhead, step, sequenceLength) {
                    playhead?.observeColumnChannels(step, sequenceLength.value)
                }
                val wheelDim by remember(wheel, step) {
                    derivedStateOf(structuralEqualityPolicy()) { wheel?.dimAmount(step, wheelClock.value) ?: 0f }
                }
                val columnLeft = drawableSteps[column].offset.x.toInt().toFloat()
                fun DrawScope.drawFaces(mask: Int, active: Boolean, glow: Float) {
                    translate(-columnLeft, 0f) {
                        drawStepColumn(
                            drawableSteps, column, mask, active, glow, selectedStepChannel, selectedStep,
                            stepSize, faceSize, stepOutline, highlight, wheel, wheelDim
                        )
                    }
                }
                Layout(
                    content = {
                        repeat(CHANNELS) { row ->
                            val cell = drawableSteps[row * PAGE_STEPS + column]
                            // Dimmed hits are editable, including on muted or shortened lanes.
                            val editable = cell.enabled && step < committedSteps.value
                            Spacer(
                                Modifier.semantics {
                                    contentDescription = stepDescription(
                                        cell.channel,
                                        step,
                                        cell.channel in mutedChannels,
                                        cell.dimmed
                                    )
                                    role = Role.Checkbox
                                    toggleableState = ToggleableState(cell.checked)
                                    traversalIndex = (row * PAGE_STEPS + column).toFloat()
                                    if (editable) {
                                        onClick {
                                            toggleCell(sequenceIndex(cell.channel, step) to sequenceMask(cell.channel))
                                            true
                                        }
                                    } else {
                                        disabled()
                                    }
                                }
                            )
                        }
                    },
                    modifier = Modifier
                        .graphicsLayer()
                        .drawWithContent {
                            // Keep outlines and labels in the column layer across fade frames.
                            drawFaces(activeChannels?.value ?: 0, active = false, glow = 0f)
                            drawContent()
                            translate(-columnLeft, 0f) {
                                drawStepLabels(drawableSteps, column, keyboardTarget, stepSize, faceSize, notePaint)
                            }
                        }
                        .graphicsLayer()
                        .drawBehind {
                            val mask = activeChannels?.value ?: 0
                            if (mask != 0 && playhead != null) {
                                // Static cells follow the lane mask without subscribing to fade frames.
                                drawFaces(mask, active = true, glow = if (staticHighlight) 1f else playhead.glow)
                            }
                        }
                ) { lanes, limits ->
                    val height = limits.maxHeight
                    val width = limits.maxWidth
                    val targets = lanes.mapIndexed { row, lane ->
                        val laneHeight = (row + 1) * height / CHANNELS - row * height / CHANNELS
                        lane.measure(Constraints.fixed(width, laneHeight))
                    }
                    layout(width, height) {
                        targets.forEachIndexed { row, target -> target.place(0, row * height / CHANNELS) }
                    }
                }
            }
        }
    ) { columns, constraints ->
        // Integer layer bounds enclose the original fractional cell positions.
        val height = constraints.maxHeight
        val placeables = columns.mapIndexed { column, measurable ->
            val left = drawableSteps[column].offset.x
            val width = ceil(left + stepSize.width).toInt() - left.toInt()
            measurable.measure(Constraints.fixed(width, height))
        }
        layout(constraints.maxWidth, height) {
            placeables.forEachIndexed { column, placeable ->
                placeable.place(drawableSteps[column].offset.x.toInt(), 0)
            }
        }
    }
}

@Stable
private class StepEditorState {
    var editingStep by mutableStateOf<Pair<Int, Int>?>(null)
    var originalNote by mutableIntStateOf(-1)
    var editingControl by mutableStateOf<StepEditControl?>(null)
    var panelTouched by mutableStateOf(false)
    var panelRelease by mutableIntStateOf(0)
}

private data class StepSequencerCallbacks(
    val onSequenceChange: (PersistentList<Int>, Pair<Int, Int>) -> Unit,
    val onSelectStep: (Int, Int) -> Unit,
    val onArmStep: (Int, Int, Boolean) -> Unit,
    val onCopyStep: (Int, Int) -> Unit,
    val onPasteStep: (Int, Int) -> Unit,
    val onGainDrag: (Int, Int, Float, Boolean) -> Unit,
    val onStepNoteChange: (Int, Int, Int) -> Unit
)

@Composable
private fun StepEditEffects(editor: StepEditorState) {
    LaunchedEffect(editor.editingStep, editor.panelTouched, editor.panelRelease) {
        if (editor.editingStep != null && !editor.panelTouched) {
            delay(STEP_EDIT_IDLE_MILLIS)
            if (!editor.panelTouched) editor.editingStep = null
        }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private suspend fun PointerInputScope.handleStepGestures(
    steps: IntArray,
    page: Int,
    sequenceLength: Steps,
    stepSize: Size,
    columnPitch: Float,
    gridLeft: Float,
    editor: StepEditorState,
    expression: State<StepExpression>,
    editGeometry: State<StepEditGeometry?>,
    callbacks: State<StepSequencerCallbacks>,
    toggleCell: (Pair<Int, Int>) -> Unit
) {
    fun stepAt(position: Offset): Pair<Int, Int>? {
        if (
            !position.x.isFinite() ||
            !position.y.isFinite() ||
            position.x < gridLeft ||
            position.y < 0 ||
            position.x >= size.width ||
            position.y >= size.height ||
            stepSize.width <= 0 ||
            stepSize.height <= 0
        ) {
            return null
        }
        val column = ((position.x - gridLeft) / columnPitch).toInt()
        val row = (position.y / stepSize.height).toInt()
        val step = page * PAGE_STEPS + column
        if (column !in 0 until PAGE_STEPS || row !in 0 until CHANNELS || step >= sequenceLength.value) {
            return null
        }
        val cellX = position.x - (gridLeft + column * columnPitch)
        if (cellX >= stepSize.width) return null
        val channel = sequencerChannelOrder[row]
        return sequenceIndex(channel, step) to sequenceMask(channel)
    }

    awaitEachGesture {
        val down = awaitFirstDown()
        // Continuation touches must start inside the original step box.
        val panel = editor.editingStep?.takeIf { (channel, step) ->
            step < sequenceLength.value &&
                steps[sequenceIndex(channel, step)] and sequenceMask(channel) != 0 &&
                editGeometry.value?.panel?.contains(down.position) == true
        }
        val first = panel?.let { (channel, step) ->
            sequenceIndex(channel, step) to sequenceMask(channel)
        } ?: stepAt(down.position) ?: return@awaitEachGesture
        down.consume()
        val row = (down.position.y / stepSize.height).toInt()
        val channel = panel?.first ?: sequencerChannelOrder[row]
        val step = panel?.second
            ?: (page * PAGE_STEPS + ((down.position.x - gridLeft) / columnPitch).toInt())
        val wasChecked = steps[first.first] and first.second != 0
        var pending = panel == null
        var editing = panel != null
        editor.panelTouched = editing
        if (!editing) {
            editor.editingStep = null
            editor.originalNote = -1
            editor.editingControl = null
        }
        var previousPosition = down.position
        var control = if (editing) editor.editingControl else null
        var pitchRemainder = 0f
        var firstGainMovement = true
        val gainPerPixel = 100f / 100.dp.toPx()
        val pitchPerPixel = 1f / (if (channel < 6) 1.dp else 4.dp).toPx()
        val selectionSlop = 5.dp.toPx()
        var axisTracker = StepEditAxisTracker(
            when (control) {
                StepEditControl.PITCH -> 1
                StepEditControl.GAIN -> 2
                null -> 0
            },
            down.position,
            selectionSlop
        )
        fun beginEditing() {
            pending = false
            editing = true
            editor.editingStep = channel to step
            editor.originalNote = if (channel >= 6 && wasChecked) expression.value.note(channel, step) else -1
            editor.panelTouched = true
            axisTracker = StepEditAxisTracker(0, previousPosition, selectionSlop)
            if (!wasChecked) callbacks.value.onPasteStep(channel, step)
            callbacks.value.onArmStep(channel, step, wasChecked)
        }
        if (editing) callbacks.value.onCopyStep(channel, step)
        fun paint(cell: Pair<Int, Int>) {
            val (index, mask) = cell
            if ((steps[index] and mask != 0) == wasChecked) {
                toggleCell(cell)
            }
        }
        fun beginPainting() {
            pending = false
            previousPosition = down.position
            paint(first)
        }
        fun paintStroke(from: Offset, to: Offset) {
            if (!from.x.isFinite() || !from.y.isFinite() || !to.x.isFinite() || !to.y.isFinite()) return
            val dx = to.x - from.x
            val dy = to.y - from.y
            // Clip the segment to each column's face, excluding the gap. Visit rows in travel order.
            val columns = if (dx < 0f) PAGE_STEPS - 1 downTo 0 else 0 until PAGE_STEPS
            for (column in columns) {
                val target = page * PAGE_STEPS + column
                if (target >= sequenceLength.value) continue
                val left = gridLeft + column * columnPitch
                val right = left + stepSize.width
                if (maxOf(from.x, to.x) < left || minOf(from.x, to.x) >= right) continue
                val entry = if (dx > 0f) left else right
                val exit = if (dx > 0f) right else left
                val start = if (dx == 0f) 0f else ((entry - from.x) / dx).coerceAtLeast(0f)
                val end = if (dx == 0f) 1f else ((exit - from.x) / dx).coerceAtMost(1f)
                if (end <= start) continue
                val y1 = (from.y + start * dy) / stepSize.height
                val y2 = (from.y + end * dy) / stepSize.height
                val top = floor(minOf(y1, y2)).toInt().coerceAtLeast(0)
                val bottom = if (y1 == y2) floor(y1).toInt() else ceil(maxOf(y1, y2)).toInt() - 1
                val rows = top..minOf(bottom, CHANNELS - 1)
                for (targetRow in if (dy < 0f) rows.reversed() else rows) {
                    val lane = sequencerChannelOrder[targetRow]
                    paint(sequenceIndex(lane, target) to sequenceMask(lane))
                }
            }
            // Include a sample landing exactly on the leading edge of a cell.
            stepAt(to)?.let(::paint)
        }
        if (!wasChecked) {
            paint(first)
            callbacks.value.onSelectStep(channel, step)
        }
        try {
            while (true) {
                val event = if (pending) {
                    val heldFor = android.os.SystemClock.uptimeMillis() - down.uptimeMillis
                    val remaining = (STEP_EDIT_HOLD_MILLIS - heldFor).coerceAtLeast(1L)
                    withTimeoutOrNull(remaining) { awaitPointerEvent() }
                } else {
                    awaitPointerEvent()
                }
                if (event == null) {
                    beginEditing()
                    continue
                }
                val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                if (pointer.isConsumed) break
                // A batch can cross the drag threshold and return to its starting point.
                // Decide paint versus hold from the first qualifying sample in time order.
                if (!editing) {
                    for (sample in pointer.historical) {
                        if (pending && sample.uptimeMillis - down.uptimeMillis >= STEP_EDIT_HOLD_MILLIS) {
                            beginEditing()
                            break
                        }
                        if (pending) {
                            if ((sample.position - down.position).getDistance() <= viewConfiguration.touchSlop) continue
                            beginPainting()
                        }
                        paintStroke(previousPosition, sample.position)
                        previousPosition = sample.position
                    }
                }
                if (pending && pointer.uptimeMillis - down.uptimeMillis >= STEP_EDIT_HOLD_MILLIS) {
                    beginEditing()
                }
                // An up event may carry the last drag delta. Consumed/cancelled events exited above.
                val lifted = !pointer.pressed
                val batchedStroke = !editing && !pending && pointer.historical.isNotEmpty()
                if ((!pointer.positionChanged() && !batchedStroke) ||
                    (pending && (pointer.position - down.position).getDistance() <= viewConfiguration.touchSlop)
                ) {
                    if (lifted) {
                        if (pending && wasChecked) paint(first)
                        pointer.consume()
                        break
                    }
                    previousPosition = pointer.position
                    continue
                }
                pointer.consume()
                if (pending) beginPainting()
                if (editing) {
                    val previousAxis = axisTracker.axis
                    val movement = axisTracker.move(pointer.position)
                    if (axisTracker.axis != previousAxis) {
                        control = if (axisTracker.axis == 1) StepEditControl.PITCH else StepEditControl.GAIN
                        editor.editingControl = control
                        pitchRemainder = 0f
                        firstGainMovement = true
                    }
                    // Selecting/switching an axis never applies its accumulated movement.
                    if (movement == null) {
                        if (lifted) break
                        continue
                    }
                    if (control == StepEditControl.PITCH) {
                        pitchRemainder += movement.x * pitchPerPixel
                        val delta = pitchRemainder.toInt()
                        if (delta != 0) {
                            if (channel >= 6 && editor.originalNote < 0) {
                                editor.originalNote = expression.value.note(channel, step)
                            }
                            callbacks.value.onStepNoteChange(channel, step, delta)
                            pitchRemainder -= delta
                        }
                    } else if (movement.y != 0f) {
                        callbacks.value.onGainDrag(channel, step, -movement.y * gainPerPixel, firstGainMovement)
                        firstGainMovement = false
                    }
                } else {
                    paintStroke(previousPosition, pointer.position)
                    previousPosition = pointer.position
                }
                if (lifted) break
            }
        } finally {
            editor.panelTouched = false
            if (editing) editor.panelRelease++
        }
    }
}

private fun DrawScope.drawStepColumn(
    drawableSteps: List<DrawableStep>,
    column: Int,
    activeChannels: Int,
    active: Boolean,
    glow: Float,
    selectedStepChannel: Int,
    selectedStep: Int,
    stepSize: Size,
    faceSize: Size,
    stepOutline: Path,
    highlight: Color,
    wheel: TrackLengthPreview?,
    wheelDim: Float
) {
    if (faceSize.minDimension <= 0f) return
    val borderWidth = 1.dp.toPx()
    for (row in 0 until CHANNELS) {
        val cell = drawableSteps[row * PAGE_STEPS + column]
        val isActive = activeChannels and (1 shl cell.channel) != 0
        if (active && !isActive) continue
        val center = cell.offset + stepSize.center
        if (!active) {
            translate(center.x, center.y) { drawPath(stepOutline, Color.Black) }
            if (isActive) continue
        }
        val color = if (wheel != null && wheel.channel == cell.channel && cell.enabled) {
            val base = lerp(cell.baseColor, Color.Black, .55f * wheelDim)
            lerp(base, highlight, glow * if (cell.checked) STEP_FLASH_BRIGHTNESS else EMPTY_FLASH_BRIGHTNESS)
        } else if (glow > 0f) {
            lerp(cell.color, cell.flashColor, glow)
        } else {
            cell.color
        }
        val selected = cell.channel == selectedStepChannel && cell.step == selectedStep && cell.checked
        val inset = if (selected) 4f * borderWidth else 2f * borderWidth
        translate(center.x, center.y) {
            val edgeColor = if (glow > 0f) lerp(color, highlight, glow * if (cell.checked) 1f else .65f) else color
            scale(
                (1f - inset / faceSize.width).coerceAtLeast(0f),
                (1f - inset / faceSize.height).coerceAtLeast(0f),
                pivot = Offset.Zero
            ) {
                drawPath(stepOutline, edgeColor)
            }
            if (glow > 0f) {
                val innerInset = inset + 2f * borderWidth
                scale(
                    (1f - innerInset / faceSize.width).coerceAtLeast(0f),
                    (1f - innerInset / faceSize.height).coerceAtLeast(0f),
                    pivot = Offset.Zero
                ) {
                    drawPath(stepOutline, color)
                }
            }
        }
    }
}

private fun DrawScope.drawStepLabels(
    drawableSteps: List<DrawableStep>,
    column: Int,
    keyboardTarget: ArmedStep?,
    stepSize: Size,
    faceSize: Size,
    notePaint: android.graphics.Paint
) {
    if (faceSize.minDimension <= 0f) return
    val borderWidth = 1.dp.toPx()
    for (row in 0 until CHANNELS) {
        val cell = drawableSteps[row * PAGE_STEPS + column]
        val armed = keyboardTarget != null && cell.channel == keyboardTarget.channel && cell.step == keyboardTarget.step
        if (armed && cell.checked && cell.enabled) {
            val center = cell.offset + stepSize.center
            // Keep the keyboard target visible independently of the selection outline.
            val y = center.y + faceSize.height * .34f
            val halfWidth = faceSize.width * .2f
            val start = Offset(center.x - halfWidth, y)
            val end = Offset(center.x + halfWidth, y)
            drawLine(Color.Black, start, end, 4f * borderWidth)
            drawLine(Color.White, start, end, 2f * borderWidth)
        }
        cell.label?.let { label ->
            notePaint.color = label.color
            notePaint.textSize = label.textSize
            drawIntoCanvas {
                it.nativeCanvas.drawText(
                    label.text,
                    cell.offset.x + stepSize.width / 2,
                    cell.offset.y + stepSize.height / 2 + label.baselineOffset,
                    notePaint
                )
            }
        }
    }
}

internal fun stepSquircle(size: Size): Path = Path().apply {
    // Longer handles than a circle bow each quadrant out toward the corners.
    val halfWidth = size.width / 2f
    val halfHeight = size.height / 2f
    val handleX = halfWidth * .72f
    val handleY = halfHeight * .72f
    moveTo(0f, -halfHeight)
    cubicTo(handleX, -halfHeight, halfWidth, -handleY, halfWidth, 0f)
    cubicTo(halfWidth, handleY, handleX, halfHeight, 0f, halfHeight)
    cubicTo(-handleX, halfHeight, -halfWidth, handleY, -halfWidth, 0f)
    cubicTo(-halfWidth, -handleY, -handleX, -halfHeight, 0f, -halfHeight)
    close()
}

private fun DrawScope.drawStepEditor(
    geometry: StepEditGeometry,
    drawableSteps: List<DrawableStep>,
    stepOutline: Path,
    highlight: Color,
    notePaint: android.graphics.Paint,
    noteColor: Int,
    darkNoteColor: Int,
    editingControl: StepEditControl?,
    editLabel: String,
    editPitchOffset: String?
) {
    val cell = drawableSteps.getOrNull(geometry.cellIndex)
    if (cell != null && cell.enabled && cell.checked) {
        // Both boxes are drawn here; the info box has no touch target.
        val panel = geometry.panel
        val info = geometry.info
        if (panel.width <= 0f) return
        val faceSize = info.size.minDimension
        fun drawEditorFace(bounds: Rect) {
            val factor = bounds.width / panel.width
            translate(bounds.center.x, bounds.center.y) {
                scale(factor, pivot = Offset.Zero) {
                    drawPath(stepOutline, cell.color)
                    drawPath(stepOutline, highlight, style = Stroke(1.dp.toPx() / factor))
                }
            }
        }
        drawEditorFace(panel)
        drawEditorFace(info)
        notePaint.color = if (cell.color.luminance() > .3f) darkNoteColor else noteColor
        drawIntoCanvas {
            fun drawLabel(label: String, fontSize: Float, centerY: Float, height: Float) {
                fitStepLabel(notePaint, label, fontSize, faceSize * .78f, height)
                it.nativeCanvas.drawText(
                    label,
                    info.center.x,
                    centerY - (notePaint.ascent() + notePaint.descent()) / 2,
                    notePaint
                )
            }
            val caption = when (editingControl) {
                StepEditControl.GAIN -> "↕ Vol"
                StepEditControl.PITCH -> if (editPitchOffset == null) "↔ Pitch" else "↔ Pitch $editPitchOffset"
                null -> "↔ Pitch"
            }
            drawLabel(caption, 12.dp.toPx(), info.center.y - faceSize * .15f, faceSize * .24f)
            val valueSize = if (editingControl == null) 12.dp else 19.dp
            drawLabel(
                if (editingControl == null) "↕ Vol" else editLabel,
                valueSize.toPx(),
                info.center.y + faceSize * .15f,
                faceSize * .32f
            )
        }
    }
}

// 0 waits, 1 selects pitch, 2 selects gain.
internal fun stepEditAxis(displacement: Offset, slop: Float): Int {
    val x = abs(displacement.x)
    val y = abs(displacement.y)
    if (maxOf(x, y) <= slop) return 0
    return when {
        x > y * 1.25f -> 1
        y > x * 1.25f -> 2
        else -> 0
    }
}

internal class StepEditAxisTracker(
    initialAxis: Int,
    position: Offset,
    private val slop: Float
) {
    var axis = initialAxis
        private set
    private var anchor = position
    private var previousPosition = position

    fun move(position: Offset): Offset? {
        val movement = position - previousPosition
        previousPosition = position
        val displacement = position - anchor
        if (axis != 0 && stepEditAxis(displacement, 0f) == axis) {
            // Follow the selected axis immediately and keep direction decisions local.
            anchor = position
            return movement
        }
        val selected = stepEditAxis(displacement, slop)
        if (selected != 0) {
            axis = selected
            anchor = position
        }
        // Freeze both values during ambiguous motion or selection of another axis.
        return null
    }
}

private data class StepEditGeometry(
    val panel: Rect,
    val info: Rect,
    val cellIndex: Int
)

internal fun stepEditInfoBounds(panel: Rect, gap: Float): Rect {
    // Align adjacent corners, preferring upper-left when the enlarged box fits.
    val infoSize = Size(panel.width * 1.5f, panel.height * 1.5f)
    val left = if (panel.left >= infoSize.width + gap) panel.left - infoSize.width - gap else panel.right + gap
    val top = if (panel.top >= infoSize.height + gap) panel.top - infoSize.height - gap else panel.bottom + gap
    return Rect(
        Offset(left, top),
        infoSize
    )
}

private data class StepGridLabel(
    val text: String,
    val textSize: Float,
    val baselineOffset: Float,
    val color: Int
)

private data class DrawableStep(
    val baseColor: Color,
    val color: Color,
    val flashColor: Color,
    val offset: Offset,
    val channel: Int,
    val step: Int,
    val enabled: Boolean,
    val checked: Boolean,
    val velocity: Int,
    val dimmed: Boolean,
    val labelKey: Int,
    val label: StepGridLabel?
)

internal fun velocityColor(velocity: Int): Color {
    val value = velocity.coerceIn(0, 100)
    val grey = Color(0xFF78848A)
    val green = Color(0xFF4CAF50)
    val yellow = Color(0xFFFFFF00)
    val orange = Color(0xFFFFA200)
    val softBlue = Color(0xFF9ABCC6)
    return when {
        value <= 25 -> lerp(grey, green, value / 25f)
        value <= 50 -> lerp(green, yellow, (value - 25) / 25f)
        value <= 75 -> lerp(yellow, orange, (value - 50) / 25f)
        else -> lerp(orange, softBlue, (value - 75) / 25f)
    }
}
