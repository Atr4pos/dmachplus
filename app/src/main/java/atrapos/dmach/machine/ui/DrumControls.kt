package atrapos.dmach.machine.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atrapos.dmach.data.DrumAxes
import atrapos.dmach.data.Position
import atrapos.dmach.data.drumAxes
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.AssignDrumPadAction
import atrapos.dmach.machine.state.MoveDrumPadAction
import atrapos.dmach.machine.state.ViewState
import kotlin.math.abs

@Composable
internal fun DrumControls(
    state: ViewState,
    onAction: (Action) -> Unit,
    sizingWidth: Dp,
    modifier: Modifier = Modifier
) {
    val voice = state.selectedChannel
    val settings = state.voiceSettings.getOrNull(voice) ?: return
    val parameters = QuickParameters.drums[voice]
    val axes = state.performance.tracks[voice].drumAxes(settings) ?: return
    val x = parameters.firstOrNull { it.id == axes.x } ?: return
    val y = parameters.firstOrNull { it.id == axes.y } ?: return
    val position = Position(x.read(state, voice) ?: return, y.read(state, voice) ?: return)
    var expanded by remember { mutableStateOf(false) }
    fun assign(next: DrumAxes) {
        val custom = next.takeUnless { pair -> settings.any { it.hIndex == 0 && pair.x == 0 && it.vIndex == pair.y } }
        onAction(AssignDrumPadAction(voice, custom))
    }
    Row(modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
        if (!expanded) {
            val columns = (parameters.size + 1) / 2
            // Preserve the knob proportions and give the remaining width to the XY pad.
            val knobWidth = (sizingWidth - quickHandleWidth).coerceAtLeast(0.dp) * columns / (columns + 4)
            KnobArray(parameters, state, onAction, Modifier.width(knobWidth).fillMaxHeight())
        }
        QuickHandle(
            Modifier.width(quickHandleWidth).fillMaxHeight()
                .semantics { contentDescription = if (expanded) "Show drum knobs" else "Expand XY pad" }
                .clickable(role = Role.Button) { expanded = !expanded }
        )
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth().height(36.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                AxisMenu("X", x, y, parameters, { assign(axes.copy(x = it)) }, Modifier.weight(1f))
                SwapAxes { assign(DrumAxes(axes.y, axes.x)) }
                AxisMenu("Y", y, x, parameters, { assign(axes.copy(y = it)) }, Modifier.weight(1f))
            }
            key(axes, expanded) {
                DrumPad(position, x, y, expanded) { onAction(MoveDrumPadAction(voice, axes, it)) }
            }
        }
    }
}

