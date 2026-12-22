package atrapos.dmach.machine.ui

import atrapos.dmach.data.BassControls
import atrapos.dmach.data.FocusEffect
import atrapos.dmach.data.Pan
import atrapos.dmach.data.SynthControls
import atrapos.dmach.data.TrackSettings
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.BassGainAction
import atrapos.dmach.machine.state.BassParameterAction
import atrapos.dmach.machine.state.ChangeEffectsAction
import atrapos.dmach.machine.state.ChangePanAction
import atrapos.dmach.machine.state.DrumParameterAction
import atrapos.dmach.machine.state.SynthParameterAction
import atrapos.dmach.machine.state.TrackVolumeAction
import atrapos.dmach.machine.state.ViewState
import java.util.Locale
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

// The engine stores positions in 0..1. Entry, readouts and fine adjustment use musical units.
internal class ControlScale(
    val unit: String,
    val increment: Double = 1.0,
    val number: (Double) -> Double
) {
    fun text(position: Float): String {
        if (this === volume) return volumeLabel(position)
        if (this === pan) return panLabel(position)
        val n = number(position.toDouble())
        val digits = when {
            increment == .01 -> String.format(Locale.US, "%.2f", n)
            this === polyPitch && kotlin.math.abs(n - n.roundToInt()) >= .005 -> String.format(Locale.US, "%.2f", n)
            else -> n.roundToInt().toString()
        }
        return digits + unit
    }

    // Only numeric entry and arrow taps need the inverse. Dragging never searches the curve.
    fun position(input: Double): Float {
        if (input <= number(0.0)) return 0f
        if (input >= number(1.0)) return 1f
        var low = 0.0
        var high = 1.0
        repeat(30) {
            val mid = (low + high) / 2
            if (number(mid) < input) low = mid else high = mid
        }
        return high.toFloat()
    }

    companion object {
        val polyPitch = ControlScale(" st") { it * 48 - 24 }
        val percent = ControlScale("%") { it * 100 }
        val pan = ControlScale(" (L\u2212 / R+)") { it * 200 - 100 }
        val volume = ControlScale(" dB", .1) { 20 * log10(TrackSettings.mixerGain(it.toFloat()).toDouble()) }
        fun exponential(unit: String, min: Double, max: Double, offset: Double = 0.0) =
            ControlScale(unit) { min * (max / min).pow(it) + offset }
    }
}

internal enum class QuickTarget { VOLUME, PAN, SEND, DRUM, BASS, BASS_GAIN, POLY }

internal class QuickParameter(
    val name: String,
    val target: QuickTarget,
    val id: Int,
    val default: Float,
    val scale: ControlScale = ControlScale.percent,
    val choices: List<String> = emptyList(),
    val compact: String = name,
    val intervals: Int = 0
) {
    fun snap(value: Float): Float = dialPosition(value, intervals)

    fun setProgress(current: Float, requested: Float, send: (Float) -> Unit): Boolean {
        if (!requested.isFinite()) return false
        val next = snap(requested)
        if (next == current) return false
        send(next)
        return true
    }

    val effect get() = if (target == QuickTarget.SEND) FocusEffect.entries[id] else null

    fun read(state: ViewState, voice: Int): Float? = when (target) {
        QuickTarget.VOLUME -> state.performance.tracks[voice].volume
        QuickTarget.PAN -> state.voicePans.getOrNull(voice)?.value
        QuickTarget.SEND -> state.voiceSends[voice][FocusEffect.entries[id]]
        QuickTarget.DRUM, QuickTarget.BASS_GAIN -> state.voiceSettings.getOrNull(voice)
            ?.firstOrNull { it.hIndex == id || it.vIndex == id }
            ?.let { if (it.hIndex == id) it.x else it.y }
        QuickTarget.BASS -> state.performance.bass.values[id]
        QuickTarget.POLY -> state.performance.synth.values[id]
    }

    fun edit(voice: Int, value: Float): Action = when (target) {
        QuickTarget.VOLUME -> TrackVolumeAction(voice, value)
        QuickTarget.PAN -> ChangePanAction(Pan(value), voice)
        QuickTarget.SEND -> ChangeEffectsAction(FocusEffect.entries[id], -1, value, voice)
        QuickTarget.DRUM -> DrumParameterAction(voice, id, value)
        QuickTarget.BASS -> BassParameterAction(id, value)
        QuickTarget.BASS_GAIN -> BassGainAction(value)
        QuickTarget.POLY -> SynthParameterAction(id, value)
    }

    private val routing get() = target == QuickTarget.POLY && id == SynthControls.FILTER_ROUTING

    fun adjusted(current: Float, direction: Int): Float {
        val n = scale.number(current.toDouble())
        val next = when {
            n.isFinite() -> n + direction * scale.increment
            direction > 0 -> -60.0
            else -> n
        }
        // BASS Glide has no values between Off and its first positive duration.
        if (target == QuickTarget.BASS && id == 29 && direction < 0 && next < 5 * 400.0.pow(.01)) return 0f
        return scale.position(next)
    }

    fun choice(value: Float): Int = if (routing) {
        (SynthControls.filterRouting(value) * 2).toInt()
    } else {
        (value * choices.size).toInt().coerceIn(choices.indices)
    }

    fun choiceValue(index: Int): Float = if (routing) index / 2f else (index + .5f) / choices.size
}

