package atrapos.dmach.machine.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import atrapos.dmach.R
import atrapos.dmach.core.DarkSmallText
import atrapos.dmach.data.Position
import atrapos.dmach.theme.AppTheme
import atrapos.dmach.util.toPx
import java.util.Locale

@Composable
fun ChaosPad(
    settingId: Int,
    position: Position?,
    horizontalText: String,
    verticalText: String,
    debug: Boolean,
    onPositionChange: (Position) -> Unit,
    modifier: Modifier = Modifier,
    voice: Int = -1,
    pad: Int = 0,
    tempo: Int = 120,
    bassGate: Float = .4f,
    circleScale: Float = 1f,
    axisTextScale: Float = 1f,
    readoutText: String? = null,
    textStyle: TextStyle? = null,
    bottomLabelPadding: Dp? = null,
    onTouchEnd: () -> Unit = {}
) {
    val focus = LocalFocusPalette.current
    val secondary = MaterialTheme.colorScheme.surfaceContainerHigh
    val shapeSmall = MaterialTheme.shapes.small
    val paddingSmall = AppTheme.dimens.paddingSmall
    val axisStyle = textStyle ?: MaterialTheme.typography.bodyLarge.let {
        it.copy(fontSize = it.fontSize * axisTextScale)
    }
    val precisionControl = voice in 0..5 && pad == 0
    var precisionActive by remember(settingId, precisionControl) { mutableStateOf(false) }

    var debugPosition by remember(settingId) { mutableStateOf(position) }

    LaunchedEffect(position) {
        position?.let {
            debugPosition = it
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                color = secondary,
                shape = shapeSmall
            )
    ) {
        Text(
            color = MaterialTheme.colorScheme.onSurface,
            style = axisStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            text = when {
                voice == 1 && pad == 1 -> "Texture"
                voice == 2 && pad == 1 -> "Hit 2"
                voice == 2 && pad == 3 -> "Filter End"
                voice == 4 && pad == 2 -> "Filter Q"
                else -> verticalText
            }.uppercase(),
            modifier = Modifier
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    layout(placeable.height, placeable.width) {
                        placeable.place(
                            x = -(placeable.width / 2 - placeable.height / 2),
                            y = -(placeable.height / 2 - placeable.width / 2)
                        )
                    }
                }
                .rotate(-90f)
                .align(Alignment.CenterStart)
        )
        Text(
            color = MaterialTheme.colorScheme.onSurface,
            style = axisStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            text = when {
                voice == 0 && pad == 2 -> "Sweep"
                voice == 1 && pad == 2 -> "Balance"
                voice == 2 && pad == 1 -> "Hit 1"
                voice == 2 && pad == 3 -> "Filter Start"
                voice == 4 && pad == 2 -> "Band-pass"
                voice == 5 && pad == 2 -> "Texture"
                voice == 6 && pad == 2 -> "Low-pass"
                else -> horizontalText
            }.uppercase(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = bottomLabelPadding ?: paddingSmall)
        )
        if (debug && voice < 0) {
            DarkSmallText(
                text = debugPosition?.let { String.format(Locale.US, "%.2f", it.y) }.orEmpty(),
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        layout(placeable.height, placeable.width) {
                            placeable.place(
                                x = -(placeable.width / 2 - placeable.height / 2),
                                y = -(placeable.height / 2 - placeable.width / 2)
                            )
                        }
                    }
                    .rotate(-90f)
                    .align(Alignment.TopStart)
                    .padding(end = 4.dp)
            )
            DarkSmallText(
                text = debugPosition?.let { String.format(Locale.US, "%.2f", it.x) }.orEmpty(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 4.dp)
            )
        }
        debugPosition?.let {
            Text(
                text = readoutText ?: padReadout(voice, pad, it, tempo, bassGate),
                color = focus?.accent ?: MaterialTheme.colorScheme.onSurfaceVariant,
                style = textStyle ?: if (readoutText == null) {
                    MaterialTheme.typography.bodySmall
                } else {
                    MaterialTheme.typography.labelSmall
                },
                fontSize = textStyle?.fontSize
                    ?: if (readoutText == null) 18.sp else MaterialTheme.typography.labelSmall.fontSize,
                maxLines = if (readoutText == null) 1 else 3,
                softWrap = false,
                modifier = Modifier.align(Alignment.TopStart).padding(paddingSmall)
                    .background(secondary)
            )
        }
        PadCircle(
            settingId = settingId,
            position = position,
            onPositionChange = {
                debugPosition = it
                onPositionChange(it)
            },
            onTouchEnd = onTouchEnd,
            precisionControl = precisionControl,
            onPrecisionChange = { precisionActive = it },
            circleScale = circleScale,
            modifier = Modifier.zIndex(2f)
        )
        if (precisionControl) {
            Text(
                text = stringResource(if (precisionActive) R.string.precision_active else R.string.hold_for_precision),
                color = if (precisionActive) {
                    focus?.selection ?: Color(0xFFFFA200)
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                modifier = Modifier.align(Alignment.TopEnd).padding(paddingSmall)
            )
        }
    }
}

