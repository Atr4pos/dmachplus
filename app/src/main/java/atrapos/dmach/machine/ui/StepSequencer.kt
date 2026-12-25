package atrapos.dmach.machine.ui

import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.RememberObserver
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.LocalContext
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
import atrapos.dmach.R
import atrapos.dmach.data.Patch.Companion.CHANNELS
import atrapos.dmach.data.Patch.Companion.PAGE_STEPS
import atrapos.dmach.data.Patch.Companion.STEPS
import atrapos.dmach.data.Patch.Companion.sequenceIndex
import atrapos.dmach.data.Patch.Companion.sequenceMask
import atrapos.dmach.data.StepExpression
import atrapos.dmach.data.Steps
import atrapos.dmach.data.TrackSettings
import atrapos.dmach.machine.state.ArmedStep
import atrapos.dmach.util.FollowTrace
import atrapos.dmach.util.FollowTrace.Work.Checkpoint
import atrapos.dmach.util.StartupDiagnostics
import atrapos.dmach.util.toPx
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.PersistentList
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

internal fun stepFaceColor(
    enabled: Boolean,
    checked: Boolean,
    column: Int,
    velocity: Int,
    palette: SequencerPalette
): Color = when {
    !enabled -> palette.unlit
    checked -> palette.stepLight(velocity)
    palette.lightMode -> palette.stepFace(column)
    column % 8 >= 4 -> palette.voice
    else -> palette.face
}

internal const val STEP_FLASH_BRIGHTNESS = .55f
internal const val EMPTY_FLASH_BRIGHTNESS = STEP_FLASH_BRIGHTNESS * .25f
private const val SAVED_LANE_DIM = .62f
private const val STEP_EDIT_HOLD_MILLIS = 250L
private const val STEP_EDIT_IDLE_MILLIS = 1000L

