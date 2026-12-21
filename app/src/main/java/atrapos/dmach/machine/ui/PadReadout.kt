package atrapos.dmach.machine.ui

import atrapos.dmach.data.BassEnvelope
import atrapos.dmach.data.BassPitch
import atrapos.dmach.data.Position
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

// Use the Focus pad order and labels for readouts. Quick Controls rearranges the axes by engine ID.
internal class DrumAxis(
    val label: String,
    val scale: ControlScale = ControlScale.percent
) {
    fun text(value: Float) = "$label: " + scale.text(value.coerceIn(0f, 1f))
}

internal val drumPads by lazy {
    fun hz(label: String, min: Double, max: Double, offset: Double = 0.0) =
        DrumAxis(label, ControlScale.exponential(" Hz", min, max, offset))
    fun ms(label: String, min: Double, max: Double, offset: Double = 0.0) =
        DrumAxis(label, ControlScale.exponential(" ms", min, max, offset))
    fun ratio(center: Double) = DrumAxis("Ratio", ControlScale(":1", .01) { center * 2.0.pow(2 * it - 1) })
    val pitchGain = DrumAxis("Pitch") to DrumAxis("Gain")
    listOf(
        listOf(
            hz("Pitch", 20.0, 150.0, 10.0) to DrumAxis("Gain"),
            hz("Low-pass", 100.0, 10000.0) to DrumAxis("Square"),
            DrumAxis("Sweep") to ms("Time", 1.0, 100.0),
            ms("Decay", 10.0, 2500.0) to DrumAxis("Noise"),
            DrumAxis("Attack", ControlScale(" ms") { if (it <= .5) 1 + 4 * it else 3 + 54 * (it - .5) }) to
                DrumAxis("Phase", ControlScale("\u00b0") { 360 * it })
        ),
        listOf(
            pitchGain,
            // Cutoff depends on Pitch on another pad. Display its control position.
            DrumAxis("Low-pass") to DrumAxis("Texture"),
            DrumAxis("Balance") to ms("Attack", 1.0, 100.0),
            ms("Decay", 100.0, 2500.0) to
                DrumAxis("Body Decay", ControlScale(" ms") { 500.0.pow(it).coerceAtLeast(10.0) }),
            hz("Band-pass", 1000.0, 10000.0) to DrumAxis("Q"),
            DrumAxis("Body Mix") to ratio(330.0 / 180.0)
        ),
        listOf(
            pitchGain,
            ms("Hit 1", 5.0, 50.0) to ms("Hit 2", 5.0, 50.0),
            ms("Decay", 10.0, 3000.0) to DrumAxis("Q"),
            hz("Start", 10.0, 10000.0) to hz("End", 10.0, 10000.0),
            DrumAxis("Tail Mix") to ms("Sweep", 10.0, 2000.0)
        ),
        listOf(
            pitchGain,
            DrumAxis(
                "Decay",
                ControlScale(" ms") {
                    if (it <= .5) 40 * 3.625.pow(2 * it) else 145 * 17.241379310345.pow(2 * it - 1)
                }
            ) to DrumAxis("Attack", ControlScale(" ms") { if (it <= .1) 1 + 40 * it else 5 + 550 * (it - .1) }),
            DrumAxis("Low/High") to DrumAxis("Body/Metal")
        ),
        listOf(
            pitchGain,
            ms("Decay 1", 10.0, 1250.0) to ms("Decay 2", 10.0, 2500.0),
            hz("Band-pass", 100.0, 2000.0) to DrumAxis("Q"),
            DrumAxis("Mix") to ratio(1.44)
        ),
        listOf(
            pitchGain,
            hz("Low-pass", 100.0, 20000.0) to DrumAxis("Snap"),
            DrumAxis("Texture") to DrumAxis("Noise"),
            DrumAxis("Ratio B") to DrumAxis("Ratio A"),
            ms("Release", 1.0, 1000.0) to ms("Attack", 1.0, 29.0, 1.0),
            hz("Filter", 1000.0, 20000.0) to DrumAxis("Q")
        )
    )
}

// Keep physical-unit conversions aligned with the voice patches in src/main/pd.
internal fun padReadout(voice: Int, pad: Int, position: Position, tempo: Int, gate: Float): String {
    val x = position.x.coerceIn(0f, 1f).toDouble()
    val y = position.y.coerceIn(0f, 1f).toDouble()
    fun percent(value: Double) = "${(100 * value).roundToInt()}%"
    fun hz(value: Double) = "${value.roundToInt()} Hz"
    fun ms(value: Double) = "${value.roundToInt()} ms"
    fun scale(value: Double, min: Double, max: Double) = min * (max / min).pow(value)
    fun pair(a: String, b: String) = "$a  $b"
    return when (voice) {
        in 0..5 -> {
            val axes = drumPads[voice].getOrNull(pad) ?: return ""
            pair(axes.first.text(position.x), axes.second.text(position.y))
        }
        6 -> when (pad) {
            0 -> pair("Pitch: ${BassPitch.noteName(BassPitch.index(position.x))}", "Gain: ${percent(y)}")
            1 -> pair(
                "Decay: ${ms(BassEnvelope.adDecayMs(position.x))}",
                "Attack: ${ms(BassEnvelope.adAttackMs(position.y))}"
            )
            2 -> pair("Low-pass: ${hz(scale(x, 40.0, 16000.0))}", "Q: ${percent(y)}")
            3 -> pair("Shape: ${percent(x)}", "Saw Mix: ${percent(y)}")
            4 -> pair(
                "Filter Env: ${String.format(Locale.US, "%+.1f oct", 8 * x - 4)}",
                "Time: ${ms(BassEnvelope.filterTimeMs(position.y))}"
            )
            5 -> pair(
                "Sweep: ${String.format(Locale.US, "%+.1f st", 48 * x - 24)}",
                "Time: ${ms(BassEnvelope.pitchTimeMs(position.y))}"
            )
            else -> ""
        }
        else -> ""
    }
}
