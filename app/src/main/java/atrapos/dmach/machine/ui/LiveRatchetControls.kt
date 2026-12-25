package atrapos.dmach.machine.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import atrapos.dmach.data.PresetKey
import kotlin.math.roundToInt

// IDs 0 through 5 are stored in existing presets.
internal val ratchetDivisions = listOf(
    6 to "1/4", 7 to "1/4T", 0 to "1/8", 8 to "1/8T", 1 to "1/16",
    2 to "1/16T", 3 to "1/32", 4 to "1/32T", 5 to "1/64", 9 to "1/64T"
)
private const val SEND_MENU_HOLD_MILLIS = 800L
private val ratchetToRandomGap = 4.dp

@Composable
internal fun LiveRatchetControls(
    voice: Int,
    armed: Boolean,
    randomHeld: Boolean,
    latched: Boolean,
    onLatch: () -> Unit,
    randomArmed: Boolean,
    onRandomChange: (Boolean) -> Unit,
    playhead: SequencerPlayhead,
    onArmedChange: (Boolean) -> Unit,
    ratchetWidth: Dp,
    randomWidth: Dp,
    modifier: Modifier = Modifier
) {
    val name = ChannelName.entries[voice].name
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        val configuration = LocalViewConfiguration.current
        CompositionLocalProvider(
            LocalViewConfiguration provides remember(configuration) {
                object : ViewConfiguration by configuration {
                    override val longPressTimeoutMillis = 500L
                }
            }
        ) {
            LiveLaneSwitch(
                "RACH",
                "$name Ratchet",
                armed,
                onArmedChange,
                Modifier.width(ratchetWidth),
                latched,
                onLatch
            ) {
                playhead.ratchetGlow[voice].floatValue * .55f
            }
        }
        Spacer(Modifier.width(ratchetToRandomGap))
        LiveLaneSwitch(
            "RND",
            "$name Random",
            randomArmed,
            onRandomChange,
            Modifier.width(randomWidth),
            temporary = randomHeld
        ) { 0f }
    }
}

@Composable
internal fun LiveDivisionKnob(
    voice: Int,
    rate: Int,
    meter: LiveKnobMeterState,
    presetKey: PresetKey,
    onRate: (Int, Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val name = ChannelName.entries[voice].name
    val position = ratchetDivisions.indexOfFirst { it.first == rate }
    val label = ratchetDivisions[position].second
    val currentPosition by rememberUpdatedState(position)
    val changeRate by rememberUpdatedState<(Int) -> Unit> { next ->
        meter.level = next.toFloat() / ratchetDivisions.lastIndex
        onRate(voice, ratchetDivisions[next].first)
    }
    LiveLabeledKnob(
        label,
        position.toFloat() / ratchetDivisions.lastIndex,
        modifier
            .semantics {
                contentDescription = "$name Ratchet rate"
                stateDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(
                    position.toFloat(),
                    0f..ratchetDivisions.lastIndex.toFloat(),
                    ratchetDivisions.size - 2
                )
                setProgress { requested ->
                    if (!requested.isFinite()) return@setProgress false
                    val next = requested.roundToInt().coerceIn(ratchetDivisions.indices)
                    if (next == position) return@setProgress false
                    changeRate(next)
                    true
                }
            }
            .pointerInput(voice, presetKey) {
                val distancePerPosition = mixerKnobDragRange.toPx() / ratchetDivisions.lastIndex
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    var previous = currentPosition
                    meter.start(previous.toFloat() / ratchetDivisions.lastIndex)
                    var dragPosition = previous.toFloat()
                    do {
                        val event = awaitPointerEvent()
                        val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                        val distance = finger.position.x - finger.previousPosition.x
                        dragPosition = (dragPosition + distance / distancePerPosition)
                            .coerceIn(0f, ratchetDivisions.lastIndex.toFloat())
                        val next = dragPosition.roundToInt()
                        if (next != previous) {
                            changeRate(next)
                            previous = next
                        }
                        finger.consume()
                    } while (finger.pressed)
                }
            }
    )
}

@Composable
internal fun LiveLabeledKnob(
    label: String,
    value: Float,
    modifier: Modifier = Modifier,
    knobColor: Color = MaterialTheme.colorScheme.onSurface,
    fitValue: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        MixerKnobFace(
            value,
            knobColor,
            colors.surface,
            Modifier.weight(1f).width(20.2.dp)
        )
        BasicText(
            label,
            modifier = Modifier.height(with(LocalDensity.current) { 11.sp.toDp() }),
            style = LocalTextStyle.current.copy(
                color = colors.onSurface,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 11.sp
            ),
            autoSize = TextAutoSize.StepBased(if (fitValue) 1.sp else 5.sp, 10.sp, .25.sp),
            softWrap = false,
            maxLines = 1
        )
    }
}