internal enum class StepEditControl { PITCH, GAIN }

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
    var pointer by mutableStateOf(Offset.Zero)
    var held by mutableStateOf(true)
        private set
    private val openedAt = SystemClock.uptimeMillis()
    private var releasedAt = 0L
    private val from = FloatArray(STEPS) { if (it < length) 0f else SAVED_LANE_DIM }
    private val startAt = LongArray(STEPS)

    fun dimAmount(step: Int, now: Long): Float {
        val target = if (step < length) 0f else SAVED_LANE_DIM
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

internal fun observeWheelOutline(wheel: TrackLengthPreview?, clock: State<Long>) =
    derivedStateOf(structuralEqualityPolicy()) { wheel?.outlineAlpha(clock.value) ?: 0f }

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

// Follow revisits the same labels. Build only exposed cells and never cache actions or hit state.
@Stable
private class StepDescriptions(
    private val laneLengths: LaneLengths,
    private val mutedChannels: ImmutableSet<Int>
) {
    private val labels = arrayOfNulls<String>(CHANNELS * STEPS)

    operator fun get(channel: Int, step: Int): String {
        val index = channel * STEPS + step
        return labels[index] ?: stepDescription(channel, step, channel in mutedChannels, step >= laneLengths[channel])
            .also { labels[index] = it }
    }
}

// PERF-19c uses the same Debug switch for the sampler and grid.
@Composable
internal fun staticGridHighlight(): Boolean {
    if (!BuildConfig.DEBUG) return false
    val activity = LocalActivity.current
    return remember(activity) { activity?.intent?.getBooleanExtra("dmach.staticGridHighlight", false) == true }
}

// One byte per lane. Volume, pad and arm changes leave the grid input equal.
@JvmInline
internal value class LaneLengths(
    private val packed: Long
) {
    operator fun get(channel: Int): Int = (packed ushr (8 * channel)).toInt() and 0xff

    companion object {
        fun from(tracks: List<TrackSettings>, steps: Steps): LaneLengths {
            var packed = 0L
            for (channel in 0 until CHANNELS) {
                val length = tracks[channel].effectiveLength(steps)
                packed = packed or (length.toLong() shl (8 * channel))
            }
            return LaneLengths(packed)
        }
    }
}

// Passive apply markers for optional work captures. A changed page forces an
// update on these nodes without requesting layout, drawing or semantics.
private class ApplyMarkerNode : Modifier.Node()

private data class ApplyMarker(
    val page: Int,
    val point: Checkpoint
) : ModifierNodeElement<ApplyMarkerNode>() {
    override fun create(): ApplyMarkerNode {
        FollowTrace.work?.checkpoint(point)
        return ApplyMarkerNode()
    }

    override fun update(node: ApplyMarkerNode) {
        FollowTrace.work?.checkpoint(point)
    }
}

// Prepend to the caller's padding so the two root markers surround the whole chain.
private fun Modifier.markRootStart(page: Int): Modifier {
    if (!BuildConfig.DEBUG || FollowTrace.work == null) return this
    return ApplyMarker(page, Checkpoint.ROOT_START).then(this)
}

private fun Modifier.markApply(page: Int, column: Int = -1): Modifier {
    if (!BuildConfig.DEBUG || FollowTrace.work == null) return this
    val point = when (column) {
        -1 -> Checkpoint.ROOT
        0 -> Checkpoint.FIRST
        PAGE_STEPS - 1 -> Checkpoint.LAST
        else -> return this
    }
    return then(ApplyMarker(page, point))
}

private class PageRememberMarker : RememberObserver {
    override fun onRemembered() {
        FollowTrace.work?.checkpoint(Checkpoint.REMEMBERED)
    }

    override fun onForgotten() = Unit

    override fun onAbandoned() = Unit
}

@Composable
internal fun StepSequencer(
    sequenceId: Int,
    covered: Boolean,
    sequence: PersistentList<Int>,
    sequenceLength: Steps,
    committedSteps: Steps,
    laneLengths: LaneLengths,
    staticHighlight: Boolean,
    page: Int,
    playhead: SequencerPlayhead?,
    controls: QuickPanel?,
    editor: StepEditorState,
    onSequenceChange: (PersistentList<Int>, Pair<Int, Int>) -> Unit,
    modifier: Modifier = Modifier,
    mutedChannels: ImmutableSet<Int> = persistentSetOf(),
    wheel: TrackLengthPreview? = null,
    expression: StepExpression = StepExpression(),
    keys: SequencerKeys? = null,
    keyboardTarget: ArmedStep? = null,
    clipboardReady: Boolean = false,
    onKeyboardTap: ((Int, Int, Boolean) -> Unit)? = null,
    onCopyStep: (Int, Int) -> Unit = { _, _ -> },
    onPasteStep: (Int, Int) -> Unit = { _, _ -> },
    onGainDrag: (Int, Int, Float, Boolean) -> Unit = { _, _, _, _ -> },
    onStepNoteChange: (Int, Int, Int) -> Unit = { _, _, _ -> },
    onArmStep: (Int, Int, Boolean) -> Unit = { _, _, _ -> }
) {
    val palette = LocalSequencerPalette.current
    if (BuildConfig.DEBUG) {
        if (FollowTrace.work != null) remember(page) { PageRememberMarker() }
        FollowTrace.active?.let { trace ->
            trace.mark(FollowTrace.Event.COMPOSE, page)
            SideEffect { trace.mark(FollowTrace.Event.COMMIT, page) }
        }
    }
    val diagnosticCompositionStart = if (StartupDiagnostics.enabled) android.os.SystemClock.uptimeMillis() else 0L
    if (StartupDiagnostics.enabled) {
        StartupDiagnostics.event("sequencer.compose.begin")
        SideEffect {
            val elapsed = android.os.SystemClock.uptimeMillis() - diagnosticCompositionStart
            StartupDiagnostics.event("sequencer.compose.commit elapsedMs=$elapsed")
        }
    }
    val firstDiagnosticDraw = remember { if (StartupDiagnostics.enabled) AtomicBoolean(false) else null }
    val currentExpression = rememberUpdatedState(expression)
    val cellPage = rememberUpdatedState(page)
    val descriptions = remember(laneLengths, mutedChannels) { StepDescriptions(laneLengths, mutedChannels) }
    val currentCallbacks = rememberUpdatedState(
        StepSequencerCallbacks(
            onSequenceChange,
            onKeyboardTap,
            onArmStep,
            onCopyStep,
            onPasteStep,
            onGainDrag,
            onStepNoteChange
        )
    )
    val density = LocalDensity.current
    val resources = LocalContext.current.resources
    val notePaint = remember(resources) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = resources.getFont(R.font.chakra_petch_medium)
        }
    }
    val rowGap = 2.dp.toPx()
    val editorGap = 1.dp.toPx()
    var size by remember { mutableStateOf(IntSize.Zero) }
    val steps = remember(sequenceId) { sequence.toIntArray() }
    val columns = remember(sequenceId) {
        Array(PAGE_STEPS) { mutableIntStateOf(0) }
    }
    // Both touch painting and accessibility operate on the latest local pattern.
    val toggleCell: (Pair<Int, Int>) -> Unit = remember(sequenceId) {
        var snapshot = sequence
        { cell: Pair<Int, Int> ->
            val (index, mask) = cell
            steps[index] = steps[index] xor mask
            snapshot = snapshot.set(index, steps[index])
            columns[index % PAGE_STEPS].intValue++
            currentCallbacks.value.onSequenceChange(snapshot, cell)
        }
    }
    if (editor.editingStep != null) StepEditEffects(editor)
    // Hit regions tile the grid. Only the artwork is inset and grouped.
    val stepSize = Size(size.width.toFloat() / PAGE_STEPS, size.height.toFloat() / CHANNELS)
    // Read the resize state from draw/semantics, never from layout or the step pointer coroutine.
    val visible = remember(stepSize, density, controls, keys) {
        visibleGridSize(stepSize, density.density, controls, keys)
    }
    // Retired semantics actions must not dispatch through a replacement grid's callbacks.
    // Page changes use cellPage directly so Follow can keep reusing all 128 cells.
    val editableSteps = minOf(sequenceLength.value, committedSteps.value)
    val actionsActive = remember(sequenceId, editableSteps, covered, visible, onKeyboardTap != null) {
        mutableStateOf(true)
    }
    DisposableEffect(actionsActive) {
        onDispose { actionsActive.value = false }
    }
    val keySize = minOf(stepSize.height - rowGap, stepSize.width * .84f).coerceAtLeast(0f)
    val radius = keySize / 2f
    val centers = remember(stepSize) {
        FloatArray(PAGE_STEPS) { column -> stepCenterX(column, stepSize.width) }
    }

    // Geometry changes only when the editor or layout changes, never with finger movement.
    val editGeometry = remember(editor.editingStep, stepSize, editorGap) {
        editor.editingStep?.let { (channel, step) ->
            val row = sequencerChannelOrder.indexOf(channel)
            val column = step % PAGE_STEPS
            val panel = Rect(
                Offset(column * stepSize.width, row * stepSize.height),
                stepSize
            )
            StepEditGeometry(
                panel,
                stepEditInfoBounds(panel, editorGap)
            )
        }
    }
    val currentEditGeometry = rememberUpdatedState(editGeometry)
    val confirmation = editor.confirmation.takeIf { clipboardReady }
    val editLabel = remember(editor.editingStep, editor.editingControl, expression, confirmation) {
        editor.editingStep?.let { (channel, step) ->
            fun pitchLabel(): String {
                if (channel < 6) {
                    val pitch = expression.drumPitchOffset(channel, step)
                    return if (pitch > 0) "P+$pitch" else "P$pitch"
                }
                val note = expression.note(channel, step)
                return if (note >= 0) "${noteNames[note % 12]}${note / 12 - 1}" else "—"
            }
            when (editor.editingControl) {
                StepEditControl.GAIN -> "${expression.velocity(channel, step)}%"
                StepEditControl.PITCH -> pitchLabel()
                null -> if (confirmation != null) {
                    "${pitchLabel()}  ${expression.velocity(channel, step)}%"
                } else {
                    "↕ Vol"
                }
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
    val wheelClock = produceState(0L, wheel) {
        if (wheel != null) {
            while (true) withFrameMillis { value = SystemClock.uptimeMillis() }
        }
    }
    val wheelOutline by remember(wheel) { observeWheelOutline(wheel, wheelClock) }

    Layout(
        modifier = modifier
            .markRootStart(page)
            .fillMaxSize()
            .background(palette.body)
            .onSizeChanged {
                size = it
                if (StartupDiagnostics.enabled) StartupDiagnostics.event("sequencer.size ${it.width}x${it.height}")
            }
            .clipToBounds()
            .pointerInput(sequenceId, size, page, sequenceLength, committedSteps, editor, density, covered) {
                if (covered) return@pointerInput
                handleStepGestures(
                    steps,
                    page,
                    Steps(editableSteps),
                    stepSize,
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
                        palette,
                        geometry,
                        notePaint,
                        editor.editingControl,
                        confirmation,
                        editLabel,
                        editPitchOffset
                    )
                }
                if (wheel != null && wheel.page == page && wheelOutline > 0f) {
                    val endpointRow = sequencerChannelOrder.indexOf(wheel.channel)
                    val x = centers[(wheel.length - 1) % PAGE_STEPS]
                    drawCircle(
                        palette.selection,
                        (radius - 1.dp.toPx()).coerceAtLeast(0f),
                        Offset(x, (endpointRow + .5f) * stepSize.height),
                        alpha = wheelOutline,
                        style = Stroke(2.dp.toPx())
                    )
                }
                if (firstDraw) {
                    StartupDiagnostics.event(
                        "sequencer.draw.end elapsedMs=${android.os.SystemClock.uptimeMillis() - drawStart}"
                    )
                }
            }
            .markApply(page),
        content = {
            if (BuildConfig.DEBUG) FollowTrace.active?.mark(FollowTrace.Event.COLUMNS, page)
            repeat(PAGE_STEPS) { column ->
                val step = page * PAGE_STEPS + column
                val activeChannels = remember(playhead, step, sequenceLength, staticHighlight) {
                    if (staticHighlight) playhead?.observeColumnChannels(step, sequenceLength.value) else null
                }
                val wheelDim = remember(wheel, step) {
                    wheel?.let { derivedStateOf(structuralEqualityPolicy()) { it.dimAmount(step, wheelClock.value) } }
                }
                val enabled = step < sequenceLength.value
                val hits = remember(steps, step, columns[column].intValue) {
                    // Never subscribe composition to panel or keyboard dimensions.
                    val timing = FollowTrace.work?.let {
                        when {
                            !covered -> it.masks
                            playhead == null -> it.focusMasks
                            else -> it.revealMasks
                        }.start()
                    }
                    var mask = 0
                    for (channel in 0 until CHANNELS) {
                        if (steps[sequenceIndex(channel, step)] and sequenceMask(channel) != 0) {
                            mask = mask or (1 shl channel)
                        }
                    }
                    timing?.end()
                    mask
                }
                val cellHits = rememberUpdatedState(hits)
                val x = centers[column] - (column * stepSize.width).toInt()
                Layout(
                    content = {
                        StepCells(
                            column,
                            cellPage,
                            cellHits,
                            editableSteps,
                            descriptions,
                            covered,
                            visible,
                            actionsActive,
                            currentCallbacks,
                            toggleCell
                        )
                    },
                    modifier = Modifier
                        .graphicsLayer()
                        .drawBehind {
                            if (keySize <= 0f) return@drawBehind
                            val grid = visible.value
                            if (column >= grid.width) {
                                FollowTrace.work?.coveredColumns?.hit()
                                return@drawBehind
                            }
                            val edit = editor.editingStep
                            val press = editor.pressed
                            val timing = FollowTrace.work?.let {
                                if (edit != null || press != null) it.editBase.start() else it.base.start()
                            }
                            val rows = grid.height
                            for (row in 0 until rows) {
                                val channel = sequencerChannelOrder[row]
                                val pressed = (edit?.second == step && edit.first == channel) ||
                                    (press?.second == step && press.first == channel) ||
                                    (keyboardTarget?.step == step && keyboardTarget.channel == channel)
                                val dim = when {
                                    !enabled -> 1f
                                    wheel?.channel == channel -> wheelDim?.value ?: 0f
                                    step >= laneLengths[channel] -> SAVED_LANE_DIM
                                    else -> 0f
                                }
                                val hit = enabled && hits and (1 shl channel) != 0
                                drawStepKey(
                                    palette,
                                    step,
                                    Offset(x, (row + .5f) * stepSize.height),
                                    keySize,
                                    pressed,
                                    if (hit) expression.velocity(channel, step) else -1,
                                    dim
                                )
                            }
                            timing?.end(rows)
                        }
                        .graphicsLayer()
                        .drawBehind {
                            val grid = visible.value
                            if (column >= grid.width) return@drawBehind
                            if (!enabled || playhead == null) return@drawBehind
                            val timing = FollowTrace.work?.lights?.start()
                            val mask = activeChannels?.value ?: 0
                            val lights = if (staticHighlight) 0L else playhead.flashes.column(step)
                            if (mask == 0 && lights == 0L) {
                                timing?.end(0)
                                return@drawBehind
                            }
                            var lit = 0
                            val rows = grid.height
                            for (row in 0 until rows) {
                                val channel = sequencerChannelOrder[row]
                                if (step >= laneLengths[channel]) continue
                                val glow = if (staticHighlight) {
                                    if (mask and (1 shl channel) != 0) 1f else 0f
                                } else {
                                    ((lights ushr (channel * 8)) and 255L) / 255f
                                }
                                if (glow == 0f) continue
                                if (timing != null) lit++
                                val center = Offset(x, (row + .5f) * stepSize.height)
                                drawCircle(palette.stepFlash, keySize * LED_RADIUS, center, alpha = glow)
                            }
                            timing?.end(lit)
                            if (timing != null && rows < CHANNELS && lit == 0) {
                                FollowTrace.work?.clippedWithoutLight?.hit()
                            }
                        }
                        .markApply(page, column)
                ) { lanes, limits ->
                    val timing = FollowTrace.work?.columnMeasure?.start()
                    val height = limits.maxHeight
                    val width = limits.maxWidth
                    val targets = lanes.mapIndexed { row, lane ->
                        val laneHeight = (row + 1) * height / CHANNELS - row * height / CHANNELS
                        lane.measure(Constraints.fixed(width, laneHeight))
                    }
                    timing?.end(targets.size)
                    layout(width, height) {
                        targets.forEachIndexed { row, target -> target.place(0, row * height / CHANNELS) }
                    }
                }
            }
            if (BuildConfig.DEBUG) FollowTrace.active?.mark(FollowTrace.Event.BUILT, page)
        }
    ) { columns, constraints ->
        if (BuildConfig.DEBUG) FollowTrace.active?.mark(FollowTrace.Event.MEASURE, page)
        val timing = FollowTrace.work?.gridMeasure?.start()
        // Integer layer bounds enclose the original fractional cell positions.
        val height = constraints.maxHeight
        val placeables = columns.mapIndexed { column, measurable ->
            val left = column * stepSize.width
            val width = ceil(left + stepSize.width).toInt() - left.toInt()
            measurable.measure(Constraints.fixed(width, height))
        }
        timing?.end(placeables.size)
        if (BuildConfig.DEBUG) FollowTrace.active?.mark(FollowTrace.Event.MEASURED, page)
        layout(constraints.maxWidth, height) {
            placeables.forEachIndexed { column, placeable ->
                placeable.place((column * stepSize.width).toInt(), 0)
            }
        }
    }
}

@Stable
internal class StepEditorState {
    var pressed by mutableStateOf<Pair<Int, Int>?>(null)
    var editingStep by mutableStateOf<Pair<Int, Int>?>(null)
    var originalNote by mutableIntStateOf(-1)
    var editingControl by mutableStateOf<StepEditControl?>(null)
    var confirmation by mutableStateOf<String?>(null)
    var panelTouched by mutableStateOf(false)
    var panelRelease by mutableIntStateOf(0)
}

// Keep the physical cells stable across pages. Semantics observes the current page
// and hit mask so labels and actions change without recomposing every Spacer.
@Composable
private fun StepCells(
    column: Int,
    page: State<Int>,
    hits: State<Int>,
    editableSteps: Int,
    descriptions: StepDescriptions,
    covered: Boolean,
    visible: State<IntSize>,
    actionsActive: State<Boolean>,
    currentCallbacks: State<StepSequencerCallbacks>,
    toggleCell: (Pair<Int, Int>) -> Unit
) {
    val cellTiming = FollowTrace.work?.cells?.start()
    repeat(CHANNELS) { row ->
        val channel = sequencerChannelOrder[row]
        // Dimmed hits are editable, including on muted or shortened lanes.
        Spacer(
            Modifier.semantics {
                val work = FollowTrace.work
                val entry = if (work != null) System.nanoTime() else 0L
                if (covered) return@semantics
                val grid = visible.value
                if (column >= grid.width || row >= grid.height) return@semantics
                val start = if (work != null) System.nanoTime() else 0L
                val step = page.value * PAGE_STEPS + column
                contentDescription = descriptions[channel, step]
                role = Role.Checkbox
                toggleableState = ToggleableState(hits.value and (1 shl channel) != 0)
                traversalIndex = (row * PAGE_STEPS + column).toFloat()
                if (step < editableSteps) {
                    onClick {
                        if (!actionsActive.value || page.value != step / PAGE_STEPS) return@onClick false
                        val exposed = visible.value
                        if (column >= exposed.width || row >= exposed.height) return@onClick false
                        val select = currentCallbacks.value.onKeyboardTap
                        if (channel >= 6 && select != null) {
                            select(channel, step, false)
                        } else {
                            toggleCell(sequenceIndex(channel, step) to sequenceMask(channel))
                        }
                        true
                    }
                } else {
                    disabled()
                }
                work?.recordSemantics(entry, start)
            }
        )
    }
    cellTiming?.end()
}

private data class StepSequencerCallbacks(
    val onSequenceChange: (PersistentList<Int>, Pair<Int, Int>) -> Unit,
    val onKeyboardTap: ((Int, Int, Boolean) -> Unit)?,
    val onArmStep: (Int, Int, Boolean) -> Unit,
    val onCopyStep: (Int, Int) -> Unit,
    val onPasteStep: (Int, Int) -> Unit,
    val onGainDrag: (Int, Int, Float, Boolean) -> Unit,
    val onStepNoteChange: (Int, Int, Int) -> Unit
)

@Composable
private fun StepEditEffects(editor: StepEditorState) {
    if (editor.confirmation != null) {
        LaunchedEffect(editor.editingStep, editor.confirmation) {
            delay(500L)
            editor.confirmation = null
        }
    }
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
            position.x < 0f ||
            position.y < 0 ||
            position.x >= size.width ||
            position.y >= size.height ||
            stepSize.width <= 0 ||
            stepSize.height <= 0
        ) {
            return null
        }
        val column = (position.x / stepSize.width).toInt()
        val row = (position.y / stepSize.height).toInt()
        val step = page * PAGE_STEPS + column
        if (column !in 0 until PAGE_STEPS || row !in 0 until CHANNELS || step >= sequenceLength.value) {
            return null
        }
        val channel = sequencerChannelOrder[row]
        return sequenceIndex(channel, step) to sequenceMask(channel)
    }

    var tapped: Pair<Int, Int>? = null
    var tappedAt = 0L
    awaitEachGesture {
        val down = awaitFirstDown()
        val previousTap = tapped
        tapped = null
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
            ?: (page * PAGE_STEPS + (down.position.x / stepSize.width).toInt())
        val wasChecked = steps[first.first] and first.second != 0
        val keyboardTap = channel >= 6 && callbacks.value.onKeyboardTap != null
        var pending = panel == null
        var editing = panel != null
        editor.panelTouched = editing
        if (!editing) {
            editor.editingStep = null
            editor.originalNote = -1
            editor.editingControl = null
            editor.confirmation = null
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
            editor.confirmation = if (wasChecked) "Copied" else "Pasted"
            axisTracker = StepEditAxisTracker(0, previousPosition, selectionSlop)
            if (!wasChecked) {
                // Paste applies expression to an existing hit. Commit only after the hold wins.
                toggleCell(first)
                callbacks.value.onPasteStep(channel, step)
            }
            callbacks.value.onArmStep(channel, step, wasChecked)
        }
        if (editing) callbacks.value.onCopyStep(channel, step)
        fun paint(cell: Pair<Int, Int>) {
            val (index, mask) = cell
            if ((steps[index] and mask != 0) == wasChecked) {
                toggleCell(cell)
            }
        }
        var lockLane = false
        fun beginPainting(position: Offset) {
            lockLane = lockPaintLane(position - down.position)
            pending = false
            previousPosition = down.position
            paint(first)
        }
        fun paintStroke(startPoint: Offset, endPoint: Offset) {
            val from = if (lockLane) startPoint.copy(y = down.position.y) else startPoint
            val to = if (lockLane) endPoint.copy(y = down.position.y) else endPoint
            if (!from.x.isFinite() || !from.y.isFinite() || !to.x.isFinite() || !to.y.isFinite()) return
            val dx = to.x - from.x
            val dy = to.y - from.y
            // Clip the segment to each column. Visit rows in travel order.
            val columns = if (dx < 0f) PAGE_STEPS - 1 downTo 0 else 0 until PAGE_STEPS
            for (column in columns) {
                val target = page * PAGE_STEPS + column
                if (target >= sequenceLength.value) continue
                val left = column * stepSize.width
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
        editor.pressed = channel to step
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
                            beginPainting(sample.position)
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
                        if (pending) {
                            if (keyboardTap) {
                                val interval = down.uptimeMillis - tappedAt
                                val erase = wasChecked &&
                                    first == previousTap &&
                                    interval >= viewConfiguration.doubleTapMinTimeMillis &&
                                    interval <= viewConfiguration.doubleTapTimeoutMillis
                                callbacks.value.onKeyboardTap?.invoke(channel, step, erase)
                                if (!erase && wasChecked) {
                                    tapped = first
                                    tappedAt = pointer.uptimeMillis
                                }
                            } else {
                                paint(first)
                            }
                        }
                        pointer.consume()
                        break
                    }
                    previousPosition = pointer.position
                    continue
                }
                pointer.consume()
                if (pending) beginPainting(pointer.position)
                if (editing) {
                    val previousAxis = axisTracker.axis
                    val movement = axisTracker.move(pointer.position)
                    if (axisTracker.axis != previousAxis) {
                        control = if (axisTracker.axis == 1) StepEditControl.PITCH else StepEditControl.GAIN
                        editor.editingControl = control
                        editor.confirmation = null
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
            editor.pressed = null
            editor.panelTouched = false
            if (editing) editor.panelRelease++
        }
    }
}

