package atrapos.dmach.machine.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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

internal val liveStepGap = 1.dp

internal const val LIVE_VELOCITY_HINT = "<Velo>"
private const val LIVE_STEP_HOLD_MILLIS = 250L

@Composable
internal fun LiveStepStrip(
    channel: Int,
    state: ViewState,
    playhead: SequencerPlayhead,
    ratchetEnabled: Boolean,
    onRatchetHoldChange: (Boolean) -> Unit,
    onVelocityFeedback: (Int, String?) -> Unit,
    onAction: (Action) -> Unit,
    modifier: Modifier = Modifier
) {
    val expression = state.performance.expression
    val length = state.performance.tracks[channel].effectiveLength(state.steps)
    val mask = Patch.sequenceMask(channel)
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    val dispatch by rememberUpdatedState(onAction)
    val feedback by rememberUpdatedState(onVelocityFeedback)
    val holdRatchet by rememberUpdatedState(onRatchetHoldChange)
    val cursor by remember(playhead, channel, length) {
        derivedStateOf(structuralEqualityPolicy()) {
            val position = if (playhead.step >= 0) playhead.laneStep(channel) else -1
            if (position < minOf(length, Patch.PAGE_STEPS)) position else -1
        }
    }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(liveStepGap)) {
        repeat(Patch.PAGE_STEPS) { step ->
            val active by remember(playhead, channel, length, step) {
                derivedStateOf(structuralEqualityPolicy()) { cursor == step }
            }
            val enabled = step < length
            val checked = state.sequence[Patch.sequenceIndex(channel, step)] and mask != 0
            val base = stepFaceColor(enabled, checked, step, expression.velocity(channel, step), colors.onSurface)
            val note = if (channel >= 6) expression.note(channel, step) else -1
            val label = if (enabled && checked && (channel < 6 || note >= 0)) {
                stepLabel(expression, channel, step, note)
            } else {
                ""
            }
            val toggleStep = { dispatch(ToggleLiveStepAction(state.presetKey, channel, step)) }
            val occupied by rememberUpdatedState(checked)
            val velocity by rememberUpdatedState(expression.velocity(channel, step))
            val gesture = if (enabled) {
                Modifier.pointerInput(channel, step, state.presetKey, state.lfoSource, ratchetEnabled) {
                    awaitEachGesture {
                        // Claim touch before toggleable, which still handles keyboard and accessibility clicks.
                        val down = awaitFirstDown(pass = PointerEventPass.Initial)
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
                                    if (finger.uptimeMillis - down.uptimeMillis < LIVE_STEP_HOLD_MILLIS) toggleStep()
                                    break
                                }
                            }
                            true
                        }
                        if (finished == null && (ratchetEnabled || occupied)) {
                            var raw = velocity.toFloat()
                            var last = velocity
                            var previousX = down.position.x
                            var dragging = false
                            if (ratchetEnabled) holdRatchet(true) else feedback(step, LIVE_VELOCITY_HINT)
                            try {
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (finger.isConsumed) break
                                    if (!ratchetEnabled && occupied) {
                                        val dx = finger.position.x - previousX
                                        if (dragging || abs(dx) > viewConfiguration.touchSlop) {
                                            raw = (raw + dx / 1.dp.toPx()).coerceIn(0f, 100f)
                                            previousX = finger.position.x
                                            val next = raw.roundToInt()
                                            if (!dragging || next != last) feedback(step, "$next%")
                                            dragging = true
                                            if (next != last) {
                                                dispatch(
                                                    StepVelocityAction(channel, step, next, state.presetKey)
                                                )
                                                last = next
                                            }
                                        }
                                    }
                                    finger.consume()
                                } while (finger.pressed)
                            } finally {
                                if (ratchetEnabled) holdRatchet(false) else feedback(step, null)
                            }
                        }
                    }
                }
            } else {
                Modifier
            }
            Box(
                Modifier.weight(1f).fillMaxHeight().clip(shape).background(base).drawBehind {
                    val flash = if (enabled && active) playhead.glow else 0f
                    if (flash > 0f) {
                        val brightness = if (checked) STEP_FLASH_BRIGHTNESS else EMPTY_FLASH_BRIGHTNESS
                        drawRect(lerp(base, colors.onSurface, flash * brightness))
                    }
                }.then(gesture).toggleable(value = checked, enabled = enabled, role = Role.Checkbox) {
                    toggleStep()
                }.semantics {
                    val cell = stepDescription(channel, step, channel in state.mutedChannels, !enabled)
                    contentDescription = "$cell $label".trimEnd()
                }
            )
        }
    }
}
