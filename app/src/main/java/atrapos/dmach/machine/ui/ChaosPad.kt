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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.input.pointer.PointerId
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
import atrapos.dmach.data.BassPitch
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
    quantizeBassPitch: Boolean = false,
    bassFirstNote: Int = 0,
    voice: Int = -1,
    pad: Int = 0,
    tempo: Int = 120,
    bassGate: Float = .4f,
    circleScale: Float = 1f,
    axisTextScale: Float = 1f,
    readoutText: String? = null,
    textStyle: TextStyle? = null,
    bottomLabelPadding: Dp? = null,
    onTouchEnd: () -> Unit = {},
    onTouchesChange: ((List<Position?>) -> Unit)? = null
) {
    require(!quantizeBassPitch || onTouchesChange != null)
    val secondary = MaterialTheme.colorScheme.surfaceContainerHigh
    val shapeSmall = MaterialTheme.shapes.small
    val paddingSmall = AppTheme.dimens.paddingSmall
    val axisStyle = textStyle ?: MaterialTheme.typography.bodyLarge.let {
        it.copy(fontSize = it.fontSize * axisTextScale)
    }
    val guideInset = AppTheme.dimens.circleRadius.toPx() + paddingSmall.toPx() / 2f
    val guideColor = MaterialTheme.colorScheme.onSurfaceVariant
    val textBackdrop = if (quantizeBassPitch) Modifier.background(secondary) else Modifier
    val textLayer = if (quantizeBassPitch) Modifier.zIndex(1f) else Modifier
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
            .drawBehind {
                if (quantizeBassPitch && size.width > 2 * guideInset && size.height > 2 * guideInset) {
                    val geometry = BassPitch.PadGeometry(size.width, bassFirstNote)
                    val guideTop = guideInset
                    val guideBottom = size.height - guideInset
                    for (lowerNote in bassFirstNote until bassFirstNote + 37) {
                        val octave = (lowerNote + 1) % 12 == 0
                        val x = geometry.boundaryX(lowerNote)
                        drawLine(
                            color = guideColor.copy(alpha = if (octave) .42f else .22f),
                            start = Offset(x, guideTop),
                            end = Offset(x, guideBottom),
                            strokeWidth = (if (octave) 1.75.dp else 1.dp).toPx()
                        )
                    }
                    // Begin at the first visible C.
                    val firstC = (bassFirstNote + 11) / 12 * 12
                    for (note in firstC..bassFirstNote + 37 step 12) {
                        drawCircle(
                            color = guideColor.copy(alpha = .22f),
                            radius = 2.5.dp.toPx(),
                            center = Offset(geometry.xFor(note), size.height / 2)
                        )
                    }
                }
            }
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
                .then(textLayer)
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
                .then(textBackdrop)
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
                .then(textLayer)
                .align(Alignment.BottomCenter)
                .padding(bottom = bottomLabelPadding ?: paddingSmall)
                .then(textBackdrop)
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
                text = readoutText ?: if (quantizeBassPitch) {
                    "Pitch: ${BassPitch.noteName(BassPitch.index(it.x))}"
                } else {
                    padReadout(voice, pad, it, tempo, bassGate)
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = textStyle ?: if (readoutText == null) {
                    MaterialTheme.typography.bodySmall
                } else {
                    MaterialTheme.typography.labelSmall
                },
                fontSize = textStyle?.fontSize
                    ?: if (readoutText == null) 18.sp else MaterialTheme.typography.labelSmall.fontSize,
                maxLines = if (readoutText == null) 1 else 3,
                softWrap = false,
                modifier = Modifier.then(textLayer).align(Alignment.TopStart).padding(paddingSmall)
                    .background(secondary)
            )
        }
        Circle(
            settingId = settingId,
            position = position,
            onPositionChange = {
                debugPosition = it
                onPositionChange(it)
            },
            quantizeBassPitch = quantizeBassPitch,
            bassFirstNote = bassFirstNote,
            onTouchEnd = onTouchEnd,
            onTouchesChange = onTouchesChange?.let { callback ->
                { touches ->
                    touches.lastOrNull { it != null }?.let { debugPosition = it }
                    callback(touches)
                }
            },
            precisionControl = precisionControl,
            onPrecisionChange = { precisionActive = it },
            circleScale = circleScale,
            modifier = Modifier.zIndex(2f)
        )
        if (precisionControl) {
            Text(
                text = stringResource(if (precisionActive) R.string.precision_active else R.string.hold_for_precision),
                color = if (precisionActive) Color(0xFFFFA200) else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                modifier = Modifier.align(Alignment.TopEnd).padding(paddingSmall)
            )
        }
    }
}