@Composable
internal fun LiveSendKnob(
    label: String,
    bypassed: Boolean,
    meter: LiveKnobMeterState,
    voice: Int,
    presetKey: PresetKey,
    value: Float,
    onChange: (Float) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentValue by rememberUpdatedState(value)
    val change by rememberUpdatedState<(Float) -> Unit> { next ->
        meter.level = next
        onChange(next)
    }
    val open by rememberUpdatedState(onOpen)
    LiveLabeledKnob(
        if (bypassed) "$label off" else label,
        value,
        modifier.semantics {
            contentDescription = "${ChannelName.entries[voice].name} $label send"
            progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f)
            stateDescription = "${(value * 100).roundToInt()}%" + if (bypassed) ", bypassed" else ""
            setProgress {
                if (!it.isFinite()) return@setProgress false
                val next = it.coerceIn(0f, 1f)
                if (next == value) return@setProgress false
                change(next)
                true
            }
            onLongClick(label = "Open effect settings") {
                open()
                true
            }
        }.pointerInput(voice, presetKey) {
            val travel = mixerKnobDragRange.toPx()
            val holdSlop = 2.dp.toPx()
            awaitEachGesture {
                val down = awaitFirstDown()
                // Compose can deliver near misses from outside a small touch target.
                val insideColumn = down.position.x >= 0f && down.position.x < size.width
                val insideRow = down.position.y >= 0f && down.position.y < size.height
                if (!insideColumn || !insideRow) return@awaitEachGesture
                down.consume()
                meter.start(currentValue)
                var dragStart: PointerInputChange? = null
                val finished = withTimeoutOrNull(SEND_MENU_HOLD_MILLIS) {
                    while (true) {
                        val finger = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (finger.isConsumed) break
                        // The up event can carry the entire drag.
                        if ((finger.position - down.position).getDistance() > holdSlop) {
                            dragStart = finger
                            break
                        }
                        if (!finger.pressed) break
                        finger.consume()
                    }
                    true
                }
                if (finished == null) {
                    open()
                    return@awaitEachGesture
                }
                var finger = dragStart ?: return@awaitEachGesture
                var previous = currentValue
                var previousX = down.position.x
                while (!finger.isConsumed) {
                    val next = (previous + (finger.position.x - previousX) / travel).coerceIn(0f, 1f)
                    if (next != previous) change(next)
                    previous = next
                    previousX = finger.position.x
                    finger.consume()
                    if (!finger.pressed) break
                    finger = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                }
            }
        },
        fitValue = bypassed
    )
}

@Composable
private fun LiveLaneSwitch(
    label: String,
    description: String,
    armed: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    latched: Boolean = false,
    onLatch: (() -> Unit)? = null,
    temporary: Boolean = false,
    glow: () -> Float
) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    Box(
        modifier.fillMaxHeight().clip(shape)
            .drawBehind {
                val face = if (latched) {
                    Color(0xFFD54C43)
                } else if (armed) {
                    colors.primary
                } else {
                    colors.surfaceContainerHigh
                }
                drawRect(lerp(face, colors.onSurface, glow()))
            }
            .border(if (temporary) 2.dp else 1.dp, if (temporary) colors.primary else colors.outline, shape)
            .then(
                if (onLatch == null) {
                    Modifier.toggleable(armed, role = Role.Switch, onValueChange = onChange)
                } else {
                    Modifier.combinedClickable(
                        role = Role.Switch,
                        onLongClickLabel = "Latch ratchet",
                        onLongClick = onLatch,
                        onClick = { onChange(!armed) }
                    ).semantics {
                        stateDescription = when {
                            latched -> "Latched"
                            armed -> "On"
                            else -> "Off"
                        }
                    }
                }
            )
            .semantics { contentDescription = description }
            .padding(2.dp),
        contentAlignment = Alignment.Center
    ) {
        LiveSwitchLabel(label, armed)
    }
}

@Composable
internal fun LiveSwitchLabel(label: String, armed: Boolean, ink: Color? = null) {
    val colors = MaterialTheme.colorScheme
    BasicText(
        label,
        style = LocalTextStyle.current.copy(
            color = ink ?: if (armed) colors.onPrimary else colors.onSurface,
            fontWeight = if (armed) FontWeight.Bold else FontWeight.Normal,
            lineHeight = 1.em
        ),
        autoSize = TextAutoSize.StepBased(minFontSize = 1.sp, maxFontSize = 10.sp, stepSize = .25.sp),
        softWrap = false,
        maxLines = 1
    )
}