internal object QuickParameters {
    val mixer = listOf(
        QuickParameter("Vol", QuickTarget.VOLUME, 0, .5f, ControlScale.volume),
        QuickParameter("Pan", QuickTarget.PAN, 0, .5f, ControlScale.pan)
    )
    val sends = FocusEffect.entries.map { effect ->
        val name = when (effect) {
            FocusEffect.PLATEAU -> "Reverb"
            FocusEffect.DELAY -> "Delay"
            FocusEffect.SAT -> "Saturation"
            FocusEffect.MODAL -> "MODAL"
        }
        QuickParameter(name, QuickTarget.SEND, effect.ordinal, 0f)
    }

    // Engine parameter IDs, independent of the currently selected XY pad or its saved order.
    val drums by lazy {
        val channels = defaultPatch().channels
        listOf(
            listOf(0, 7, 6, 1, 2, 10, 5, 3, 4, 11),
            listOf(0, 9, 4, 5, 8, 6, 1, 7, 2, 3, 10, 11),
            listOf(0, 7, 6, 4, 5, 8, 2, 3, 9, 1),
            listOf(0, 1, 2, 3, 4, 5),
            listOf(0, 5, 1, 2, 6, 7, 3, 4),
            listOf(0, 11, 7, 6, 5, 10, 4, 3, 8, 9, 1, 2)
        ).mapIndexed { voice, order ->
            order.map { id ->
                val index = channels[voice].settings.indexOfFirst { it.hIndex == id || it.vIndex == id }
                val pad = channels[voice].settings[index]
                val axes = drumPads[voice][index]
                val x = pad.hIndex == id
                val name = when {
                    voice == 2 && id == 8 -> "Tail Mix"
                    x -> pad.hText
                    else -> pad.vText
                }
                QuickParameter(
                    name,
                    QuickTarget.DRUM,
                    id,
                    if (x) pad.x else pad.y,
                    if (x) axes.first.scale else axes.second.scale,
                    compact = when (name) {
                        "Oscillator Mix" -> "Osc Mix"
                        "Frequency Ratio" -> "Freq Ratio"
                        "Band-pass Q" -> "BP Q"
                        "Body / Metal" -> "Body/Metal"
                        else -> name
                    }
                )
            }
        }
    }

    private val bassControls by lazy { BassControls.pages.flatMap { it.second }.associateBy { it.id } }
    private fun bass(id: Int, name: String, scale: ControlScale = ControlScale.percent) = QuickParameter(
        name,
        QuickTarget.BASS,
        id,
        BassControls.defaults[id],
        scale,
        bassControls.getValue(id).choices
    )