@Composable
internal fun PadCircle(
    settingId: Int,
    position: Position?,
    onPositionChange: (Position) -> Unit,
    precisionControl: Boolean,
    onPrecisionChange: (Boolean) -> Unit,
    circleScale: Float,
    onTouchEnd: () -> Unit,
    modifier: Modifier = Modifier,
    crosshairs: Boolean = false
) {
    val currentOnPositionChange by rememberUpdatedState(onPositionChange)
    val currentOnTouchEnd by rememberUpdatedState(onTouchEnd)
    val currentOnPrecisionChange by rememberUpdatedState(onPrecisionChange)
    val surface = MaterialTheme.colorScheme.secondary
    val radius = AppTheme.dimens.circleRadius.toPx() * circleScale
    val strokeWidth = if (crosshairs) 2.dp.toPx() else AppTheme.dimens.paddingSmall.toPx()

    var size by remember { mutableStateOf(IntSize.Zero) }

    val stroke = remember(strokeWidth) { Stroke(width = strokeWidth) }
    val minX = remember(strokeWidth, radius) { strokeWidth / 2f + radius }
    val minY = remember(strokeWidth, radius) { strokeWidth / 2f + radius }
    val maxX = remember(minX, size.width) { size.width - minX }
    val maxY = remember(minY, size.height) { size.height - minY }
    // Convert the stored value [0.0-1.0] to pixels, including changes from preset loads.
    val storedPosition = position?.let {
        val newX = minX + it.x * (maxX - minX)
        val newY = minY + (1 - it.y) * (maxY - minY)
        Position(newX, newY)
    }
    var circlePosition by remember(settingId, maxX, maxY) { mutableStateOf(storedPosition) }
    LaunchedEffect(storedPosition) {
        // A null position acknowledges a local edit. Keep the marker under the finger.
        if (storedPosition != null) circlePosition = storedPosition
    }

    val circleOffset = remember(circlePosition) {
        circlePosition?.let {
            val newX = it.x.coerceAtLeast(minX).coerceAtMost(maxX)
            val newY = it.y
                .coerceAtLeast(minY)
                .coerceAtMost(maxY)
            Offset(newX, newY)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { size = it }
            .pointerInput(
                settingId,
                size,
                precisionControl
            ) {
                val precisionHoldTolerance = 4.dp.toPx()
                fun notifyPosition(x: Float, y: Float) {
                    // Convert pixels to a position value [0.0-1.0]
                    val posX = ((x - minX) / (maxX - minX)).coerceIn(0f, 1f)
                    val posY = 1 - ((y - minY) / (maxY - minY)).coerceIn(0f, 1f)
                    val markerX = minX + posX * (maxX - minX)
                    circlePosition = Position(markerX, minY + (1 - posY) * (maxY - minY))
                    currentOnPositionChange(Position(posX, posY))
                }

                fun onPointerDownOrMove(pointer: PointerInputChange) {
                    notifyPosition(pointer.position.x, pointer.position.y)
                }

                awaitEachGesture {
                    val firstPointer = awaitFirstDown()
                    if (firstPointer.changedToDown()) {
                        firstPointer.consume()
                    }
                    onPointerDownOrMove(firstPointer)

                    var owner = firstPointer
                    var previousPosition = owner.position
                    var precision = false
                    var eligible = precisionControl
                    var deadline = owner.uptimeMillis + 1000L
                    try {
                        while (true) {
                            val event = if (eligible && !precision) {
                                withTimeoutOrNull((deadline - SystemClock.uptimeMillis()).coerceAtLeast(1L)) {
                                    awaitPointerEvent()
                                }
                            } else {
                                awaitPointerEvent()
                            }
                            if (event == null) {
                                precision = true
                                currentOnPrecisionChange(true)
                                continue
                            }
                            val pointer = event.changes.firstOrNull {
                                it.id == owner.id && it.pressed && !it.isConsumed
                            }
                            if (pointer == null) {
                                owner = event.changes.firstOrNull { it.pressed && !it.isConsumed } ?: break
                                previousPosition = owner.position
                                precision = false
                                eligible = precisionControl
                                deadline = owner.uptimeMillis + 1000L
                                currentOnPrecisionChange(false)
                                onPointerDownOrMove(owner)
                                owner.consume()
                                continue
                            }
                            if ((pointer.position - owner.position).getDistance() > precisionHoldTolerance) {
                                eligible = false
                            }
                            if (pointer.positionChanged()) {
                                pointer.consume()
                                if (precision) {
                                    val delta = (pointer.position - previousPosition) / 3f
                                    val current = circlePosition
                                    if (current != null) notifyPosition(current.x + delta.x, current.y + delta.y)
                                } else {
                                    onPointerDownOrMove(pointer)
                                }
                            }
                            previousPosition = pointer.position
                        }
                    } finally {
                        if (precisionControl) currentOnPrecisionChange(false)
                        currentOnTouchEnd()
                    }
                }
            }
            .drawBehind {
                if (crosshairs) {
                    val tick = 1.8.dp.toPx()
                    val tickAlpha = .375f
                    val tickWidth = .5.dp.toPx().coerceAtLeast(1f)
                    for (i in 1..3) {
                        for (j in 1..3) {
                            val x = this.size.width * i / 4
                            val y = this.size.height * j / 4
                            drawLine(surface, Offset(x - tick, y), Offset(x + tick, y), tickWidth, alpha = tickAlpha)
                            drawLine(surface, Offset(x, y - tick), Offset(x, y + tick), tickWidth, alpha = tickAlpha)
                        }
                    }
                }
                circleOffset?.let { center ->
                    if (crosshairs) {
                        drawCircle(surface, 1.3.dp.toPx(), center)
                    }
                    drawCircle(
                        color = surface,
                        radius = radius,
                        style = stroke,
                        center = center,
                        alpha = 0.94f
                    )
                }
            }
    )
}
