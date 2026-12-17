package atrapos.dmach.machine.ui

import atrapos.dmach.data.BassEnvelope
import atrapos.dmach.data.BassPitch
import atrapos.dmach.data.Position
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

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
        0 -> when (pad) {
            0 -> pair("Pitch: ${hz(scale(x, 20.0, 150.0) + 10)}", "Gain: ${percent(y)}")
            1 -> pair("Low-pass: ${hz(scale(x, 100.0, 10000.0))}", "Square: ${percent(y)}")
            2 -> pair("Sweep: ${percent(x)}", "Time: ${ms(scale(y, 1.0, 100.0))}")
            3 -> pair("Decay: ${ms(scale(x, 10.0, 2500.0))}", "Noise: ${percent(y)}")
            4 -> pair(
                "Attack: ${ms(if (x <= .5) 1 + 4 * x else 3 + 54 * (x - .5))}",
                "Phase: ${(360 * y).roundToInt()}°"
            )
            else -> ""
        }
        1 -> when (pad) {
            0 -> pair("Pitch: ${percent(x)}", "Gain: ${percent(y)}")
            // This cutoff also depends on Pitch on another pad; show its control position for now.
            1 -> pair("Low-pass: ${percent(x)}", "Texture: ${percent(y)}")
            2 -> pair("Balance: ${percent(x)}", "Attack: ${ms(scale(y, 1.0, 100.0))}")
            3 -> pair(
                "Decay: ${ms(scale(x, 100.0, 2500.0))}",
                "Body Decay: ${ms(scale(y, 1.0, 500.0).coerceAtLeast(10.0))}"
            )
            4 -> pair("Band-pass: ${hz(scale(x, 1000.0, 10000.0))}", "Q: ${percent(y)}")
            5 -> pair(
                "Body Mix: ${percent(x)}",
                "Ratio: ${String.format(Locale.US, "%.2f:1", (330.0 / 180.0) * 2.0.pow(2 * y - 1))}"
            )
            else -> ""
        }
        2 -> when (pad) {
            0 -> pair("Pitch: ${percent(x)}", "Gain: ${percent(y)}")
            1 -> pair("Hit 1: ${ms(scale(x, 5.0, 50.0))}", "Hit 2: ${ms(scale(y, 5.0, 50.0))}")
            2 -> pair("Decay: ${ms(scale(x, 10.0, 3000.0))}", "Q: ${percent(y)}")
            3 -> pair("Start: ${hz(scale(x, 10.0, 10000.0))}", "End: ${hz(scale(y, 10.0, 10000.0))}")
            4 -> pair("Tail Mix: ${percent(x)}", "Sweep: ${ms(scale(y, 10.0, 2000.0))}")
            else -> ""
        }
        3 -> when (pad) {
            0 -> pair("Pitch: ${percent(x)}", "Gain: ${percent(y)}")
            1 -> pair(
                "Decay: ${ms(if (x <= .5) 40 * 3.625.pow(2 * x) else 145 * 17.241379310345.pow(2 * x - 1))}",
                "Attack: ${ms(if (y <= .1) 1 + 40 * y else 5 + 550 * (y - .1))}"
            )
            2 -> pair("Low/High: ${percent(x)}", "Body/Metal: ${percent(y)}")
            else -> ""
        }
        4 -> when (pad) {
            0 -> pair("Pitch: ${percent(x)}", "Gain: ${percent(y)}")
            1 -> pair("Decay 1: ${ms(scale(x, 10.0, 1250.0))}", "Decay 2: ${ms(scale(y, 10.0, 2500.0))}")
            2 -> pair("Band-pass: ${hz(scale(x, 100.0, 2000.0))}", "Q: ${percent(y)}")
            3 -> pair("Mix: ${percent(x)}", "Ratio: ${String.format(Locale.US, "%.2f:1", 1.44 * 2.0.pow(2 * y - 1))}")
            else -> ""
        }
        5 -> when (pad) {
            0 -> pair("Pitch: ${percent(x)}", "Gain: ${percent(y)}")
            1 -> pair("Low-pass: ${hz(scale(x, 100.0, 20000.0))}", "Snap: ${percent(y)}")
            2 -> pair("Texture: ${percent(x)}", "Noise: ${percent(y)}")
            3 -> pair("Ratio B: ${percent(x)}", "Ratio A: ${percent(y)}")
            4 -> pair("Release: ${ms(scale(x, 1.0, 1000.0))}", "Attack: ${ms(scale(y, 1.0, 29.0) + 1)}")
            5 -> pair("Filter: ${hz(scale(x, 1000.0, 20000.0))}", "Q: ${percent(y)}")
            else -> ""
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
