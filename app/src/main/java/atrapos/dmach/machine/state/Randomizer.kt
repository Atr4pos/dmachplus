package atrapos.dmach.machine.state

import atrapos.dmach.data.BassControls
import atrapos.dmach.data.BassPitch
import atrapos.dmach.data.BassSynth
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Setting
import atrapos.dmach.data.Synth
import atrapos.dmach.data.SynthControls
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList

enum class SoundMode { REGULAR, EXPERIMENTAL, AFX }

interface Randomizer {
    fun nextSequence(): PersistentList<Int>

    fun nextSequence(steps: Int, previous: PersistentList<Int>): PersistentList<Int> {
        val generated = nextSequence()
        return drawSteps(steps, previous) { generated[it] }
    }

    fun nextFloat(): Float
    fun nextInt(): Int

    fun nextPan(): Float = triangular(0.25f..0.75f, 0.5f)

    // Vary timbre without changing pitch, levels, routing, articulation or the legacy Gate slot.
    fun nextPolySound(synth: Synth): Synth = synth.copy(
        values = synth.values.mapIndexed { id, value ->
            when {
                id < SynthControls.FILTER && id % SynthControls.OSC_SIZE in POLY_TIMBRE ->
                    triangular(REGULAR_SOUND_RANGE, SynthControls.parameters[id].default)
                id == SynthControls.FILTER || id == SynthControls.FILTER + 3 -> triangular(.35f..1f, value)
                else -> value
            }
        }
    )

    fun nextBassSound(bass: BassSynth, mode: SoundMode): BassSynth {
        val controls = bassControlsById
        return bass.copy(
            independentBands = true,
            values = bass.values.mapIndexed { id, previous ->
                val control = controls[id]
                // Articulation, master gain and unused compatibility slots are retained.
                if (control == null || id in 28..33 || id == 48 || id == 49 || id == 53 || id == 64) {
                    previous
                } else {
                    val value = when (mode) {
                        SoundMode.REGULAR -> triangular(REGULAR_SOUND_RANGE, BassControls.defaults[id])
                        SoundMode.EXPERIMENTAL -> .1f + nextFloat().coerceIn(0f, 1f) * .6f
                        SoundMode.AFX -> nextFloat().coerceIn(0f, 1f)
                    }
                    val choices = control.choices.size
                    if (choices == 0) value else ((value * choices).toInt().coerceAtMost(choices - 1) + .5f) / choices
                }
            }
        )
    }

    fun nextSetting(
        channel: String,
        setting: Setting,
        defaults: List<Setting>,
        mode: SoundMode = SoundMode.REGULAR
    ): Setting {
        fun value(index: Int): Float {
            if (mode == SoundMode.EXPERIMENTAL ||
                (mode == SoundMode.AFX && !(channel == "bas" && index == 0))
            ) {
                val draw = nextFloat().coerceIn(0f, 1f)
                if (channel == "bas" && index == 0) {
                    // Uniformly select from the current contiguous playable range.
                    val note = (draw * BassPitch.NOTE_COUNT).toInt().coerceAtMost(BassPitch.NOTE_COUNT - 1)
                    return BassPitch.toStoredPosition(note.toFloat() / BassPitch.D4_INDEX)
                }
                return if (mode == SoundMode.EXPERIMENTAL) 0.1f + draw * 0.6f else draw
            }
            val center = defaults.firstNotNullOfOrNull {
                when (index) {
                    it.hIndex -> it.x
                    it.vIndex -> it.y
                    else -> null
                }
            } ?: 0.5f
            if (channel == "bas" && index == 0) {
                // Keep snapped notes inside the regular range of the pitch pad.
                val pitch = triangular(BASS_PITCH_RANGE, BassPitch.toPadPosition(center))
                val lowest = ceil(BASS_PITCH_RANGE.start * BassPitch.D4_INDEX).toInt()
                val highest = (BASS_PITCH_RANGE.endInclusive * BassPitch.D4_INDEX).toInt()
                val note = (pitch * BassPitch.D4_INDEX).roundToInt().coerceIn(lowest, highest)
                return BassPitch.toStoredPosition(note.toFloat() / BassPitch.D4_INDEX)
            }
            return triangular(REGULAR_SOUND_RANGE, center)
        }

        return setting.copy(x = value(setting.hIndex), y = value(setting.vIndex))
    }

    private fun triangular(range: ClosedFloatingPointRange<Float>, center: Float): Float {
        val low = range.start
        val high = range.endInclusive
        val mode = center.coerceIn(low, high)
        val draw = nextFloat().coerceIn(0f, 1f)
        val width = high - low
        return if (draw < (mode - low) / width) {
            low + sqrt(draw * width * (mode - low))
        } else {
            high - sqrt((1f - draw) * width * (high - mode))
        }.coerceIn(low, high)
    }

    companion object {
        private val bassControlsById by lazy { BassControls.pages.flatMap { it.second }.associateBy { it.id } }

        val DEFAULT = object : Randomizer {
            override fun nextSequence(): PersistentList<Int> =
                Patch.EMPTY_SEQUENCE.mapIndexed { index, _ -> randomMask(index) }.toPersistentList()

            override fun nextSequence(steps: Int, previous: PersistentList<Int>): PersistentList<Int> =
                drawSteps(steps, previous, ::randomMask)

            private fun randomMask(index: Int): Int {
                if (index >= 2 * Patch.STEPS) {
                    return (if (Random.nextInt(3) == 0) 1 else 0) or
                        (if (Random.nextInt(3) == 0) 2 else 0)
                }
                val draw = Random.nextInt(12)
                return if (draw < 8) draw else 0
            }

            override fun nextFloat(): Float = Random.nextDouble(0.0, 1.0).toFloat()

            override fun nextInt(): Int = Random.nextInt()
        }
    }
}

private inline fun Randomizer.drawSteps(
    steps: Int,
    previous: PersistentList<Int>,
    maskAt: (Int) -> Int
): PersistentList<Int> {
    val result = previous.builder()
    val retention = sqrt(Patch.PAGE_STEPS.toFloat() / steps)
    for (group in 0 until Patch.GROUPS) {
        for (step in 0 until steps) {
            val index = group * Patch.STEPS + step
            val value = maskAt(index)
            result[index] = if (steps <= Patch.PAGE_STEPS) {
                value
            } else {
                Patch.MASKS.fold(0) { bits, mask ->
                    if (value and mask != 0 && nextFloat() < retention) bits or mask else bits
                }
            }
        }
    }
    return result.build()
}

private val POLY_TIMBRE = setOf(0, 4, 5, 6)
private val REGULAR_SOUND_RANGE = 0.3f..0.55f
private val BASS_PITCH_RANGE = 0.15f..0.75f
