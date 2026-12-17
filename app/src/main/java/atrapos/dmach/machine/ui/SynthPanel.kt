package atrapos.dmach.machine.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.dropUnlessResumed
import atrapos.dmach.data.BassControls
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Performance
import atrapos.dmach.data.Position
import atrapos.dmach.data.Synth
import atrapos.dmach.data.SynthControls
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.SynthNotesAction
import atrapos.dmach.machine.state.SynthParameterAction
import atrapos.dmach.theme.AppTheme
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList

private val switchChoices = persistentListOf("Off", "On")

@Composable
fun SynthPanel(
    performance: Performance,
    onAction: (Action) -> Unit,
    modifier: Modifier = Modifier,
    tempo: Int = 120,
    steps: Int = 16,
    menuHeight: Dp = 36.dp,
    page: Int = 0,
    onPageChange: (Int) -> Unit = {}
) {
    val synth = performance.synth
    val spacing = AppTheme.dimens.paddingSmall
    val menuTextStyle = MaterialTheme.typography.labelMedium
    Column(
        modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.small)
            .padding(bottom = if (page in listOf(1, 2, 4, 5, 6, 7)) 0.dp else spacing)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing / 4),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf(
                "MIXER" to 1,
                "ADSR" to 5,
                "FLT1" to 6,
                "FLT2" to 7,
                "OSC1+2" to 2,
                "OSC3+AMP" to 4
            ).forEach { (label, i) ->
                TextButton(
                    text = label,
                    selected = page == i,
                    onClick = { onPageChange(i) },
                    modifier = Modifier.weight(1f).height(menuHeight),
                    textStyle = menuTextStyle,
                    textAlign = TextAlign.Center
                )
            }
        }
        when (page) {
            0 -> SynthKeyboard(synth, onAction, Modifier.weight(1f))
            1 -> SynthFaders(
                remember {
                    persistentListOf(
                        "OSC 1" to persistentListOf(3, 0, 1, 6),
                        "OSC 2" to persistentListOf(14, 11, 12, 17),
                        "OSC 3" to persistentListOf(25, 22, 23, 28)
                    )
                },
                synth,
                onAction,
                Modifier.weight(1f)
            )
            2 -> SynthFaders(
                remember {
                    persistentListOf(
                        "OSC 1" to persistentListOf(2, 4),
                        "OSC 2 · Source: OSC 1" to persistentListOf(13, 15, 18, 19, 20)
                    )
                },
                synth,
                onAction,
                Modifier.weight(1f)
            )
            5 -> SynthFaders(
                remember {
                    persistentListOf(
                        "AMP" to (SynthControls.AMP until SynthControls.AMP + 4).toPersistentList(),
                        "FILTER" to (SynthControls.ENVELOPE until SynthControls.ENVELOPE + 4).toPersistentList()
                    )
                },
                synth,
                onAction,
                Modifier.weight(1f),
                tempo = tempo,
                steps = steps
            )
            6 -> SynthFilters(synth, onAction, Modifier.weight(1f))
            7 -> SynthMultimodeFilter(synth, onAction, Modifier.weight(1f))
            4 -> SynthFaders(
                remember {
                    persistentListOf(
                        "OSC 3" to persistentListOf(24, 26, 29, 30, 32, 31),
                        "OUTPUT" to persistentListOf(SynthControls.GLIDE, SynthControls.GAIN)
                    )
                },
                synth,
                onAction,
                Modifier.weight(1f),
                tempo = tempo,
                steps = steps
            )
        }
    }
}

@Composable
private fun RetroFilterOnePad(synth: Synth, onAction: (Action) -> Unit, modifier: Modifier = Modifier) {
    val cutoff = SynthControls.FILTER
    val resonance = cutoff + 1
    val position = Position(synth.values[cutoff], synth.values[resonance])
    ChaosPad(
        settingId = cutoff,
        position = position,
        horizontalText = "Cutoff",
        verticalText = "Q",
        debug = false,
        onPositionChange = {
            onAction(SynthParameterAction(cutoff, it.x))
            onAction(SynthParameterAction(resonance, it.y))
        },
        modifier = modifier,
        circleScale = .625f,
        axisTextScale = .75f,
        textStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
        bottomLabelPadding = with(LocalDensity.current) { 10.toDp() }.coerceAtLeast(4.dp),
        readoutText = "Filter 1\nCutoff: ${synthDisplay(cutoff, position.x)}\nQ: ${synthDisplay(resonance, position.y)}"
    )
}