@Composable
private fun KnobArray(
    parameters: List<QuickParameter>,
    state: ViewState,
    onAction: (Action) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalSequencerPalette.current
    val shape = MaterialTheme.shapes.medium
    val groups = remember(parameters) {
        parameters.chunked(if (parameters.size <= 6) 6 else 4)
    }
    val voice = state.selectedChannel
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val cellWidth = maxWidth / ((parameters.size + 1) / 2)
        val cellHeight = minOf(96.dp, maxHeight / 2)
        val diameter = focusKnobDiameter(cellWidth, cellHeight)
        Row(Modifier.fillMaxWidth().height(cellHeight * 2)) {
            for (group in groups) {
                val columns = (group.size + 1) / 2
                Box(Modifier.weight(columns.toFloat()).fillMaxHeight()) {
                    // Inset the frame only so the last pair keeps the same spacing as a full block.
                    Spacer(
                        Modifier.matchParentSize().padding(2.dp)
                            .background(palette.panel, shape).border(1.dp, palette.voiceOutline, shape)
                    )
                    Column(Modifier.fillMaxSize()) {
                        repeat(2) { row ->
                            Row(Modifier.fillMaxWidth().weight(1f)) {
                                for (column in 0 until columns) {
                                    val parameter = group.getOrNull(row * columns + column) ?: break
                                    FocusKnob(
                                        parameter.name,
                                        parameter.compact,
                                        parameter.read(state, voice) ?: parameter.default,
                                        diameter,
                                        reset = parameter.default,
                                        readout = parameter.scale::text,
                                        change = { onAction(parameter.edit(voice, it)) },
                                        modifier = Modifier.weight(1f).fillMaxHeight(),
                                        controlKey = parameter
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun focusKnobDiameter(cellWidth: Dp, cellHeight: Dp): Dp {
    val labelHeight = with(LocalDensity.current) { MaterialTheme.typography.bodyMedium.lineHeight.toDp() }
    return minOf(46.dp, cellWidth * .84f, cellHeight - minOf(labelHeight * 2, cellHeight * .5f) - 12.dp)
        .coerceAtLeast(1.dp)
}

@Composable
internal fun FocusKnob(
    name: String,
    label: String,
    value: Float,
    diameter: Dp,
    reset: Float,
    readout: (Float) -> String,
    change: (Float) -> Unit,
    modifier: Modifier = Modifier,
    controlKey: Any = name,
    intervals: Int = 0,
    enabled: Boolean = true
) {
    val palette = LocalSequencerPalette.current
    val currentValue by rememberUpdatedState(value)
    val currentChange by rememberUpdatedState(change)
    var drag by remember(controlKey) { mutableFloatStateOf(Float.NaN) }
    val active = !drag.isNaN()
    val shown = if (active) dialPosition(drag, intervals) else value
    val display = remember(readout, shown) { readout(shown) }
    val ink = when {
        !enabled -> palette.voiceLabel.copy(alpha = .4f)
        active -> palette.selection
        palette.lightMode -> palette.label
        else -> Color.White
    }
    val arcColor = if (active || !enabled) ink else palette.accent
    val sweep by rememberUpdatedState(shown.coerceIn(0f, 1f) * 300f)
    val gesture = Modifier.pointerInput(controlKey, intervals, enabled) {
        if (!enabled) return@pointerInput
        val travel = 120.dp.toPx()
        val turnDistance = 4.dp.toPx()
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            var horizontal = 0f
            var speed = 0f
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (finger.isConsumed) break
                    var delta = finger.position - finger.previousPosition
                    val starting = drag.isNaN()
                    if (starting) {
                        val offset = finger.position - down.position
                        val distance = offset.getDistance()
                        if (distance <= slop) {
                            if (!finger.pressed) break
                            continue
                        }
                        // Leave taps to the reset handler and apply only travel beyond touch slop.
                        delta = offset * (1f - slop / distance)
                        horizontal = if (abs(delta.x) > abs(delta.y)) 1f else 0f
                        drag = currentValue
                    }
                    finger.consume()
                    val x = abs(delta.x)
                    val y = abs(delta.y)
                    // Keep the current axis near diagonals. Blend into deliberate turns over a few dp.
                    if (maxOf(x, y) > minOf(x, y) * 1.3f) {
                        horizontal = (horizontal + (x - y) / turnDistance).coerceIn(0f, 1f)
                    }
                    val movement = delta.x * horizontal - delta.y * (1f - horizontal)
                    val elapsed = (finger.uptimeMillis - finger.previousUptimeMillis).coerceAtLeast(1L).toFloat()
                    val sample = abs(movement) / density / elapsed
                    speed = if (starting) sample else speed + (sample - speed) * elapsed / (24f + elapsed)
                    // Slow drags have one fifth of the usual sensitivity, with no motion after release.
                    val t = ((speed - .05f) / .4f).coerceIn(0f, 1f)
                    val gain = .2f + .8f * t * t * (3f - 2f * t)
                    val next = (drag + movement * gain / travel).coerceIn(0f, 1f)
                    if (next != drag) {
                        val previous = dialPosition(drag, intervals)
                        drag = next
                        val snapped = dialPosition(next, intervals)
                        if (snapped != previous) currentChange(snapped)
                    }
                    if (!finger.pressed) break
                }
            } finally {
                drag = Float.NaN
            }
        }
    }
    Column(
        modifier.semantics(mergeDescendants = true) {
            contentDescription = name
            stateDescription = display
            if (!enabled) {
                disabled()
                return@semantics
            }
            progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f, (intervals - 1).coerceAtLeast(0))
            setProgress {
                if (!it.isFinite()) return@setProgress false
                change(dialPosition(it, intervals))
                true
            }
        }.then(gesture).combinedClickable(
            enabled = enabled,
            interactionSource = null,
            indication = null,
            onClick = {},
            onDoubleClick = { change(reset) }
        ).padding(horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
    ) {
        FittedLabel(label, ink, Modifier.weight(1f, fill = false))
        Spacer(
            Modifier.size(diameter).drawWithCache {
                val r = size.minDimension * .31f
                val halo = Stroke(size.minDimension * .035f, cap = StrokeCap.Round)
                val inset = size.minDimension * .04f
                val origin = Offset(inset, inset)
                val bounds = Size(size.width - 2f * inset, size.height - 2f * inset)
                val highlight = lerp(palette.dialCap, palette.dialInk, .35f)
                val cap = Brush.radialGradient(
                    listOf(highlight, lerp(palette.dialCap, palette.dialInk, .16f), palette.dialCap),
                    Offset(size.width / 2f + r * .64f, size.height / 2f - r * .8f),
                    r * 2f
                )
                val shadowCenter = Offset(size.width / 2f - r * .12f, size.height / 2f + r * .19f)
                val shade = Brush.radialGradient(
                    listOf(Color.Black, Color.Black.copy(alpha = .7f), Color.Transparent),
                    shadowCenter,
                    r * 1.38f
                )
                val rim = Stroke(.7.dp.toPx())
                onDrawBehind {
                    drawCircle(shade, r * 1.4f, shadowCenter)
                    // The dial starts at seven o'clock and stops at five o'clock.
                    drawArc(palette.edge, 120f, 300f, false, origin, bounds, style = halo)
                    drawArc(arcColor, 120f, sweep, false, origin, bounds, style = halo)
                    drawCircle(cap, r)
                    drawCircle(palette.voiceLabel.copy(alpha = .38f), r, style = rim)
                    rotate(-150f + sweep) {
                        drawLine(
                            if (palette.lightMode) palette.dialInk else ink,
                            center - Offset(0f, r * .36f),
                            center - Offset(0f, r * .85f),
                            r * .16f,
                            StrokeCap.Round
                        )
                    }
                }
            }
        )
        FittedLabel(display, arcColor, Modifier.weight(1f, fill = false))
    }
}

@Composable
internal fun FittedLabel(text: String, color: Color, modifier: Modifier = Modifier) {
    BasicText(
        text,
        modifier = modifier,
        style = MaterialTheme.typography.bodyMedium.copy(color = color, textAlign = TextAlign.Center),
        maxLines = 1,
        softWrap = false,
        autoSize = TextAutoSize.StepBased(8.sp, 15.sp, .5.sp)
    )
}

@Composable
private fun AxisMenu(
    axis: String,
    current: QuickParameter,
    other: QuickParameter,
    parameters: List<QuickParameter>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalSequencerPalette.current
    var open by remember { mutableStateOf(false) }
    Box(modifier.fillMaxHeight()) {
        Row(
            Modifier.fillMaxSize().clip(MaterialTheme.shapes.small)
                .background(if (open) palette.voiceSelected else palette.voice)
                .clickable(role = Role.Button) { open = true }.padding(horizontal = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)
        ) {
            Icon(Icons.Filled.Menu, null, Modifier.size(14.dp), tint = palette.selection)
            FittedLabel("$axis: ${current.compact}", palette.label)
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.width(166.dp),
            shape = MaterialTheme.shapes.small,
            border = BorderStroke(1.dp, palette.voiceOutline),
            containerColor = palette.panel
        ) {
            parameters.forEach { parameter ->
                val active = parameter == current
                ParameterChoice(parameter.name, active, enabled = parameter != other) {
                    open = false
                    if (!active) onSelect(parameter.id)
                }
            }
        }
    }
}

@Composable
private fun SwapAxes(onClick: () -> Unit) {
    val palette = LocalSequencerPalette.current
    Canvas(
        Modifier.size(36.dp).clip(MaterialTheme.shapes.small).background(palette.voice)
            .semantics { contentDescription = "Swap X and Y" }.clickable(role = Role.Button, onClick = onClick)
    ) {
        val unit = size.width / 18f
        repeat(2) { side ->
            rotate(side * 180f) {
                val tip = Offset(unit * 14, unit * 7)
                drawLine(palette.selection, Offset(unit * 4, tip.y), tip, unit, StrokeCap.Round)
                drawLine(palette.selection, tip, tip - Offset(unit * 2.5f, unit * 2.5f), unit, StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun DrumPad(
    position: Position,
    x: QuickParameter,
    y: QuickParameter,
    expanded: Boolean,
    onMove: (Position) -> Unit
) {
    val palette = LocalSequencerPalette.current
    val shape = MaterialTheme.shapes.medium
    var precision by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxSize().clip(shape).background(palette.voice).border(1.dp, palette.voiceOutline, shape)
    ) {
        PadCircle(
            settingId = 0,
            position = position,
            onPositionChange = onMove,
            precisionControl = true,
            onPrecisionChange = { precision = it },
            circleScale = if (expanded) 1f else .75f,
            onTouchEnd = {}
        )
        if (expanded || precision) {
            Text(
                "${x.name}  ${x.scale.text(position.x)}    ${y.name}  ${y.scale.text(position.y)}",
                modifier = Modifier.align(Alignment.TopCenter).padding(5.dp),
                color = palette.accent,
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}