@Composable
private fun Circle(
    settingId: Int,
    position: Position?,
    onPositionChange: (Position) -> Unit,
    quantizeBassPitch: Boolean,
    bassFirstNote: Int,
    precisionControl: Boolean,
    onPrecisionChange: (Boolean) -> Unit,
    circleScale: Float,
    onTouchEnd: () -> Unit,
    onTouchesChange: ((List<Position?>) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val currentOnPositionChange by rememberUpdatedState(onPositionChange)
    val currentOnTouchEnd by rememberUpdatedState(onTouchEnd)
    val currentOnTouchesChange by rememberUpdatedState(onTouchesChange)
    val currentOnPrecisionChange by rememberUpdatedState(onPrecisionChange)
    DisposableEffect(settingId, quantizeBassPitch) {
        onDispose { if (quantizeBassPitch) currentOnTouchEnd() }
    }

    val surface = MaterialTheme.colorScheme.secondary
    val radius = AppTheme.dimens.circleRadius.toPx() * circleScale
    val strokeWidth = AppTheme.dimens.paddingSmall.toPx()

    var size by remember { mutableStateOf(IntSize.Zero) }

    val stroke = remember(strokeWidth) { Stroke(width = strokeWidth) }
    val minX = remember(strokeWidth, radius) { strokeWidth / 2f + radius }
    val minY = remember(strokeWidth, radius) { strokeWidth / 2f + radius }
    val maxX = remember(minX, size.width) { size.width - minX }
    val maxY = remember(minY, size.height) { size.height - minY }
    val pitchGeometry = remember(quantizeBassPitch, size.width, bassFirstNote) {
        if (quantizeBassPitch) BassPitch.PadGeometry(size.width.toFloat(), bassFirstNote) else null
    }

    val currentPitchGeometry by rememberUpdatedState(pitchGeometry)

    // Convert the stored value [0.0-1.0] to pixels, including changes from preset loads.
    val storedPosition = position?.let {
        val newX = pitchGeometry?.xFor(BassPitch.index(it.x)) ?: (minX + it.x * (maxX - minX))
        val newY = minY + (1 - it.y) * (maxY - minY)
        Position(newX, newY)
    }
    var circlePosition by remember(settingId, maxX, maxY) { mutableStateOf(storedPosition) }
    var touchPositions by remember(settingId, maxX, maxY) { mutableStateOf<List<Position?>>(emptyList()) }
    LaunchedEffect(storedPosition) {
        // A null position acknowledges a local edit. Keep the marker under the finger.
        if (storedPosition != null) circlePosition = storedPosition
    }

    val circleOffset = remember(circlePosition) {
        circlePosition?.let {
            val newX = it.x
                .coerceAtLeast(if (quantizeBassPitch) 0f else minX)
                .coerceAtMost(if (quantizeBassPitch) size.width.toFloat() else maxX)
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
                quantizeBassPitch,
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
                    if (quantizeBassPitch) {
                        val fingers = arrayOfNulls<PointerId>(4)
                        val positions = arrayOfNulls<Position>(4)
                        val touchGeometry = arrayOfNulls<BassPitch.PadGeometry>(4)
                        fun publish() {
                            touchPositions = positions.toList()
                            currentOnTouchesChange?.invoke(touchPositions)
                        }
                        fun update(slot: Int, pointer: PointerInputChange): Boolean {
                            // Keep held frets and slides in the tuning they had on contact.
                            val previous = positions[slot]
                            if (previous == null) touchGeometry[slot] = currentPitchGeometry
                            val note = touchGeometry[slot]?.noteAt(pointer.position.x) ?: 0
                            val pitch = note.toFloat() / BassPitch.D4_INDEX
                            val height = (1 - (pointer.position.y - minY) / (maxY - minY)).coerceIn(0f, 1f)
                            pointer.consume()
                            if (previous != null && previous.x == pitch && previous.y == height) return false
                            positions[slot] = Position(pitch, height)
                            return true
                        }
                        fingers[0] = firstPointer.id
                        update(0, firstPointer)
                        try {
                            publish()
                            while (true) {
                                val event = awaitPointerEvent()
                                var released = false
                                for (slot in fingers.indices) {
                                    val id = fingers[slot] ?: continue
                                    if (event.changes.none { it.id == id && it.pressed && !it.isConsumed }) {
                                        fingers[slot] = null
                                        positions[slot] = null
                                        released = true
                                    }
                                }
                                // Publish releases before reusing a slot for a new finger.
                                if (released) publish()
                                var changed = false
                                for (pointer in event.changes) {
                                    if (!pointer.pressed || pointer.isConsumed) continue
                                    var slot = fingers.indexOf(pointer.id)
                                    val needsSlot = slot < 0
                                    if (needsSlot) {
                                        slot = fingers.indexOf(null)
                                        if (slot >= 0) fingers[slot] = pointer.id
                                    }
                                    if (slot >= 0 && (needsSlot || pointer.positionChanged())) {
                                        if (update(slot, pointer)) changed = true
                                    }
                                }
                                if (changed) publish()
                                if (event.changes.none { it.pressed }) break
                            }
                        } finally {
                            touchPositions = emptyList()
                            // A normal lift already published the vacated slots. Cancellation may not have.
                            if (positions.any { it != null }) currentOnTouchesChange?.invoke(emptyList())
                            currentOnTouchEnd()
                        }
                        return@awaitEachGesture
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
                fun drawMarker(center: Offset) {
                    drawCircle(
                        color = surface,
                        radius = radius,
                        style = stroke,
                        center = center,
                        alpha = 0.94f
                    )
                }
                if (touchPositions.any { it != null }) {
                    touchPositions.forEach { position ->
                        position?.let {
                            drawMarker(
                                Offset(
                                    pitchGeometry?.xFor(BassPitch.index(it.x)) ?: 0f,
                                    minY + (1 - it.y) * (maxY - minY)
                                )
                            )
                        }
                    }
                } else {
                    circleOffset?.let { drawMarker(it) }
                }
            }
    )
}
