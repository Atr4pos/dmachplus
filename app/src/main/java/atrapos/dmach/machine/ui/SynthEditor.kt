package atrapos.dmach.machine.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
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
import atrapos.dmach.data.Position
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

@Composable
internal fun SynthEditor(
    tabs: List<String>,
    page: Int,
    onPageChange: (Int) -> Unit,
    menuHeight: Dp,
    modifier: Modifier = Modifier,
    patchGeneration: Int = 0,
    content: @Composable (Int) -> Unit
) {
    val selected = if (page in tabs.indices) page else 0
    Column(
        modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        SynthButtons(tabs, selected, onPageChange, Modifier.height(menuHeight.coerceAtMost(28.dp)), gap = 1.dp)
        key(selected, patchGeneration) { content(selected) }
    }
}

@Composable
internal fun SynthLabel(text: String, color: Color, modifier: Modifier = Modifier) {
    BasicText(
        text,
        modifier,
        style = MaterialTheme.typography.labelSmall.copy(color = color, textAlign = TextAlign.Center),
        maxLines = 1,
        softWrap = false,
        autoSize = TextAutoSize.StepBased(8.sp, 12.sp, .5.sp)
    )
}

@Composable
internal fun SynthButtons(
    labels: List<String>,
    selected: Int,
    select: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    description: String = "",
    reset: (() -> Unit)? = null,
    gap: Dp = 2.dp
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
        labels.forEachIndexed { index, label ->
            TextButton(
                label,
                selected == index,
                { select(index) },
                Modifier.weight(1f).fillMaxHeight().semantics {
                    if (description.isNotEmpty()) contentDescription = "$description $label"
                },
                enabled = enabled,
                buttonGroup = index,
                onDoubleClick = reset
            ) { ink -> SynthLabel(label, ink) }
        }
    }
}

