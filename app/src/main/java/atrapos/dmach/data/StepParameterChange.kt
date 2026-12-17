package atrapos.dmach.data

enum class StepParameter { GAIN, PITCH }

data class StepParameterTarget(
    val channel: Int,
    val step: Int,
    val parameter: StepParameter
)

/** Absolute values shared by gesture editing and future per-step recording batches. */
sealed class StepParameterChange {
    abstract val channel: Int
    abstract val step: Int
    abstract val parameter: StepParameter
    val target: StepParameterTarget get() = StepParameterTarget(channel, step, parameter)

    data class Gain(
        override val channel: Int,
        override val step: Int,
        val value: Int
    ) : StepParameterChange() {
        override val parameter = StepParameter.GAIN
    }

    data class DrumPitch(
        override val channel: Int,
        override val step: Int,
        val value: Int,
        val semitone: Int? = null
    ) : StepParameterChange() {
        override val parameter = StepParameter.PITCH
    }

    data class Notes(
        override val channel: Int,
        override val step: Int,
        val value: List<Int>
    ) : StepParameterChange() {
        override val parameter = StepParameter.PITCH
    }
}

/** Keep the last value per destination and copy each affected list at most once. */
fun StepExpression.withChanges(changes: List<StepParameterChange>): StepExpression {
    val single = changes.singleOrNull()
    if (single is StepParameterChange.Gain) return withVelocity(single.channel, single.step, single.value)
    var gains: MutableList<Int>? = null
    var pitches: MutableList<Int>? = null
    var semitones: MutableMap<Int, Int>? = null
    var updatedNotes: MutableList<Int>? = null
    var bass: MutableList<List<Int>>? = null
    var synth: MutableList<List<Int>>? = null
    val edits = if (changes.size <= 1) changes else changes.associateBy { it.target }.values
    for (change in edits) {
        val channel = change.channel
        val step = change.step
        require(channel in 0 until Patch.CHANNELS && step in 0 until Patch.STEPS)
        when (change) {
            is StepParameterChange.Gain -> {
                val value = change.value.coerceIn(0, 100)
                if (value != velocity(channel, step)) {
                    val values = gains ?: velocities.toMutableList().also { gains = it }
                    values[channel * Patch.STEPS + step] = value
                }
            }
            is StepParameterChange.DrumPitch -> {
                require(channel in 0..5)
                val semitone = change.semitone
                if (semitone != null && semitone != drumSemitone(channel, step)) {
                    val values = semitones ?: drumSemitones.toMutableMap().also { semitones = it }
                    val index = channel * Patch.STEPS + step
                    if (semitone == 0) values.remove(index) else values[index] = semitone
                }
                val value = change.value.coerceIn(-100, 100)
                if (value != drumPitchOffset(channel, step)) {
                    val values = pitches ?: drumPitchOffsets.toMutableList().also { pitches = it }
                    values[channel * Patch.STEPS + step] = value
                }
            }
            is StepParameterChange.Notes -> {
                require(channel in 6..7)
                val range = if (channel == 6) 24..96 else Synth.LOWEST_MIDI_NOTE..Synth.HIGHEST_MIDI_NOTE
                require(change.value.all { it in range })
                val existing = if (channel == 6) bassChords[step] else synthChords[step]
                if (existing.size > 1 && existing === change.value && existing.first() == note(channel, step)) continue
                val chord = if (change.value.size <= 1) {
                    change.value
                } else {
                    change.value.distinct().take(if (channel == 6) 4 else 8)
                }
                val firstNote = chord.firstOrNull() ?: -1
                val storedChord = chord.takeIf { it.size > 1 } ?: emptyList()
                if (firstNote != note(channel, step)) {
                    val values = updatedNotes ?: notes.toMutableList().also { updatedNotes = it }
                    values[(channel - 6) * Patch.STEPS + step] = firstNote
                }
                if (channel == 6 && storedChord != bassChords[step]) {
                    val values = bass ?: bassChords.toMutableList().also { bass = it }
                    values[step] = storedChord
                }
                if (channel == 7 && storedChord != synthChords[step]) {
                    val values = synth ?: synthChords.toMutableList().also { synth = it }
                    values[step] = storedChord
                }
            }
        }
    }
    if (gains == null &&
        pitches == null &&
        semitones == null &&
        updatedNotes == null &&
        bass == null &&
        synth == null
    ) {
        return this
    }
    return copy(
        velocities = gains ?: velocities,
        drumSemitones = semitones ?: drumSemitones,
        drumPitchOffsets = pitches ?: drumPitchOffsets,
        notes = updatedNotes ?: notes,
        bassChords = bass ?: bassChords,
        synthChords = synth ?: synthChords
    )
}