@Composable
private fun SynthFilters(synth: Synth, onAction: (Action) -> Unit, modifier: Modifier = Modifier) {
    val spacing = AppTheme.dimens.paddingSmall
    val labelStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp)
    val faderWidth = with(LocalDensity.current) { 80.toDp() + 4.dp * 1.1f }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val (headerHeight, valueHeight, footerHeight) = parameterFaderSpacing(maxHeight, compactFooter = true)
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
            repeat(1) { filter ->
                val cutoff = SynthControls.FILTER + filter * 3
                val envelope = cutoff + 2
                Column(
                    Modifier.width(faderWidth).fillMaxHeight()
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Spacer(Modifier.height(headerHeight))
                    Box(
                        Modifier.fillMaxWidth().height(valueHeight),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        Text(
                            synthDisplay(
                                SynthControls.FILTER1_SATURATION,
                                synth.values[SynthControls.FILTER1_SATURATION]
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            style = labelStyle,
                            textAlign = TextAlign.Center
                        )
                    }
                    VerticalParameter(
                        value = synth.values[SynthControls.FILTER1_SATURATION],
                        label = "Filter saturation threshold",
                        onChange = { onAction(SynthParameterAction(SynthControls.FILTER1_SATURATION, it)) },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        trackWidthScale = 1.1f,
                        resetValue = SynthControls.parameters[SynthControls.FILTER1_SATURATION].default
                    )
                    Box(
                        Modifier.fillMaxWidth().height(footerHeight)
                            .padding(start = 2.dp, end = 2.dp, bottom = 12.dp),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        Text(
                            "SAT",
                            color = MaterialTheme.colorScheme.onSurface,
                            style = labelStyle,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                RetroFilterOnePad(synth, onAction, Modifier.weight(1f))
                Column(
                    Modifier.width(faderWidth).fillMaxHeight()
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Spacer(Modifier.height(headerHeight))
                    Box(
                        Modifier.fillMaxWidth().height(valueHeight),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        Text(
                            synthDisplay(SynthControls.FILTER_ROUTING, synth.values[SynthControls.FILTER_ROUTING]),
                            color = MaterialTheme.colorScheme.onSurface,
                            style = labelStyle,
                            textAlign = TextAlign.Center
                        )
                    }
                    VerticalParameter(
                        value = SynthControls.filterRouting(synth.values[SynthControls.FILTER_ROUTING]),
                        label = "Filter routing",
                        onChange = { onAction(SynthParameterAction(SynthControls.FILTER_ROUTING, it)) },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        trackWidthScale = 1.1f,
                        resetValue = .5f,
                        discreteSteps = 3,
                        discreteEndpoints = true
                    )
                    Box(
                        Modifier.fillMaxWidth().height(footerHeight)
                            .padding(start = 2.dp, end = 2.dp, bottom = 12.dp),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        Text(
                            "ROUTE",
                            color = MaterialTheme.colorScheme.onSurface,
                            style = labelStyle,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                Column(
                    Modifier.width(faderWidth).fillMaxHeight()
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Spacer(Modifier.height(headerHeight))
                    Box(
                        Modifier.fillMaxWidth().height(valueHeight),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        Text(
                            synthDisplay(envelope, synth.values[envelope]),
                            color = MaterialTheme.colorScheme.onSurface,
                            style = labelStyle,
                            textAlign = TextAlign.Center
                        )
                    }
                    VerticalParameter(
                        value = synth.values[envelope],
                        label = "Env ${filter + 1}",
                        onChange = { onAction(SynthParameterAction(envelope, it)) },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        trackWidthScale = 1.1f,
                        resetValue = .5f
                    )
                    Box(
                        Modifier.fillMaxWidth().height(footerHeight)
                            .padding(start = 2.dp, end = 2.dp, bottom = 12.dp),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        Text(
                            "ENV MOD",
                            color = MaterialTheme.colorScheme.onSurface,
                            style = labelStyle,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SynthMultimodeFilter(synth: Synth, onAction: (Action) -> Unit, modifier: Modifier = Modifier) {
    val spacing = AppTheme.dimens.paddingSmall
    val cutoff = SynthControls.FILTER + 3
    Row(modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
        SynthFaders(
            remember {
                persistentListOf("FLT2" to persistentListOf(SynthControls.FILTER2_TYPE, SynthControls.FILTER2_DRIVE))
            },
            synth,
            onAction,
            Modifier.weight(.5f),
            showGroupHeaders = false
        )
        ChaosPad(
            settingId = cutoff,
            position = Position(synth.values[cutoff], synth.values[cutoff + 1]),
            horizontalText = "Cutoff",
            verticalText = "Resonance",
            debug = false,
            onPositionChange = {
                onAction(SynthParameterAction(cutoff, it.x))
                onAction(SynthParameterAction(cutoff + 1, it.y))
            },
            modifier = Modifier.weight(3f),
            circleScale = .625f,
            textStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            bottomLabelPadding = with(LocalDensity.current) { 10.toDp() }.coerceAtLeast(4.dp),
            readoutText = "Cutoff: ${synthDisplay(cutoff, synth.values[cutoff])}" +
                "\nResonance: ${synthDisplay(cutoff + 1, synth.values[cutoff + 1])}"
        )
        SynthFaders(
            remember {
                persistentListOf("FLT2" to persistentListOf(cutoff + 2, SynthControls.FILTER2_TRACK))
            },
            synth,
            onAction,
            Modifier.weight(.5f),
            showGroupHeaders = false
        )
    }
}

@Composable
private fun SynthFaders(
    groups: ImmutableList<Pair<String, ImmutableList<Int>>>,
    synth: Synth,
    onAction: (Action) -> Unit,
    modifier: Modifier = Modifier,
    tempo: Int = 120,
    steps: Int = 16,
    showGroupHeaders: Boolean = true
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val spacing = AppTheme.dimens.paddingSmall
        val separatorWidth = 1.dp
        val oscillatorHeaderGap = 1.dp
        val labelStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp)
        val oscillatorStyle = labelStyle
        val (headerHeight, valueHeight, footerHeight) = parameterFaderSpacing(maxHeight)
        val columnColor = MaterialTheme.colorScheme.surfaceContainerHigh
        val count = groups.sumOf { it.second.size }
        val separators = separatorWidth * (groups.size - 1)
        val columnWidth = ((maxWidth - separators) / count).coerceAtLeast(if (showGroupHeaders) 52.dp else 0.dp)
        val labels = remember(groups) {
            groups.flatMap { it.second }.associateWith { index ->
                val label = SynthControls.parameters[index].label
                if (label == "Wavefold") "FOLD" else label.uppercase()
            }
        }
        val footerWidths = remember(groups, columnWidth) {
            labels.mapNotNull { (index, label) ->
                val control = SynthControls.parameters[index]
                if (control.kind == "wave" || control.kind == "source") {
                    null
                } else {
                    label to (columnWidth - 4.dp)
                }
            }.toPersistentList()
        }
        val compactFooterHeight = parameterFooterHeight(footerWidths)
        Row(
            Modifier.fillMaxSize().background(columnColor)
                .horizontalScroll(rememberScrollState())
        ) {
            groups.forEachIndexed { groupIndex, (label, indices) ->
                if (groupIndex > 0) {
                    Box(
                        Modifier.width(separatorWidth).fillMaxHeight()
                            .background(Color.Black)
                    )
                }
                val oscillatorGroup = label.startsWith("OSC ")
                Box(Modifier.width(columnWidth * indices.size).fillMaxHeight()) {
                    Column(Modifier.fillMaxSize()) {
                        Spacer(Modifier.height(headerHeight))
                        Row(Modifier.weight(1f)) {
                            indices.forEach { index ->
                                val control = SynthControls.parameters[index]
                                Column(
                                    Modifier.width(columnWidth).fillMaxHeight(),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Box(
                                        Modifier.fillMaxWidth().height(valueHeight),
                                        contentAlignment = Alignment.BottomCenter
                                    ) {
                                        if (control.kind != "wave" && control.kind != "source") {
                                            Text(
                                                synthDisplay(index, synth.values[index], tempo, steps),
                                                color = MaterialTheme.colorScheme.onSurface,
                                                style = labelStyle
                                            )
                                        }
                                    }
                                    if (control.kind == "source") {
                                        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                                            val buttonSize = minOf(
                                                44.dp,
                                                (maxWidth - spacing * 2f).coerceAtLeast(0.dp),
                                                (maxHeight - 2.dp).coerceAtLeast(0.dp) / 2f
                                            )
                                            Column(
                                                Modifier.align(Alignment.Center),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally
                                            ) {
                                                repeat(2) { source ->
                                                    val sourceSelected = (synth.values[index] >= .5f) == (source == 1)
                                                    val buttonColor = if (sourceSelected) {
                                                        MaterialTheme.colorScheme.secondary
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurface
                                                    }
                                                    val textColor = if (sourceSelected) {
                                                        MaterialTheme.colorScheme.onSecondary
                                                    } else {
                                                        MaterialTheme.colorScheme.surface
                                                    }
                                                    val rimColor = MaterialTheme.colorScheme.surface
                                                    Box(
                                                        Modifier.size(buttonSize).clip(CircleShape)
                                                            .drawBehind {
                                                                val rimStroke = .75.dp.toPx()
                                                                val radius = (size.minDimension / 2f - rimStroke / 2f)
                                                                    .coerceAtLeast(0f)
                                                                drawCircle(buttonColor, radius)
                                                                drawCircle(rimColor, radius, style = Stroke(rimStroke))
                                                                drawCircle(
                                                                    rimColor,
                                                                    (radius - 1.8.dp.toPx()).coerceAtLeast(0f),
                                                                    style = Stroke(rimStroke)
                                                                )
                                                            }
                                                            .semantics {
                                                                contentDescription =
                                                                    "OSC${source + 1} modulation source"
                                                                selected = sourceSelected
                                                            }
                                                            .clickable(
                                                                role = Role.RadioButton,
                                                                onClick = dropUnlessResumed {
                                                                    onAction(
                                                                        SynthParameterAction(
                                                                            index,
                                                                            source.toFloat()
                                                                        )
                                                                    )
                                                                }
                                                            ),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Text(
                                                            text = "OSC${source + 1}",
                                                            color = textColor,
                                                            style = labelStyle,
                                                            maxLines = 1
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        val discreteSteps = if (control.kind == "filterType") {
                                            BassControls.filterTypes.size
                                        } else {
                                            0
                                        }
                                        val value = synth.values[index]
                                        val sliderValue = if (discreteSteps == 0) {
                                            value
                                        } else {
                                            val choice = (value * discreteSteps).toInt().coerceIn(0, discreteSteps - 1)
                                            (choice + .5f) / discreteSteps
                                        }
                                        VerticalParameter(
                                            sliderValue,
                                            "$label ${control.label}",
                                            {
                                                val value = if (control.kind == "switch") {
                                                    if (it >= .5f) 1f else 0f
                                                } else {
                                                    it
                                                }
                                                onAction(SynthParameterAction(index, value))
                                            },
                                            Modifier.weight(1f).fillMaxWidth(),
                                            waveformMorph = control.kind == "wave",
                                            trackWidthScale = 1.1f,
                                            resetValue = when {
                                                control.kind == "note" -> .5f
                                                !showGroupHeaders -> control.default
                                                else -> null
                                            },
                                            discreteSteps = discreteSteps,
                                            choiceNames = when (control.kind) {
                                                "filterType" -> BassControls.filterTypes
                                                "switch" -> switchChoices
                                                else -> persistentListOf()
                                            }
                                        )
                                    }
                                    if (control.kind == "wave") {
                                        Column(
                                            Modifier.fillMaxWidth().height(footerHeight)
                                                .padding(bottom = 4.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Top
                                        ) {
                                            Text(
                                                synthDisplay(index, synth.values[index], tempo, steps),
                                                textAlign = TextAlign.Center,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                style = labelStyle,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(Modifier.height(.5.dp))
                                            MorphWaveform(synth.values[index], synth.values[index + 4])
                                        }
                                    } else {
                                        Box(
                                            Modifier.fillMaxWidth()
                                                .height(compactFooterHeight)
                                                .padding(
                                                    start = 2.dp,
                                                    end = 2.dp,
                                                    bottom = 12.dp
                                                ),
                                            contentAlignment = Alignment.BottomCenter
                                        ) {
                                            Text(
                                                labels.getValue(index),
                                                textAlign = TextAlign.Center,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                style = labelStyle,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (showGroupHeaders) {
                        Text(
                            label,
                            Modifier.fillMaxWidth().align(Alignment.TopCenter)
                                .padding(top = if (oscillatorGroup) oscillatorHeaderGap else 0.dp),
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurface,
                            style = if (oscillatorGroup) oscillatorStyle else labelStyle
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MorphWaveform(value: Float, pulseWidth: Float) {
    val color = MaterialTheme.colorScheme.onSurface
    val path = remember { Path() }
    val waveformWidth = 48.dp
    val waveformHeight = 16.dp
    Canvas(Modifier.width(waveformWidth).height(waveformHeight)) {
        val strokeWidth = 1.dp.toPx()
        val strokeInset = strokeWidth / 2f
        val position = value.coerceIn(0f, 1f) * 3f
        val wave = position.toInt().coerceAtMost(2)
        val blend = position - wave
        fun sample(kind: Int, phase: Float): Float = when (kind) {
            0 -> sin(2f * Math.PI.toFloat() * phase)
            1 -> 1f - 4f * abs(phase - .5f)
            2 -> phase * 2f - 1f
            else -> if (phase < .05f + .9f * pulseWidth) 1f else -1f
        }
        path.reset()
        repeat(97) { point ->
            val phase = point / 96f
            val a = sample(wave, phase)
            val amplitude = a + (sample(wave + 1, phase) - a) * blend
            val x = strokeInset + phase * (size.width - strokeWidth)
            val y = size.height / 2f - amplitude * (size.height / 2f - strokeInset)
            if (point == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(width = strokeWidth))
    }
}

@Composable
internal fun parameterFaderSpacing(availableHeight: Dp, compactFooter: Boolean = false): Triple<Dp, Dp, Dp> {
    val labelStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp)
    val textMeasurer = rememberTextMeasurer()
    val headerHeight = with(LocalDensity.current) {
        textMeasurer.measure("OUTPUT", labelStyle).size.height.toDp()
    }
    val valueHeight = headerHeight + AppTheme.dimens.paddingSmall
    if (compactFooter) {
        return Triple(headerHeight, valueHeight, headerHeight + 12.dp)
    }
    val footerHeight = maxOf(40.dp, headerHeight + .5.dp + 16.dp)
    val bottomGap = with(LocalDensity.current) { 10.toDp() }.coerceAtLeast(4.dp)
    // Grow travel by 10% where label space permits, keeping two-line labels and waveforms clear.
    val extraTravel = (availableHeight - headerHeight - valueHeight - footerHeight - 16.dp)
        .coerceAtLeast(0.dp) * .1f
    val minimumFooter = maxOf(headerHeight * 2 + bottomGap, headerHeight + .5.dp + 16.dp + 4.dp)
    return Triple(headerHeight, valueHeight, (footerHeight - extraTravel).coerceAtLeast(minimumFooter))
}

@Composable
internal fun parameterFooterHeight(labels: ImmutableList<Pair<String, Dp>>): Dp {
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp)
    // Reserve only the tallest label in the row, plus the shared bottom edge clearance.
    val height = labels.maxOfOrNull { (label, width) ->
        textMeasurer.measure(
            label,
            style,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            constraints = Constraints(maxWidth = with(density) { width.roundToPx().coerceAtLeast(1) })
        ).size.height
    } ?: 0
    return with(density) { height.toDp() } + 12.dp
}

@Composable
internal fun VerticalParameter(
    value: Float,
    label: String,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    waveformMorph: Boolean = false,
    trackWidthScale: Float = 1f,
    resetValue: Float? = null,
    discreteSteps: Int = 0,
    discreteEndpoints: Boolean = false,
    choiceNames: ImmutableList<String> = persistentListOf()
) {
    val currentOnChange by rememberUpdatedState(onChange)
    val currentValue by rememberUpdatedState(value)
    val color = MaterialTheme.colorScheme.secondary
    val track = MaterialTheme.colorScheme.onSurfaceVariant
    val onAccent = MaterialTheme.colorScheme.onSecondary
    val onTrack = MaterialTheme.colorScheme.onSurface
    val trackWidthDp = (if (waveformMorph || discreteSteps > 0) 16.dp else 4.dp) * trackWidthScale
    // Include the rounded cap/endpoint thumb so the visible slider clears both labels by 4dp.
    val trackInset = maxOf(trackWidthDp / 2, if (waveformMorph) 0.dp else 7.dp) + 4.dp
    var waveformPressValue by remember { mutableStateOf<Float?>(null) }
    var waveformDragValue by remember { mutableStateOf<Float?>(null) }
    Canvas(
        modifier.semantics {
            contentDescription = label
            val last = choiceNames.lastIndex
            val position = if (last > 0) {
                val index = (value * choiceNames.size).toInt().coerceIn(0, last)
                stateDescription = choiceNames[index]
                index.toFloat()
            } else {
                value
            }
            progressBarRangeInfo = ProgressBarRangeInfo(
                position,
                0f..last.coerceAtLeast(1).toFloat(),
                steps = (maxOf(discreteSteps, choiceNames.size) - 2).coerceAtLeast(0)
            )
            setProgress { requested ->
                if (!requested.isFinite()) return@setProgress false
                val next = when {
                    last > 0 -> requested.roundToInt().coerceIn(0, last).toFloat()
                    discreteEndpoints -> {
                        val intervals = discreteSteps - 1
                        (requested.coerceIn(0f, 1f) * intervals).roundToInt().toFloat() / intervals
                    }
                    else -> requested.coerceIn(0f, 1f)
                }
                if (next == position) return@setProgress false
                currentOnChange(if (last > 0 && discreteSteps > 0) (next + .5f) / discreteSteps else next)
                true
            }
        }.pointerInput(trackInset, resetValue) {
            detectTapGestures(
                onDoubleTap = resetValue?.let { reset -> { _: Offset -> currentOnChange(reset) } },
                onPress = { position ->
                    if (waveformMorph) {
                        val inset = trackInset.toPx()
                        val travel = (size.height - 2 * inset).coerceAtLeast(1f)
                        waveformPressValue = (1f - (position.y - inset) / travel).coerceIn(0f, 1f)
                    }
                    try {
                        tryAwaitRelease()
                    } finally {
                        waveformPressValue = null
                    }
                },
                onTap = { position ->
                    val inset = trackInset.toPx()
                    val value = 1f - (position.y - inset) / (size.height - 2 * inset).coerceAtLeast(1f)
                    currentOnChange(value.coerceIn(0f, 1f))
                }
            )
        }.pointerInput(trackInset) {
            var position = 0f
            detectVerticalDragGestures(
                onDragStart = {
                    val inset = trackInset.toPx()
                    position = (1f - (it.y - inset) / (size.height - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)
                    if (waveformMorph) waveformDragValue = position
                    currentOnChange(position)
                },
                onDragEnd = { waveformDragValue = null },
                onDragCancel = { waveformDragValue = null },
                onVerticalDrag = { change, amount ->
                    change.consume()
                    val travel = (size.height - 2 * trackInset.toPx()).coerceAtLeast(1f)
                    val next = (position - amount / travel).coerceIn(0f, 1f)
                    if (next != position) {
                        position = next
                        if (waveformMorph) waveformDragValue = position
                        currentOnChange(position)
                    }
                }
            )
        }
    ) {
        val x = size.width / 2
        val inset = trackInset.toPx()
        val travel = (size.height - 2 * inset).coerceAtLeast(1f)
        val bottom = inset + travel
        val y = (1f - currentValue) * travel + inset
        // Discrete choices store bin centers; the highest choice fills the whole track.
        val fillY = if (discreteSteps > 0 && currentValue >= 1f - 1f / discreteSteps) inset else y
        val trackWidth = trackWidthDp.toPx()
        drawLine(track, Offset(x, inset), Offset(x, bottom), trackWidth, StrokeCap.Round)
        drawLine(color, Offset(x, fillY), Offset(x, bottom), trackWidth, StrokeCap.Round)
        if (!waveformMorph) {
            drawCircle(color, 7.dp.toPx(), Offset(x, y))
        }
        if (discreteSteps > 0) {
            repeat(discreteSteps) { step ->
                val threshold = if (discreteEndpoints) step / (discreteSteps - 1f) else (step + .5f) / discreteSteps
                drawCircle(
                    if (currentValue >= threshold) onAccent else onTrack,
                    2.dp.toPx(),
                    Offset(x, (1f - threshold) * travel + inset)
                )
            }
        }
        if (waveformMorph) {
            repeat(4) { step ->
                val threshold = step / 3f
                val touchedValue = waveformDragValue ?: waveformPressValue
                val nearPureWave = touchedValue != null &&
                    kotlin.math.abs(touchedValue - threshold) * travel <= 8.dp.toPx()
                drawCircle(
                    when {
                        currentValue >= threshold -> onAccent
                        nearPureWave -> Color.White
                        else -> onTrack
                    },
                    2.dp.toPx(),
                    Offset(x, bottom - threshold * travel)
                )
            }
        }
    }
}

@Composable
private fun SynthKeyboard(synth: Synth, onAction: (Action) -> Unit, modifier: Modifier = Modifier) {
    val currentAction by rememberUpdatedState(onAction)
    var pressedRows by remember { mutableStateOf(List(2) { emptyList<Int>() }) }
    val pressedNotes by remember { derivedStateOf { pressedRows.flatten().toPersistentList() } }
    val soundingNotes by remember { derivedStateOf { pressedNotes.distinct().takeLast(8) } }
    DisposableEffect(Unit) {
        onDispose {
            if (pressedNotes.isNotEmpty()) {
                pressedRows = List(2) { emptyList() }
                currentAction(SynthNotesAction(emptyList(), false))
            }
        }
    }
    // Start at G2 (MIDI 43); preserve the initial viewport within the playable C1-C7 range.
    val firstNote = (43 + synth.octave * 12).coerceAtMost(60)
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
        repeat(2) { row ->
            SynthKeyboardRow(
                // Default to G3-G4 above G2-G3, sharing the middle G.
                initialNote = if (row == 0) firstNote + 12 else firstNote,
                pressedNotes = pressedNotes,
                onNotesChange = { notes ->
                    if (notes != pressedRows[row]) {
                        // Keep both rows' ownership of the shared G even when the sounding chord is unchanged.
                        val before = soundingNotes
                        pressedRows = pressedRows.mapIndexed { index, old -> if (index == row) notes else old }
                        if (soundingNotes != before) currentAction(SynthNotesAction(soundingNotes, false))
                    }
                },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

internal inline fun walkSynthSlide(
    start: Int,
    end: Int,
    historySize: Int,
    historicalNote: (Int) -> Int,
    play: (Int) -> Unit
) {
    var note = start
    for (i in 0..historySize) {
        val target = if (i < historySize) historicalNote(i) else end
        while (note != target) {
            note += if (target > note) 1 else -1
            play(note)
        }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun SynthKeyboardRow(
    initialNote: Int,
    pressedNotes: ImmutableList<Int>,
    onNotesChange: (List<Int>) -> Unit,
    modifier: Modifier = Modifier,
    noteRange: IntRange = Synth.LOWEST_MIDI_NOTE..Synth.HIGHEST_MIDI_NOTE
) {
    val currentOnPressed by rememberUpdatedState(onNotesChange)
    val noteNames = remember { listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B") }
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val colors = MaterialTheme.colorScheme
    val keysPerRow = 13
    // Each strip owns its viewport; scrolling never changes a finger's assigned note.
    var firstVisibleNote by remember(initialNote) { mutableFloatStateOf(initialNote.toFloat()) }
    Canvas(
        modifier.fillMaxWidth().clipToBounds().semantics {
            contentDescription = "Slide to play. Hold two fingers for 500 ms, then drag to scroll."
        }.pointerInput(initialNote) {
            var pressed = emptyList<Int>()
            try {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    val pointers = mutableMapOf<PointerId, Int>()
                    val downTimes = mutableMapOf<PointerId, Long>()
                    var scrollReadyAt = 0L
                    var pan = Offset.Zero
                    var scrolling = false
                    fun publish() {
                        val notes = pointers.values.distinct().takeLast(8)
                        if (notes != pressed) {
                            pressed = notes
                            currentOnPressed(notes)
                        }
                    }
                    fun noteAt(x: Float) = floor(firstVisibleNote + x * keysPerRow / size.width)
                        .toInt().coerceIn(noteRange)
                    var event = currentEvent
                    do {
                        // Walk before removing the owner. Never turn a two-finger pan into a slide on lift.
                        if (pointers.size == 1 &&
                            !scrolling &&
                            event.changes.none { it.pressed && !it.previousPressed }
                        ) {
                            val finger = event.changes.firstOrNull { it.id in pointers }
                            // Consumed releases can be synthetic cancellations.
                            if (finger != null && finger.previousPressed && !finger.isConsumed) {
                                val history = finger.historical
                                walkSynthSlide(
                                    noteAt(finger.previousPosition.x),
                                    noteAt(finger.position.x),
                                    history.size,
                                    { noteAt(history[it].position.x) }
                                ) { note ->
                                    pointers[finger.id] = note
                                    publish()
                                }
                            }
                        }
                        var contactsChanged = false
                        for (change in event.changes) {
                            if (!change.pressed) {
                                if (pointers.remove(change.id) != null) contactsChanged = true
                                downTimes.remove(change.id)
                            } else if (!change.previousPressed) {
                                val p = change.position
                                if (p.x >= 0 && p.x < size.width && p.y >= 0 && p.y < size.height) {
                                    pointers[change.id] = noteAt(p.x)
                                    downTimes[change.id] = change.uptimeMillis
                                    contactsChanged = true
                                }
                            }
                        }
                        if (pointers.size >= 2) {
                            val readyAt = downTimes.getValue(pointers.keys.elementAt(1)) + 500L
                            if (scrollReadyAt != readyAt) {
                                scrollReadyAt = readyAt
                                pan = Offset.Zero
                                scrolling = false
                            }
                            var held = 0
                            var travel = Offset.Zero
                            for (change in event.changes) {
                                if (!change.previousPressed || !change.pressed || change.id !in pointers) continue
                                if (change.uptimeMillis < readyAt) {
                                    held = 0
                                    break
                                }
                                held++
                                travel += change.position - change.previousPosition
                            }
                            if (held >= 2) {
                                pan += travel / held.toFloat()
                                if (!scrolling && abs(pan.x) > viewConfiguration.touchSlop && abs(pan.x) > abs(pan.y)) {
                                    scrolling = true
                                }
                                if (scrolling) {
                                    val lastStart = (noteRange.last - keysPerRow + 1).toFloat()
                                    firstVisibleNote = (firstVisibleNote - pan.x * keysPerRow / size.width)
                                        .coerceIn(noteRange.first.toFloat(), lastStart)
                                    pan = Offset.Zero
                                }
                            }
                        } else {
                            pan = Offset.Zero
                            scrolling = false
                        }
                        event.changes.forEach { if (it.id in pointers || !it.pressed) it.consume() }
                        if (contactsChanged) publish()
                        if (event.changes.none { it.pressed }) break
                        event = awaitPointerEvent()
                    } while (true)
                }
            } finally {
                if (pressed.isNotEmpty()) currentOnPressed(emptyList())
            }
        }
    ) {
        val keyWidth = size.width / keysPerRow
        val firstWholeNote = floor(firstVisibleNote).toInt()
        repeat(keysPerRow + 1) { key ->
            val note = firstWholeNote + key
            if (note !in noteRange) return@repeat
            val x = (note - firstVisibleNote) * keyWidth
            val pitch = note % 12
            val black = pitch in listOf(1, 3, 6, 8, 10)
            drawRect(
                if (note in pressedNotes) {
                    colors.secondary
                } else if (black) {
                    colors.surfaceContainer
                } else {
                    colors.onSurfaceVariant
                },
                Offset(x + 1, 1f),
                Size((keyWidth - 2).coerceAtLeast(0f), (size.height - 2).coerceAtLeast(0f))
            )
            paint.color = if (note in pressedNotes) {
                colors.onSecondary.toArgb()
            } else if (!black) {
                colors.surface.toArgb()
            } else {
                colors.onSurface.toArgb()
            }
            paint.textAlign = android.graphics.Paint.Align.CENTER
            paint.textSize = minOf(12.dp.toPx(), keyWidth * .45f)
            drawIntoCanvas {
                it.nativeCanvas.drawText(
                    "${noteNames[pitch]}${note / 12 - 1}",
                    x + keyWidth / 2,
                    size.height - 8.dp.toPx(),
                    paint
                )
            }
        }
    }
}

private fun synthDisplay(
    index: Int,
    value: Float,
    tempo: Int = 120,
    steps: Int = 16
): String {
    // Match the audio engine's pattern budget, retaining the 1 ms attack floor.
    val patternMs = 15000f * steps.coerceIn(8, Patch.STEPS) / tempo.coerceAtLeast(1)
    val envelopeScale = minOf(1f, (patternMs - 1f) / 10499f)
    val envelopeValue = value * envelopeScale
    return when (SynthControls.parameters[index].kind) {
        "wave" -> {
            val phase = value.coerceIn(0f, 1f) * 3f
            val nearest = phase.roundToInt()
            val names = listOf("SINE", "TRI", "SAW", "PULSE")
            if (abs(phase - nearest) <= .1f) {
                names[nearest]
            } else {
                val lower = phase.toInt()
                val shortNames = listOf("Sin", "Tri", "Saw", "Pul")
                "${shortNames[lower]}/${shortNames[lower + 1]}"
            }
        }
        "note" -> "${(value * 48 - 24).roundToInt()} st"
        "cent" -> "${(value * 200 - 100).roundToInt()} ct"
        "hz" -> "${(100 * 200.0.pow(value.toDouble())).roundToInt()} Hz"
        "attack" -> "${(1 + 1499 * envelopeValue).roundToInt()} ms"
        "decay" -> if (value == 0f) "Off" else "${(2500 * envelopeValue).roundToInt()} ms"
        "sustain" -> "${(value * 100).roundToInt()}%"
        "release" -> if (value == 0f) "Off" else "${(5000 * envelopeValue).roundToInt()} ms"
        "ms" -> "${(5001.0.pow(value.toDouble()) - 1).roundToInt()} ms"
        "switch" -> if (value >= .5f) "On" else "Off"
        "source" -> if (value >= .5f) "OSC 2" else "OSC 1"
        "saturation" -> String.format(Locale.US, "%.2f", 2f + 3f * value)
        "filterRouting" -> listOf("OFF", "SER", "PARA")[(SynthControls.filterRouting(value) * 2).toInt()]
        "filterType" -> BassControls.filterTypes[(value * BassControls.filterTypes.size).toInt().coerceIn(0, 4)]
        "bipolar" -> "${(value * 200 - 100).roundToInt()}%"
        else -> "${(value * 100).roundToInt()}%"
    }
}