@Composable
internal fun SynthSection(
    title: String,
    modifier: Modifier = Modifier,
    buttonGroup: Int? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = LocalSequencerPalette.current
    val panel = if (buttonGroup != null && palette.lightMode) {
        lerp(palette.voice, palette.button(buttonGroup), if (palette.velocity.brightens) .07f else .24f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    Column(
        modifier.fillMaxHeight().background(panel).padding(3.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SynthLabel(title, MaterialTheme.colorScheme.secondary)
        content()
    }
}

@Composable
internal fun SynthSlider(
    name: String,
    label: String,
    value: Float,
    readout: String,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    reset: Float? = null,
    choices: ImmutableList<String> = persistentListOf(),
    morph: Boolean = false,
    intervals: Int = 0,
    bipolar: Boolean = false,
    waveform: (@Composable () -> Unit)? = null
) {
    Column(modifier.fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
        SynthLabel(if (waveform == null) readout else label, MaterialTheme.colorScheme.primary)
        VerticalParameter(
            value,
            name,
            onChange,
            Modifier.weight(1f).fillMaxWidth(),
            waveformMorph = morph,
            trackWidthScale = 1.1f,
            resetValue = reset,
            bipolar = bipolar,
            discreteSteps = if (intervals > 0) intervals + 1 else choices.size,
            discreteEndpoints = intervals > 0,
            choiceNames = choices
        )
        SynthLabel(if (waveform == null) label else readout, MaterialTheme.colorScheme.onSurface)
        waveform?.invoke()
    }
}

// Accumulate unsnapped finger travel so small moves can cross the next detent.
internal fun dialPosition(value: Float, intervals: Int): Float {
    val bounded = value.coerceIn(0f, 1f)
    return if (intervals > 0) (bounded * intervals).roundToInt().toFloat() / intervals else bounded
}

@Composable
internal fun SynthDial(
    name: String,
    label: String,
    value: Float,
    readout: String,
    reset: Float,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    bipolar: Boolean = false,
    intervals: Int = 0,
    enabled: Boolean = true,
    faceScale: Float = 1f
) {
    val palette = LocalSequencerPalette.current
    val current by rememberUpdatedState(dialPosition(value, intervals))
    val change by rememberUpdatedState(onChange)
    var dragging by remember(name) { mutableStateOf(false) }
    val ink = when {
        !enabled -> palette.voiceLabel.copy(alpha = .4f)
        dragging -> palette.selection
        else -> palette.voiceLabel
    }
    val accent = if (enabled && !dragging) palette.accent else ink
    val gesture = Modifier.pointerInput(name, intervals, enabled) {
        if (!enabled) return@pointerInput
        val travel = 120.dp.toPx()
        var raw = 0f
        var sent = 0f
        detectDragGestures(
            onDragStart = {
                dragging = true
                raw = current
                sent = raw
            },
            onDragEnd = { dragging = false },
            onDragCancel = { dragging = false }
        ) { finger, delta ->
            finger.consume()
            val motion = if (abs(delta.x) > abs(delta.y)) delta.x else -delta.y
            val elapsed = (finger.uptimeMillis - finger.previousUptimeMillis).coerceAtLeast(1)
            val speed = abs(motion) / density / elapsed
            val sensitivity = if (intervals in 1..8) 1f else (.2f + speed * 2f).coerceAtMost(1f)
            raw = (raw + motion * sensitivity / travel).coerceIn(0f, 1f)
            val next = dialPosition(raw, intervals)
            if (sent != next) {
                sent = next
                change(next)
            }
        }
    }.combinedClickable(
        enabled = enabled,
        interactionSource = null,
        indication = null,
        onClick = {},
        onDoubleClick = { change(reset) }
    )
    Column(
        modifier.fillMaxSize().semantics(mergeDescendants = true) {
            contentDescription = name
            stateDescription = if (enabled) readout else "Unavailable"
            if (enabled) {
                progressBarRangeInfo = ProgressBarRangeInfo(current, 0f..1f, (intervals - 1).coerceAtLeast(0))
                setProgress {
                    if (!it.isFinite()) return@setProgress false
                    val next = dialPosition(it, intervals)
                    if (next == current) return@setProgress false
                    change(next)
                    true
                }
            } else {
                disabled()
            }
        }.then(gesture),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SynthLabel(label, ink)
        Spacer(
            Modifier.weight(1f).fillMaxWidth().drawWithCache {
                val r = (size.minDimension * .48f).coerceIn(.1f, 36.dp.toPx()) * faceScale
                val center = Offset(size.width / 2f, size.height / 2f)
                val origin = center - Offset(r * .83f, r * .83f)
                val bounds = Size(r * 1.66f, r * 1.66f)
                val stroke = Stroke(r * .09f, cap = StrokeCap.Round)
                val cap = Brush.linearGradient(
                    listOf(lerp(palette.dialCap, palette.dialInk, .24f), palette.dialCap),
                    center - Offset(0f, r * .7f),
                    center + Offset(0f, r * .7f)
                )
                val divisions = if (intervals in 1..12) intervals else 12
                onDrawBehind {
                    val angle = current * 300f
                    for (i in 0..divisions) {
                        rotate(-150f + i * 300f / divisions) {
                            drawLine(
                                ink.copy(alpha = .5f),
                                center - Offset(0f, r * .93f),
                                center - Offset(0f, r),
                                r * .035f
                            )
                        }
                    }
                    drawArc(palette.edge, 120f, 300f, false, origin, bounds, style = stroke)
                    val zero = if (bipolar) 150f else 0f
                    if (enabled) drawArc(accent, 120f + zero, angle - zero, false, origin, bounds, style = stroke)
                    drawCircle(cap, r * .68f)
                    rotate(angle - 150f) {
                        val pointer = if (palette.lightMode && enabled) palette.dialInk else ink
                        drawLine(pointer, center - Offset(0f, r * .24f), center - Offset(0f, r * .63f), r * .09f)
                    }
                }
            }
        )
        SynthLabel(if (enabled) readout else "—", accent)
    }
}

@Composable
internal fun SynthFilterPad(
    cutoffId: Int,
    x: Float,
    y: Float,
    readout: String,
    modifier: Modifier = Modifier,
    edit: (Int, Float) -> Unit
) {
    ChaosPad(
        settingId = cutoffId,
        position = Position(x, y),
        horizontalText = "Cutoff",
        verticalText = "Q",
        debug = false,
        onPositionChange = {
            edit(cutoffId, it.x)
            edit(cutoffId + 1, it.y)
        },
        modifier = modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small),
        circleScale = .625f,
        textStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
        bottomLabelPadding = 4.dp,
        readoutText = readout
    )
}
