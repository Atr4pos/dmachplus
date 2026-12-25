package atrapos.dmach.machine.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import atrapos.dmach.data.Patch
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.StepVelocityAction
import atrapos.dmach.machine.state.ToggleLiveStepAction
import atrapos.dmach.machine.state.ViewState
import kotlin.math.abs
import kotlin.math.roundToInt

private val liveStepGap = 2.dp

internal const val LIVE_VELOCITY_HINT = "<Velo>"
private const val LIVE_STEP_HOLD_MILLIS = 250L

// Each strip follows playback independently. Multiple fingers can hold the same page.
internal class LiveVelocityHold {
    private var start by mutableIntStateOf(-1)
    private var touches = 0

    fun begin(step: Int) {
        if (touches++ == 0) start = step / Patch.PAGE_STEPS * Patch.PAGE_STEPS
    }

    fun end() {
        if (--touches == 0) start = -1
    }

    fun displayedStart(current: State<Int>): Int = if (start >= 0) start else current.value
}

@Composable
internal fun LiveStepStrip(
    channel: Int,
    state: ViewState,
    playhead: SequencerPlayhead,
    pageStart: State<Int>,
    ratchetEnabled: Boolean,
    onRatchetHoldChange: (Boolean) -> Unit,
    onVelocityFeedback: (Int, String?) -> Unit,
    onAction: (Action) -> Unit,
    modifier: Modifier = Modifier
) {
    val expression = state.performance.expression
    val length = state.performance.tracks[channel].effectiveLength(state.steps)
    val mask = Patch.sequenceMask(channel)
    val palette = LocalSequencerPalette.current
    val shape = RoundedCornerShape(3.dp)
    val dispatch by rememberUpdatedState(onAction)
    val feedback by rememberUpdatedState(onVelocityFeedback)
    val holdRatchet by rememberUpdatedState(onRatchetHoldChange)
    val cursor by remember(playhead, channel, length) {
        derivedStateOf(structuralEqualityPolicy()) {
            val position = if (playhead.step >= 0) playhead.laneStep(channel) else -1
            if (position < length) position else -1
        }
    }
    val hold = remember(channel, length, state.presetKey, state.lfoSource, ratchetEnabled) { LiveVelocityHold() }
    val start = hold.displayedStart(pageStart)
    val displayedStart by rememberUpdatedState(start)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(liveStepGap)) {
        repeat(Patch.PAGE_STEPS) { column ->
            val step = start + column
            val active by remember(playhead, channel, length, step) {
                derivedStateOf(structuralEqualityPolicy()) { cursor == step }
            }
            val enabled = step < length
            val checked = state.sequence[Patch.sequenceIndex(channel, step)] and mask != 0
            val base = stepFaceColor(enabled, checked, column, expression.velocity(channel, step), palette)
            val note = if (channel >= 6) expression.note(channel, step) else -1
            val label = if (enabled && checked && (channel < 6 || note >= 0)) {
                stepLabel(expression, channel, step, note)
            } else {
                ""
            }
            val occupied by rememberUpdatedState(checked)
            val velocity by rememberUpdatedState(expression.velocity(channel, step))
            val gesture = if (column < length) {
                Modifier.pointerInput(channel, column, length, state.presetKey, state.lfoSource, ratchetEnabled) {
                    awaitEachGesture {
                        // Claim touch before toggleable, which still handles keyboard and accessibility clicks.
                        val down = awaitFirstDown(pass = PointerEventPass.Initial)
                        // Keep this gesture on the original step even if LIVE advances or wraps.
                        val target = displayedStart + column
                        if (target >= length) return@awaitEachGesture
                        val wasOccupied = occupied
                        val initialVelocity = velocity
                        down.consume()
                        val finished = withTimeoutOrNull(LIVE_STEP_HOLD_MILLIS) {
                            while (true) {
                                val finger = awaitPointerEvent(PointerEventPass.Initial).changes
                                    .firstOrNull { it.id == down.id } ?: break
                                if (finger.isConsumed ||
                                    (finger.position - down.position).getDistance() > viewConfiguration.touchSlop
                                ) {
                                    break
                                }
                                finger.consume()
                                if (!finger.pressed) {
                                    if (finger.uptimeMillis - down.uptimeMillis < LIVE_STEP_HOLD_MILLIS) {
                                        dispatch(ToggleLiveStepAction(state.presetKey, channel, target))
                                    }
                                    break
                                }
                            }
                            true
                        }
                        if (finished == null && (ratchetEnabled || wasOccupied)) {
                            var raw = initialVelocity.toFloat()
                            var last = initialVelocity
                            var previousX = down.position.x
                            var dragging = false
                            if (ratchetEnabled) holdRatchet(true) else hold.begin(target)
                            try {
                                if (!ratchetEnabled) feedback(target, LIVE_VELOCITY_HINT)
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (finger.isConsumed) break
                                    if (!ratchetEnabled) {
                                        val dx = finger.position.x - previousX
                                        if (dragging || abs(dx) > viewConfiguration.touchSlop) {
                                            raw = (raw + dx / 1.dp.toPx()).coerceIn(0f, 100f)
                                            previousX = finger.position.x
                                            val next = raw.roundToInt()
                                            if (!dragging || next != last) feedback(target, "$next%")
                                            dragging = true
                                            if (next != last) {
                                                dispatch(
                                                    StepVelocityAction(channel, target, next, state.presetKey)
                                                )
                                                last = next
                                            }
                                        }
                                    }
                                    finger.consume()
                                } while (finger.pressed)
                            } finally {
                                if (ratchetEnabled) {
                                    holdRatchet(false)
                                } else {
                                    hold.end()
                                    feedback(target, null)
                                }
                            }
                        }
                    }
                }
            } else {
                Modifier
            }
            Box(
                Modifier.weight(1f).fillMaxHeight().clip(shape).background(base).drawBehind {
                    if (enabled && active) {
                        val flash = playhead.glow
                        if (flash > 0f) {
                            val brightness = if (checked) STEP_FLASH_BRIGHTNESS else EMPTY_FLASH_BRIGHTNESS
                            drawRect(lerp(base, palette.stepFlash, flash * brightness))
                        }
                    }
                }.then(gesture).toggleable(value = checked, enabled = enabled, role = Role.Checkbox) {
                    dispatch(ToggleLiveStepAction(state.presetKey, channel, step))
                }.semantics {
                    val cell = stepDescription(channel, step, channel in state.mutedChannels, !enabled)
                    contentDescription = "$cell $label".trimEnd()
                }
            )
        }
    }
}
