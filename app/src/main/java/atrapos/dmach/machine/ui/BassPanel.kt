package atrapos.dmach.machine.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import atrapos.dmach.data.BassControls
import atrapos.dmach.data.BassSynth
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.BassGainAction
import atrapos.dmach.machine.state.BassParameterAction
import atrapos.dmach.machine.state.BassPerformanceAction
import atrapos.dmach.machine.state.SelectSettingAction
import kotlin.math.roundToInt

private val bassTabs = listOf("MIXER", "FILTER", "AMP + PLAY")
private val bassParameters = BassControls.pages.flatMap { it.second }.associateBy { it.id }
private val bassFilterLabels = BassControls.filterTypes.map { if (it == "HIGH") "HP" else it }

@Composable
fun BassPanel(
    bass: BassSynth,
    gain: Float,
    onAction: (Action) -> Unit,
    modifier: Modifier = Modifier,
    menuHeight: Dp = 36.dp,
    page: Int = 0,
    source: Long = 0L,
    onPageChange: (Int) -> Unit = {}
) {
    val currentAction by rememberUpdatedState(onAction)
    LaunchedEffect(Unit) {
        currentAction(SelectSettingAction(0))
        currentAction(BassPerformanceAction(false, false))
    }
    val editor = remember(bass, onAction) { BassEditor(bass, onAction) }
    SynthEditor(bassTabs, page, onPageChange, menuHeight, modifier) { selected ->
        key(source) {
            when (selected) {
                1 -> editor.Filter()
                2 -> editor.AmpAndPlay(gain)
                else -> editor.Mixer()
            }
        }
    }
}