    private fun poly(
        id: Int,
        name: String,
        scale: ControlScale = ControlScale.percent,
        choices: List<String> = emptyList()
    ) = QuickParameter(
        name,
        QuickTarget.POLY,
        id,
        SynthControls.parameters[id].default,
        scale,
        choices,
        intervals = if (scale === ControlScale.polyPitch) 48 else 0
    )

    private fun bassPitch(id: Int) = QuickParameter(
        "Pitch",
        QuickTarget.BASS,
        id,
        BassControls.defaults[id],
        ControlScale(" st") { it * 48 - 24 },
        intervals = 48
    )

    val bassPitches = listOf(bassPitch(BassControls.OSC1_PITCH), bassPitch(BassControls.OSC2_PITCH))

    val bassOscillators by lazy {
        listOf(
            listOf(bassPitches[0], bass(5, "Octave"), bass(7, "Gain"), bass(4, "Wave")),
            listOf(bassPitches[1], bass(9, "Octave"), bass(11, "Gain"), bass(8, "Wave")),
            listOf(bass(13, "Octave"), bass(14, "Gain"), bass(12, "Wave"))
        )
    }
    val bassFilter by lazy {
        listOf(
            bass(16, "Type"),
            bass(1, "Cutoff", ControlScale(" Hz") { (8.1758 * 2.0.pow((20 + 115 * it) / 12)).coerceAtMost(17000.0) }),
            bass(2, "Q"),
            bass(17, "Keytrack"),
            bass(18, "Drive")
        )
    }
    val bassOutputGain = QuickParameter("Output Gain", QuickTarget.BASS_GAIN, 9, .8f, compact = "Out Gain")
    val bassVoice by lazy {
        listOf(
            bass(29, "Glide", ControlScale(" ms") { if (it <= .01) 0.0 else 5 * 400.0.pow(it) }),
            bass(64, "Gate", ControlScale("% step") { it.coerceAtLeast(.05) * 100 }),
            bass(43, "Spread"),
            bass(40, "FM"),
            bassOutputGain
        )
    }

    val polyOscillators by lazy {
        List(3) { oscillator ->
            val start = oscillator * SynthControls.OSC_SIZE
            listOf(
                poly(start + 1, "Pitch", ControlScale.polyPitch),
                poly(start + 3, "Gain"),
                poly(start, "Wave")
            )
        }
    }
    private val cutoff = ControlScale.exponential(" Hz", 100.0, 20000.0)
    val polyFilterOne by lazy {
        listOf(
            poly(SynthControls.FILTER_ROUTING, "Route", choices = listOf("OFF", "SER", "PARA")),
            poly(SynthControls.FILTER, "Cutoff", cutoff),
            poly(SynthControls.FILTER + 1, "Q"),
            poly(SynthControls.FILTER1_SATURATION, "SAT", ControlScale("", .01) { 2 + 3 * it })
        )
    }
    val polyFilterTwo by lazy {
        listOf(
            poly(SynthControls.FILTER2_TYPE, "Type", choices = BassControls.filterTypes),
            poly(SynthControls.FILTER + 3, "Cutoff", cutoff),
            poly(SynthControls.FILTER + 4, "Q"),
            poly(SynthControls.FILTER2_TRACK, "Keytrack"),
            poly(SynthControls.FILTER2_DRIVE, "Drive")
        )
    }
    private val polyGlide = poly(SynthControls.GLIDE, "Glide", ControlScale(" ms") { 5001.0.pow(it) - 1 })
    private val fm2 = poly(SynthControls.OSC_SIZE + 8, "FM 2")
    private val fm3 = poly(SynthControls.OSC_SIZE * 2 + 8, "FM 3")
    private val polyGain = poly(SynthControls.GAIN, "Output Gain")

    fun polyVoice(tempo: Int, steps: Int): List<QuickParameter> {
        val release = 5000.0 * synthEnvelopeScale(tempo, steps)
        return listOf(
            polyGlide,
            poly(SynthControls.AMP + 3, "Amp Release", ControlScale(" ms") { it * release }),
            fm2,
            fm3,
            polyGain
        )
    }
}
