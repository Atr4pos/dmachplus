package atrapos.dmach.data

import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** Stored separately from historical BASS XY controls. Missing data loads Init. */
@Serializable(with = BassSynthSerializer::class)
data class BassSynth(
    // Retired effect slots 45–47 remain stored but unused to preserve preset indices.
    val values: List<Float> = BassControls.defaults
) {
    init {
        require(values.size == 65 && values.all { it.isFinite() && it in 0f..1f })
    }

    companion object {
        fun legacy(): BassSynth = BassSynth().withValue(49, .375f).withValue(53, .75f)
    }

    fun withValue(index: Int, value: Float): BassSynth = copy(
        values = values.mapIndexed { i, old -> if (i == index) value.coerceIn(0f, 1f) else old }
    )
}

/** Revision 1 stored zeros in slots that now have musical meanings. */
@Serializable
private data class StoredBass(
    val values: List<Float> = BassControls.defaults.mapIndexed { id, value -> if (id == 16) .125f else value },
    val revision: Int = 1
)

object BassSynthSerializer : KSerializer<BassSynth> {
    override val descriptor = StoredBass.serializer().descriptor
    override fun serialize(encoder: Encoder, value: BassSynth) =
        StoredBass.serializer().serialize(encoder, StoredBass(value.values, 3))

    override fun deserialize(decoder: Decoder): BassSynth {
        val saved = StoredBass.serializer().deserialize(decoder)
        require(saved.revision in 1..3)
        return BassSynth(
            if (saved.revision == 1) {
                BassControls.upgradeFilterType(saved.values).mapIndexed { id, value ->
                    when (id) {
                        49 -> .375f // Preserve two-voice allocation.
                        53 -> .75f // Preserve the former mono output.
                        31, 32, 33, 43, 44, 45, 46, 47, 48 -> BassControls.defaults[id]
                        else -> value
                    }
                }
            } else if (saved.revision == 2) {
                BassControls.upgradeFilterType(saved.values)
            } else {
                saved.values
            }
        )
    }
}

data class BassControl(
    val id: Int,
    val label: String,
    val choices: ImmutableList<String> = persistentListOf()
)

object BassControls {
    val filterTypes = persistentListOf("OFF", "LP24", "LP12", "BAND", "HIGH")

    /** Preserve the four old type buckets when inserting OFF at the bottom. */
    fun upgradeFilterType(values: List<Float>): List<Float> {
        require(values.size == 65 && values.all { it.isFinite() && it in 0f..1f })
        return values.mapIndexed { id, value ->
            if (id == 16) ((value * 4).toInt().coerceIn(0, 3) + 1.5f) / 5f else value
        }
    }