private class BassEditor(
    private val bass: BassSynth,
    private val onAction: (Action) -> Unit
) {
    private val values get() = bass.values

    private fun edit(id: Int, value: Float) = onAction(BassParameterAction(id, value))

    private fun choice(id: Int, value: Float = values[id]): Int {
        val options = bassParameters.getValue(id).choices
        return (value * options.size).toInt().coerceIn(options.indices)
    }

    private fun select(id: Int, index: Int) = edit(id, (index + .5f) / bassParameters.getValue(id).choices.size)

    @Composable
    private fun Buttons(id: Int, description: String, modifier: Modifier = Modifier) {
        SynthButtons(
            if (id == 16) bassFilterLabels else bassParameters.getValue(id).choices,
            choice(id),
            { select(id, it) },
            modifier,
            description = "BASS $description",
            reset = { select(id, choice(id, BassControls.defaults[id])) }
        )
    }

    @Composable
    private fun Mode(id: Int, label: String, modifier: Modifier = Modifier) {
        Row(modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            SynthLabel(label, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.weight(.8f))
            Buttons(id, label, Modifier.weight(2.4f))
        }
    }

    @Composable
    private fun Dial(id: Int, label: String, modifier: Modifier = Modifier, group: String = "") {
        val parameter = bassParameters.getValue(id)
        val intervals = parameter.choices.lastIndex.coerceAtLeast(0)

        // Octaves occupy five equal engine buckets but use the full dial arc.
        fun position(value: Float) = if (intervals == 0) value else choice(id, value).toFloat() / intervals
        SynthDial(
            "BASS $group${parameter.label}",
            label,
            position(values[id]),
            BassControls.display(parameter, values[id]),
            position(BassControls.defaults[id]),
            { if (intervals == 0) edit(id, it) else select(id, (it * intervals).roundToInt()) },
            modifier,
            bipolar = id == 3 || id == 10 || intervals > 0,
            intervals = intervals,
            faceScale = if (id == 5 || id == 6 || id == 9 || id == 10) .88f else 1f
        )
    }

    @Composable
    private fun Fader(id: Int, label: String, modifier: Modifier = Modifier, group: String = "") {
        val parameter = bassParameters.getValue(id)
        SynthSlider(
            "BASS $group${parameter.label}",
            label,
            values[id],
            BassControls.display(parameter, values[id]),
            { edit(id, it) },
            modifier,
            reset = BassControls.defaults[id]
        )
    }

    @Composable
    private fun Wave(id: Int, name: String, modifier: Modifier = Modifier) {
        val parameter = bassParameters.getValue(id)
        val wave = choice(id)
        val count = parameter.choices.size
        SynthSlider(
            "BASS $name Wave",
            "WAVE",
            (wave + .5f) / count,
            parameter.choices[wave],
            { select(id, choice(id, it)) },
            modifier,
            reset = BassControls.defaults[id],
            choices = parameter.choices
        ) {
            // Convert BASS's 5–50% pulse width to the shared preview's 5–95% range.
            val width = if (wave == 4) values[6] * .5f else .5f
            MorphWaveform(wave.coerceAtMost(3) / 3f, width)
        }
    }

    @Composable
    fun Mixer(modifier: Modifier = Modifier) {
        Row(modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            repeat(2) { osc ->
                val base = 4 + osc * 4
                val name = "OSC ${osc + 1}"
                SynthSection(name, Modifier.weight(1f)) {
                    Row(Modifier.fillMaxSize()) {
                        val pitch = QuickParameters.bassPitches[osc]
                        val tuning = values[pitch.id]
                        Fader(base + 3, "LEVEL", Modifier.weight(.85f).padding(bottom = 16.dp))
                        Wave(base, name, Modifier.weight(1f))
                        SynthSlider(
                            "BASS $name Tune",
                            "TUNE",
                            tuning,
                            pitch.scale.text(tuning),
                            { edit(pitch.id, it) },
                            Modifier.weight(.85f).padding(bottom = 16.dp),
                            reset = pitch.default,
                            intervals = pitch.intervals,
                            bipolar = true
                        )
                        Column(Modifier.weight(1.35f)) {
                            Dial(base + 1, "OCTAVE", Modifier.weight(1f), "$name ")
                            Dial(base + 2, if (osc == 0) "PWM" else "DETUNE", Modifier.weight(1f), "$name ")
                        }
                    }
                }
            }
            SynthSection("SUB + NOISE", Modifier.weight(1.25f)) {
                Row(Modifier.fillMaxSize()) {
                    Fader(14, "SUB", Modifier.weight(1f))
                    Fader(15, "NOISE", Modifier.weight(1f))
                    Column(Modifier.weight(2.6f)) {
                        Row(Modifier.weight(1f)) {
                            Dial(40, "FM", Modifier.weight(1f))
                            Dial(42, "DRIFT", Modifier.weight(1f))
                        }
                        Buttons(12, "Sub wave", Modifier.height(30.dp))
                        Buttons(13, "Sub octave", Modifier.height(32.dp).padding(top = 2.dp))
                    }
                }
            }
        }
    }

    @Composable
    private fun Envelope(first: Int, group: String, modifier: Modifier = Modifier) {
        Row(modifier.fillMaxWidth()) {
            repeat(4) { Fader(first + it, "ADSR"[it].toString(), Modifier.weight(1f), "$group ") }
        }
    }

    @Composable
    fun Filter(modifier: Modifier = Modifier) {
        Row(modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Column(Modifier.weight(1.15f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val cutoff = BassControls.display(bassParameters.getValue(1), values[1])
                val q = BassControls.display(bassParameters.getValue(2), values[2])
                SynthFilterPad(1, values[1], values[2], "$cutoff · Q $q", Modifier.weight(1f), ::edit)
                Buttons(16, "Filter type", Modifier.height(32.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(Modifier.weight(1f)) {
                    Dial(3, "ENV MOD", Modifier.weight(1f))
                    Dial(18, "DRIVE", Modifier.weight(1f), "Filter ")
                    Dial(17, "KEYTRK", Modifier.weight(1f))
                }
                SynthSection("FILTER ENV", Modifier.weight(1.7f)) {
                    Row(Modifier.fillMaxSize()) {
                        Envelope(20, "Filter", Modifier.weight(4f))
                        Dial(19, "VEL", Modifier.weight(1.4f))
                    }
                }
            }
        }
    }

    @Composable
    fun AmpAndPlay(gain: Float, modifier: Modifier = Modifier) {
        Row(modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            SynthSection("AMPLIFIER", Modifier.weight(1.15f)) {
                Envelope(24, "Amp", Modifier.weight(1.4f))
                Row(Modifier.weight(1f)) {
                    SynthDial(
                        "BASS Output gain",
                        "GAIN",
                        gain,
                        "${(gain * 100).roundToInt()}%",
                        QuickParameters.bassOutputGain.default,
                        { onAction(BassGainAction(it)) },
                        Modifier.weight(1f)
                    )
                    Dial(44, "DRIVE", Modifier.weight(1f), "Output ")
                    Dial(34, "VEL", Modifier.weight(1f))
                }
            }
            SynthSection("ARTICULATION", Modifier.weight(1.1f)) {
                Row(Modifier.weight(1f)) {
                    Dial(29, "GLIDE", Modifier.weight(1f))
                    Dial(64, "GATE", Modifier.weight(1f))
                    Dial(41, "DROP", Modifier.weight(1f))
                }
                Mode(28, "TRIG", Modifier.weight(.42f))
                Mode(30, "GLIDE", Modifier.weight(.42f))
                Mode(53, "OUT", Modifier.weight(.42f))
            }
            SynthSection("VOICES", Modifier.weight(1f)) {
                Buttons(48, "Allocation", Modifier.weight(.42f).padding(bottom = 2.dp))
                Buttons(49, "Voice count", Modifier.weight(.42f).padding(bottom = 2.dp))
                Buttons(31, "Priority", Modifier.weight(.42f).padding(bottom = 2.dp))
                Dial(43, "SPREAD", Modifier.weight(1f))
            }
        }
    }
}