private const val LED_RADIUS = .14f

// Share a single observed value across cells. Only a change in exposed cell counts matters.
internal fun visibleGridSize(
    stepSize: Size,
    density: Float,
    controls: QuickPanel?,
    keys: SequencerKeys?
): State<IntSize> = derivedStateOf(structuralEqualityPolicy()) {
    // The handle already has a reserved slot outside the grid. Only its travel covers keys.
    val travel = (controls?.visible ?: 0f) - quickHandleGap.value
    val keyboard = (keys?.height ?: 0f) - 2f
    IntSize(
        exposedSteps(PAGE_STEPS, stepSize.width, travel * density),
        exposedSteps(CHANNELS, stepSize.height, keyboard * density)
    )
}

internal fun exposedSteps(count: Int, pitch: Float, covered: Float): Int {
    if (pitch <= 0f) return 0
    return (count - floor(covered.coerceAtLeast(0f) / pitch).toInt()).coerceAtLeast(0)
}

// Pull each group of four inward without shifting touch or accessibility bounds.
internal fun stepCenterX(column: Int, pitch: Float) = (column + .5f + (1.5f - column % 4) * .036f) * pitch

private fun DrawScope.drawStepKey(
    palette: SequencerPalette,
    step: Int,
    center: Offset,
    side: Float,
    pressed: Boolean,
    velocity: Int,
    dim: Float
) {
    val corner = CornerRadius(side * .14f)
    val face = Size(side, side)
    val topLeft = center - face.center
    val depth = side * .035f
    if (!pressed) {
        drawRoundRect(Color.Black, topLeft + Offset(-depth, depth), face, corner)
        drawRoundRect(palette.edge, topLeft + Offset(depth * .5f, -depth * .5f), face, corner)
    }
    val fill = if (pressed && !palette.lightMode) palette.depressed else palette.stepFace(step)
    drawRoundRect(fill, topLeft, face, corner)
    if (pressed && palette.lightMode) drawRoundRect(palette.edge, topLeft, face, corner, alpha = .3f)
    drawCircle(palette.stepLight(velocity), side * LED_RADIUS, center)
    if (dim > 0f) drawRoundRect(palette.body, topLeft, face, corner, alpha = dim * .75f)
}

private fun DrawScope.drawStepEditor(
    palette: SequencerPalette,
    geometry: StepEditGeometry,
    notePaint: android.graphics.Paint,
    editingControl: StepEditControl?,
    confirmation: String?,
    editLabel: String,
    editPitchOffset: String?
) {
    val info = geometry.info
    if (info.size.minDimension > 0f) {
        val faceSize = info.size.minDimension
        val corner = CornerRadius(faceSize * .14f)
        drawRoundRect(palette.panel, info.topLeft, info.size, corner)
        drawRoundRect(palette.selection, info.topLeft, info.size, corner, style = Stroke(1.dp.toPx()))
        notePaint.color = android.graphics.Color.WHITE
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
                null -> confirmation ?: "↔ Pitch"
            }
            drawLabel(caption, 12.dp.toPx(), info.center.y - faceSize * .15f, faceSize * .24f)
            val valueSize = if (editingControl == null) 12.dp else 19.dp
            drawLabel(
                editLabel,
                valueSize.toPx(),
                info.center.y + faceSize * .15f,
                faceSize * .32f
            )
        }
    }
}

internal fun lockPaintLane(start: Offset): Boolean = abs(start.x) >= 2f * abs(start.y)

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
    val info: Rect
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