    val engineIds = listOf(
        1,
        2,
        3,
        4,
        5,
        6,
        7,
        8,
        9,
        10,
        11,
        12,
        13,
        14,
        15,
        16,
        17,
        18,
        19,
        20,
        21,
        22,
        23,
        24,
        25,
        26,
        27,
        28,
        29,
        30,
        34,
        40,
        41,
        42
    )
    val defaults: List<Float> = List(65) { id ->
        when (id) {
            1 -> .86272f
            3, 4, 5, 6, 17 -> .5f
            7 -> .9f
            8 -> .7f
            9, 19 -> .3f
            10 -> .54f
            12 -> .16667f
            13, 30, 42, 53 -> .25f
            31 -> 1f / 6f
            32, 33 -> .5f
            48 -> 5f / 6f // POLY
            49 -> .875f // Four voices
            16 -> .3f // LP24; OFF occupies the first of five buckets.
            28 -> .125f
            21 -> .65141f
            22, 26 -> 1f
            23 -> .46101f
            24 -> .08138f
            25 -> .69306f
            27 -> .43076f
            34 -> .4f
            64 -> .8f
            else -> 0f
        }
    }
    private val waves = persistentListOf("SINE", "TRI", "SAW", "SQUARE", "PULSE")
    private val octaves = persistentListOf("-2", "-1", "0", "+1", "+2")
    val pages: List<Pair<String, List<BassControl>>> = listOf(
        "MIXER" to
            listOf(BassControl(7, "OSC 1"), BassControl(11, "OSC 2"), BassControl(14, "SUB"), BassControl(15, "NOISE")),
        "ADSR" to listOf(
            BassControl(24, "Attack"),
            BassControl(25, "Decay"),
            BassControl(26, "Sustain"),
            BassControl(27, "Release"),
            BassControl(20, "Attack"),
            BassControl(21, "Decay"),
            BassControl(22, "Sustain"),
            BassControl(23, "Release"),
            BassControl(19, "Vel > filter")
        ),
        "FILTER" to listOf(
            BassControl(16, "Type", filterTypes),
            BassControl(1, "Cutoff"),
            BassControl(2, "Resonance"),
            BassControl(3, "Env mod"),
            BassControl(18, "Drive"),
            BassControl(17, "Key track")
        ),
        "OSC1+2" to listOf(
            BassControl(4, "Wave", waves),
            BassControl(5, "Octave", octaves),
            BassControl(6, "Width"),
            BassControl(8, "Wave", waves),
            BassControl(9, "Octave", octaves),
            BassControl(10, "Detune")
        ),
        "AMP+SUB" to listOf(
            BassControl(12, "Wave", persistentListOf("SINE", "TRI", "SQUARE")),
            BassControl(13, "Octave", persistentListOf("-1", "-2")),
            BassControl(40, "FM"),
            BassControl(41, "Pitch drop"),
            BassControl(42, "Drift"),
            BassControl(53, "Output", persistentListOf("STEREO", "MONO")),
            BassControl(34, "Vel > amp"),
            BassControl(44, "Drive")
        ),
        "VOICES" to listOf(
            BassControl(28, "Mode", persistentListOf("RETRIG", "LEGATO")),
            BassControl(29, "Glide"),
            BassControl(30, "Glide mode", persistentListOf("ALWAYS", "LEGATO")),
            BassControl(64, "Gate"),
            BassControl(48, "Allocation", persistentListOf("MONO", "UNISON", "POLY")),
            BassControl(49, "Voices", persistentListOf("1", "2", "3", "4")),
            BassControl(31, "Priority", persistentListOf("LAST", "LOW", "HIGH")),
            BassControl(43, "Spread")
        )
    )

    // Existing engine slots stay stable; Gate follows the 34 timbre controls.
    fun modulationParameter(id: Int): Int {
        require(id == 64 || id in engineIds || id in 43..44)
        return when (id) {
            64 -> 54
            in 43..44 -> 55 + id - 43
            else -> 20 + engineIds.indexOf(id)
        }
    }

    val modulationTargets: List<Pair<Int, String>> =
        listOf(0 to "Pitch", 9 to "Gain") + pages.flatMap { (page, controls) ->
            controls.mapIndexedNotNull { index, control ->
                if (control.choices.isNotEmpty()) {
                    null
                } else {
                    val group = when (page) {
                        "ADSR" -> when {
                            index < 4 -> "AMP"
                            index < 8 -> "FILTER"
                            else -> "VELOCITY"
                        }
                        "OSC1+2" -> if (index < 3) "OSC 1" else "OSC 2"
                        "AMP+SUB" -> if (index < 5) "SUB" else "AMP"
                        else -> page
                    }
                    modulationParameter(control.id) to "$group ${control.label}"
                }
            }
        } + (63 to "Pan")

    fun display(control: BassControl, value: Float): String {
        if (control.choices.isNotEmpty()) {
            return control.choices[
                (value * control.choices.size).toInt().coerceAtMost(
                    control.choices.lastIndex
                )
            ]
        }
        val time = when (control.id) {
            20 -> 5000.0.pow(value.toDouble()).coerceAtLeast(3.0)
            24 -> 5000.0.pow(value.toDouble()).coerceAtLeast(2.0)
            21, 25 -> 5 * 1000.0.pow(value.toDouble())
            23, 27 -> 5 * 1600.0.pow(value.toDouble())
            29 -> if (value <= .01f) 0.0 else 5 * 400.0.pow(value.toDouble())
            else -> null
        }
        return when {
            time != null -> "${time.roundToInt()} ms"
            control.id == 1 -> "${(8.1758 * 2.0.pow((20 + 115 * value) / 12.0)).coerceAtMost(17000.0).roundToInt()} Hz"
            control.id == 6 -> "${(5 + 45 * value).roundToInt()}%"
            control.id == 10 -> "${((value - .5f) * 100).roundToInt()} ct"
            control.id == 41 -> "${(value * 24).roundToInt()} st"
            control.id == 3 -> "${(value * 200 - 100).roundToInt()}%"
            control.id == 64 -> "${(value.coerceAtLeast(.05f) * 100).roundToInt()}% step"
            else -> "${(value * 100).roundToInt()}%"
        }
    }
}
