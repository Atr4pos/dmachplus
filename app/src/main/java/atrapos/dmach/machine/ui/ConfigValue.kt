package atrapos.dmach.machine.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atrapos.dmach.R
import atrapos.dmach.data.TempoHold
import atrapos.dmach.machine.state.DraftAction
import atrapos.dmach.machine.state.FinishTempoAction
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

// The dialog has its own pointer window. Keep its IDs distinct from the main screen's uptime IDs.
private val timingGestures = AtomicLong()
internal fun nextTimingGesture(): Long = timingGestures.decrementAndGet()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConfigValue(
    configId: Int,
    control: TimingControl,
    initial: Int,
    onAction: (DraftAction, Long?) -> Unit
) {
    val palette = LocalSequencerPalette.current
    val tempo = control == TimingControl.BPM
    val label = stringResource(if (tempo) R.string.tempo else control.label)
    var value by remember(configId) { mutableIntStateOf(initial) }
    var sliderGesture by remember(configId) { mutableStateOf<Long?>(null) }
    var entering by remember { mutableStateOf(false) }
    val display = if (tempo) "$value BPM" else "$value${control.suffix}"
    val finish: () -> Unit = { if (tempo) onAction(FinishTempoAction, null) }

    fun update(requested: Int, gesture: Long? = null) {
        val next = requested.coerceIn(control.min, control.max)
        if (next != value) {
            value = next
            onAction(control.edit(next), gesture)
        }
    }

    Column(
        Modifier.fillMaxWidth().background(palette.panel, RoundedCornerShape(7.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), color = palette.label, fontFamily = sequencerFont, fontSize = 14.sp)
            Text(
                display,
                Modifier.clickable(role = Role.Button) { entering = true }.padding(horizontal = 2.dp),
                color = palette.accent,
                fontFamily = sequencerFont,
                fontSize = 16.sp,
                lineHeight = 20.sp
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AdjustButton(label, tempo, increase = false, finish) { amount, gesture -> update(value - amount, gesture) }
            Slider(
                value = value.toFloat(),
                onValueChange = { update(it.roundToInt(), sliderGesture) },
                onValueChangeFinished = finish,
                valueRange = control.min.toFloat()..control.max.toFloat(),
                steps = control.max - control.min - 1,
                modifier = Modifier.weight(1f).height(42.dp)
                    .pointerInput(configId) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            sliderGesture = nextTimingGesture()
                            try {
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Final)
                                } while (event.changes.any { it.pressed })
                            } finally {
                                sliderGesture = null
                            }
                        }
                    }
                    .semantics {
                        contentDescription = label
                        stateDescription = display
                    },
                thumb = {
                    Box(Modifier.size(5.dp, 30.dp).background(palette.selection, RoundedCornerShape(2.dp)))
                },
                track = {
                    val track = Modifier.fillMaxWidth().height(28.dp).clip(RoundedCornerShape(4.dp))
                    Box(track.background(palette.body)) {
                        val fill = Modifier.fillMaxHeight().fillMaxWidth(control.position(value))
                        Box(fill.background(palette.depressed))
                    }
                }
            )
            AdjustButton(label, tempo, increase = true, finish) { amount, gesture -> update(value + amount, gesture) }
        }
    }
    if (entering) {
        NumberEntry(label, control.scale, control.position(value), onDismiss = { entering = false }) {
            update(control.value(it))
        }
    }
}

@Composable
private fun AdjustButton(
    label: String,
    tempo: Boolean,
    increase: Boolean,
    finish: () -> Unit,
    adjust: (Int, Long?) -> Unit
) {
    val palette = LocalSequencerPalette.current
    val shape = RoundedCornerShape(5.dp)
    val description = stringResource(if (increase) R.string.increase_setting else R.string.decrease_setting, label)
    val currentAdjust by rememberUpdatedState(adjust)
    val currentFinish by rememberUpdatedState(finish)
    var pressed by remember { mutableStateOf(false) }
    Box(
        Modifier.size(40.dp)
            .background(if (pressed) palette.depressed else palette.face, shape)
            .border(1.dp, palette.voiceOutline, shape)
            .semantics {
                role = Role.Button
                contentDescription = description
                onClick {
                    currentAdjust(1, null)
                    true
                }
            }
            .pointerInput(tempo, increase) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val gesture = nextTimingGesture()
                    val start = SystemClock.uptimeMillis()
                    var deadline = start + TempoHold.TAP_LIMIT_MS + 1
                    var applied = 1
                    pressed = true
                    try {
                        currentAdjust(1, gesture)
                        while (true) {
                            val wait = deadline - SystemClock.uptimeMillis()
                            val event = if (wait > 0) withTimeoutOrNull(wait) { awaitPointerEvent() } else null
                            if (event != null) {
                                val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (
                                    !finger.pressed ||
                                    finger.isConsumed ||
                                    finger.position.x !in 0f..size.width.toFloat() ||
                                    finger.position.y !in 0f..size.height.toFloat()
                                ) {
                                    break
                                }
                                continue
                            }
                            val now = SystemClock.uptimeMillis()
                            val total = TempoHold.change(now - start, tempo)
                            if (total > applied) {
                                // Limit catch-up after a delayed frame.
                                currentAdjust((total - applied).coerceAtMost(3), gesture)
                                applied = total
                            }
                            deadline = now + 16L
                        }
                    } finally {
                        pressed = false
                        currentFinish()
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Text(if (increase) "+" else "−", color = palette.label, fontFamily = sequencerFont, fontSize = 20.sp)
    }
}
