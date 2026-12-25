package atrapos.dmach.machine.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import atrapos.dmach.data.BassControls
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Performance
import atrapos.dmach.data.Synth
import atrapos.dmach.data.SynthControls
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.SynthParameterAction
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

private val polyTabs = listOf("MIXER", "FILTERS", "AMP + MOD")
private val oscillators = listOf("OSC 1", "OSC 2", "OSC 3")

@Composable
fun SynthPanel(
    performance: Performance,
    onAction: (Action) -> Unit,
    modifier: Modifier = Modifier,
    tempo: Int = 120,
    steps: Int = 16,
    menuHeight: Dp = 36.dp,
    page: Int = 0,
    patchGeneration: Int = 0,
    onPageChange: (Int) -> Unit = {}
) {
    val synth = performance.synth
    val editor = remember(synth, onAction) { PolyEditor(synth, onAction) }
    var oscillator by rememberSaveable { mutableIntStateOf(0) }
    SynthEditor(polyTabs, page, onPageChange, menuHeight, modifier, patchGeneration) { selected ->
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            when (selected) {
                0 -> repeat(3) { editor.Oscillator(it, Modifier.weight(1f)) }
                1 -> {
                    editor.Filter(0, Modifier.weight(1f))
                    SynthSection("FILTER ENV", Modifier.weight(.84f)) {
                        editor.Envelope(SynthControls.ENVELOPE, tempo, steps, Modifier.weight(1f))
                    }
                    editor.Filter(1, Modifier.weight(1f))
                }
                2 -> {
                    SynthSection("AMPLIFIER", Modifier.weight(1f)) {
                        editor.Envelope(SynthControls.AMP, tempo, steps, Modifier.weight(1f))
                    }
                    SynthSection("OSC MODULATION", Modifier.weight(1.25f)) {
                        SynthButtons(oscillators, oscillator, { oscillator = it }, Modifier.height(34.dp))
                        key(oscillator) { editor.Modulation(oscillator, Modifier.weight(1f)) }
                    }
                    SynthSection("OUTPUT", Modifier.weight(.5f)) {
                        editor.Dial(SynthControls.GAIN, "GAIN", Modifier.weight(1f))
                        editor.Dial(SynthControls.GLIDE, "GLIDE", Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

private class PolyEditor(
    private val synth: Synth,
    private val onAction: (Action) -> Unit
) {
    private val values get() = synth.values

    private fun edit(id: Int, value: Float) = onAction(SynthParameterAction(id, value))

    @Composable
    fun Dial(id: Int, label: String, modifier: Modifier = Modifier, enabled: Boolean = true) {
        val parameter = SynthControls.parameters[id]
        val oscillator = id / SynthControls.OSC_SIZE
        val prefix = when {
            id < SynthControls.FILTER -> "${oscillators[oscillator]} "
            id == SynthControls.FILTER + 2 -> "Filter 1 "
            id == SynthControls.FILTER + 5 -> "Filter 2 "
            else -> ""
        }
        val value = values[id]
        val kind = parameter.kind
        val readout = remember(id, value) {
            if (id < SynthControls.FILTER && id % SynthControls.OSC_SIZE == 4) {
                "${(5 + value * 90).roundToInt()}%"
            } else {
                synthDisplay(id, value)
            }
        }
        SynthDial(
            "POLY $prefix${parameter.label}",
            label,
            value,
            readout,
            parameter.default,
            { edit(id, it) },
            modifier,
            bipolar = kind == "note" || kind == "cent" || kind == "bipolar",
            intervals = if (kind == "note") 48 else 0,
            enabled = enabled
        )
    }

    @Composable
    fun Oscillator(index: Int, modifier: Modifier = Modifier) {
        val base = index * SynthControls.OSC_SIZE
        val title = oscillators[index]
        SynthSection(title, modifier, buttonGroup = index) {
            Row(Modifier.fillMaxSize()) {
                SynthSlider(
                    "POLY $title Level",
                    "LEVEL",
                    values[base + 3],
                    synthDisplay(base + 3, values[base + 3]),
                    { edit(base + 3, it) },
                    Modifier.weight(1f).padding(bottom = 16.dp)
                )
                SynthSlider(
                    "POLY $title Morph",
                    "MORPH",
                    values[base],
                    synthDisplay(base, values[base]),
                    { edit(base, it) },
                    Modifier.weight(1f),
                    morph = true
                ) { MorphWaveform(values[base], values[base + 4]) }
                Column(Modifier.weight(2.2f)) {
                    Row(Modifier.weight(1f)) {
                        Dial(base + 1, "TUNE", Modifier.weight(1f))
                        Dial(base + 2, "FINE", Modifier.weight(1f))
                    }
                    Row(Modifier.weight(1f)) {
                        Dial(base + 4, "PWM", Modifier.weight(1f))
                        Dial(base + 6, "FOLD", Modifier.weight(1f))
                    }
                }
            }
        }
    }

    @Composable
    fun Envelope(first: Int, tempo: Int, steps: Int, modifier: Modifier = Modifier) {
        val name = if (first == SynthControls.AMP) "Amp" else "Filter"
        Row(modifier.fillMaxWidth()) {
            repeat(4) { offset ->
                val id = first + offset
                SynthSlider(
                    "POLY $name ${SynthControls.parameters[id].label}",
                    "ADSR"[offset].toString(),
                    values[id],
                    synthDisplay(id, values[id], tempo, steps),
                    { edit(id, it) },
                    Modifier.weight(1f)
                )
            }
        }
    }

    @Composable
    fun Filter(index: Int, modifier: Modifier = Modifier) {
        val cutoff = SynthControls.FILTER + index * 3
        val x = values[cutoff]
        val y = values[cutoff + 1]
        SynthSection("FILTER ${index + 1}", modifier) {
            SynthFilterPad(
                cutoff,
                x,
                y,
                "${synthDisplay(cutoff, x)} · Q ${synthDisplay(cutoff + 1, y)}",
                Modifier.weight(1.4f),
                ::edit
            )
            Row(Modifier.weight(1f)) {
                if (index == 0) {
                    Dial(SynthControls.FILTER1_SATURATION, "SAT", Modifier.weight(1f))
                } else {
                    Dial(SynthControls.FILTER2_DRIVE, "DRIVE", Modifier.weight(1f))
                    Dial(SynthControls.FILTER2_TRACK, "KEYTRK", Modifier.weight(1f))
                }
                Dial(cutoff + 2, "ENV MOD", Modifier.weight(1f))
            }
            if (index == 0) {
                val route = SynthControls.FILTER_ROUTING
                SynthButtons(
                    listOf("OFF", "SER", "PARA"),
                    (SynthControls.filterRouting(values[route]) * 2).toInt(),
                    { edit(route, it / 2f) },
                    Modifier.height(32.dp),
                    description = "Filter routing",
                    reset = { edit(route, SynthControls.parameters[route].default) }
                )
            } else {
                val type = SynthControls.FILTER2_TYPE
                val choices = BassControls.filterTypes
                SynthButtons(
                    choices,
                    (values[type] * choices.size).toInt().coerceIn(choices.indices),
                    { edit(type, (it + .5f) / choices.size) },
                    Modifier.height(32.dp),
                    description = "Filter 2 type",
                    reset = { edit(type, SynthControls.parameters[type].default) }
                )
            }
        }
    }

    @Composable
    fun Modulation(index: Int, modifier: Modifier = Modifier) {
        val base = index * SynthControls.OSC_SIZE
        val sync = base + 7
        val source = base + 10
        Column(modifier.padding(vertical = 3.dp)) {
            Row(Modifier.weight(1f)) {
                Dial(base + 5, "SHAPE", Modifier.weight(1f))
                Dial(base + 8, "FM", Modifier.weight(1f), enabled = index > 0)
                Dial(base + 9, "RING", Modifier.weight(1f), enabled = index > 0)
            }
            Row(Modifier.height(36.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(
                    "SYNC",
                    selected = index > 0 && values[sync] >= .5f,
                    onClick = { edit(sync, if (values[sync] >= .5f) 0f else 1f) },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    enabled = index > 0,
                    textStyle = MaterialTheme.typography.labelSmall
                )
                SynthButtons(
                    listOf("SRC 1", "SRC 2"),
                    when (index) {
                        0 -> -1
                        1 -> 0
                        else -> if (values[source] >= .5f) 1 else 0
                    },
                    { edit(source, it.toFloat()) },
                    Modifier.weight(2f),
                    enabled = index == 2,
                    description = "Modulation source"
                )
            }
        }
    }
}

@Composable
internal fun MorphWaveform(value: Float, pulseWidth: Float) {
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

// Measure vertical speed in dp/ms. Separate thresholds keep small fluctuations from toggling precision.
private const val PRECISION_SPEED = .12f
private const val SWIPE_SPEED = .24f

internal class FocusSliderMotion {
    private var speed = 0f
    private var precision = false

    fun start(deltaDp: Float, elapsedMillis: Long) {
        speed = (abs(deltaDp) / elapsedMillis.coerceAtLeast(1L)).coerceAtMost(2f * SWIPE_SPEED)
        precision = speed <= PRECISION_SPEED
    }

    fun gain(deltaDp: Float, elapsedMillis: Long): Float {
        val elapsed = elapsedMillis.coerceAtLeast(1L).toFloat()
        val distance = abs(deltaDp)
        val sample = distance / elapsed
        // Smooth short, noisy samples, but respond to a clear swipe on the same event.
        speed = when {
            elapsed >= 64f || (distance >= 2f && sample >= SWIPE_SPEED) -> sample
            else -> speed + (sample - speed) * elapsed / (20f + elapsed)
        }.coerceAtMost(2f * SWIPE_SPEED)
        if (speed <= PRECISION_SPEED) precision = true
        if (speed >= SWIPE_SPEED) precision = false
        return if (precision) .5f else 1f
    }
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
    bipolar: Boolean = false,
    choiceNames: ImmutableList<String> = persistentListOf()
) {
    val currentOnChange by rememberUpdatedState(onChange)
    val currentValue by rememberUpdatedState(value)
    val color = MaterialTheme.colorScheme.secondary
    val track = MaterialTheme.colorScheme.outline
    val onAccent = MaterialTheme.colorScheme.onSecondary
    val onTrack = MaterialTheme.colorScheme.onSurfaceVariant
    val waveHighlight = MaterialTheme.colorScheme.primary
    val showChoices = discreteSteps > 0 && !discreteEndpoints
    fun snap(raw: Float) = if (discreteEndpoints) dialPosition(raw, discreteSteps - 1) else raw
    val trackWidthDp = (if (waveformMorph || showChoices) 16.dp else 4.dp) * trackWidthScale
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
                    discreteEndpoints -> snap(requested)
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
                    currentOnChange(snap(value.coerceIn(0f, 1f)))
                }
            )
        }.pointerInput(trackInset) {
            var position = 0f
            val motion = FocusSliderMotion()
            detectDragGestures(
                orientationLock = Orientation.Vertical,
                shouldAwaitTouchSlop = { true },
                onDragStart = { down, trigger, overSlop ->
                    motion.start(
                        (trigger.position.y - down.position.y) / density,
                        trigger.uptimeMillis - down.uptimeMillis
                    )
                    val inset = trackInset.toPx()
                    val travel = (size.height - 2 * inset).coerceAtLeast(1f)
                    val thumbY = inset + (1f - currentValue) * travel
                    // Keep the grab offset on the thumb. Track drags still seek to the finger.
                    position = if (abs(down.position.y - thumbY) <= 12.dp.toPx()) {
                        currentValue
                    } else {
                        val startY = trigger.position.y - overSlop.y
                        (1f - (startY - inset) / travel).coerceIn(0f, 1f)
                    }
                    if (waveformMorph) waveformDragValue = position
                    if (snap(position) != currentValue) currentOnChange(snap(position))
                },
                onDragEnd = { waveformDragValue = null },
                onDragCancel = { waveformDragValue = null },
                onDrag = { change, amount ->
                    change.consume()
                    val gain = motion.gain(
                        (change.position.y - change.previousPosition.y) / density,
                        change.uptimeMillis - change.previousUptimeMillis
                    )
                    val travel = (size.height - 2 * trackInset.toPx()).coerceAtLeast(1f)
                    val next = (position - amount.y * gain / travel).coerceIn(0f, 1f)
                    if (snap(next) != snap(position)) {
                        if (waveformMorph) waveformDragValue = next
                        currentOnChange(snap(next))
                    }
                    position = next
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
        val fillY = if (showChoices && currentValue >= 1f - 1f / discreteSteps) inset else y
        val trackWidth = trackWidthDp.toPx()
        drawLine(track, Offset(x, inset), Offset(x, bottom), trackWidth, StrokeCap.Round)
        val originY = if (bipolar) size.height / 2 else bottom
        if (bipolar) {
            val tick = 7.dp.toPx()
            drawLine(onTrack, Offset(x - tick, originY), Offset(x + tick, originY), 1.dp.toPx())
        }
        drawLine(color, Offset(x, fillY), Offset(x, originY), trackWidth, StrokeCap.Round)
        if (!waveformMorph) {
            drawCircle(color, 7.dp.toPx(), Offset(x, y))
        }
        if (showChoices) {
            repeat(discreteSteps) { step ->
                val threshold = (step + .5f) / discreteSteps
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
                        nearPureWave -> waveHighlight
                        else -> onTrack
                    },
                    2.dp.toPx(),
                    Offset(x, bottom - threshold * travel)
                )
            }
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

internal fun synthEnvelopeScale(tempo: Int, steps: Int): Float {
    val patternMs = 15000f * steps.coerceIn(8, Patch.STEPS) / tempo.coerceAtLeast(1)
    return minOf(1f, (patternMs - 1f) / 10499f)
}

private fun synthDisplay(
    index: Int,
    value: Float,
    tempo: Int = 120,
    steps: Int = 16
): String {
    // Match the audio engine's pattern budget, retaining the 1 ms attack floor.
    val envelopeValue = value * synthEnvelopeScale(tempo, steps)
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
        "note" -> ControlScale.polyPitch.text(value)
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
