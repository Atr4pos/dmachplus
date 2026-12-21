package atrapos.dmach.data

import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** Stored separately from trigger bits so old patterns retain their meaning. */
@Serializable
data class Performance(
    val synth: Synth = Synth(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault
    @Serializable(with = LfoListSerializer::class)
    val lfos: List<SharedLfo> = List(SharedLfo.COUNT) { SharedLfo() },
    val expression: StepExpression = StepExpression(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault
    val bass: BassSynth = BassSynth.legacy(),
    val tracks: List<TrackSettings> = List(Patch.CHANNELS) { TrackSettings() }
) {
    init {
        require(lfos.size == SharedLfo.COUNT)
        require(tracks.size == Patch.CHANNELS)
    }

    /** Legacy files can store a separate, stale clipboard pitch alongside a valid chord. */
    fun withChordRepresentatives(): Performance {
        val notes = expression.notes
        var corrected: MutableList<Int>? = null
        for (index in notes.indices) {
            val chords = if (index < Patch.STEPS) expression.bassChords else expression.synthChords
            val first = chords[index % Patch.STEPS].firstOrNull() ?: continue
            if (first != notes[index]) {
                if (corrected == null) corrected = notes.toMutableList()
                corrected[index] = first
            }
        }
        return if (corrected == null) this else copy(expression = expression.copy(notes = corrected))
    }
}

@Serializable
data class TrackSettings(
    val lengthOverride: Int? = null,
    val volume: Float = .5f,
    // Stored rate IDs: 1/8, 1/16, 1/16T, 1/32, 1/32T, 1/64, 1/4, 1/4T, 1/8T, 1/64T.
    val ratchetRate: Int = 0,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val livePads: Map<Int, LivePadAssignment> = emptyMap(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val drumPad: DrumAxes? = null,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val ratchetArmed: Boolean = false,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val randomArmed: Boolean = false
) {
    init {
        require(volume in 0f..1f)
        require(ratchetRate in 0..9)
        require(livePads.keys.all { it in 0..1 })
        require(lengthOverride == null || lengthOverride in 1..Patch.STEPS)
    }

    fun mixerGain(): Float = mixerGain(volume)

    fun effectiveLength(globalSteps: Steps): Int = minOf(lengthOverride ?: globalSteps.value, globalSteps.value)

    companion object {
        // Noon is unity. Full clockwise is +6 dB (10^(6/20)).
        fun mixerGain(volume: Float): Float = if (volume <= .5f) volume * 2f else 1f + (volume * 2f - 1f) * .9952623f
    }
}

@Serializable
data class DrumAxes(
    val x: Int,
    val y: Int
) {
    fun availableIn(settings: List<Setting>): Boolean =
        x != y &&
            settings.any { it.hIndex == x || it.vIndex == x } &&
            settings.any { it.hIndex == y || it.vIndex == y }
}

// Pitch is parameter zero on all six drums, even if an older file reordered the pages.
fun TrackSettings.drumAxes(settings: List<Setting>): DrumAxes? =
    drumPad?.takeIf { it.availableIn(settings) }
        ?: settings.firstOrNull { it.hIndex == 0 }?.let { DrumAxes(it.hIndex, it.vIndex) }

@Serializable
data class LivePadAssignment(
    val x: Int,
    val y: Int?
)

/** Two-LFO presets used nine sync divisions. Preserve their actual musical periods. */
object LfoListSerializer : KSerializer<List<SharedLfo>> {
    private val delegate = ListSerializer(SharedLfo.serializer())
    override val descriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: List<SharedLfo>) = delegate.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): List<SharedLfo> {
        val saved = delegate.deserialize(decoder)
        require(saved.size == 2 || saved.size == SharedLfo.COUNT)
        val migrated = if (saved.size == 2) {
            saved.map { lfo ->
                if (lfo.sync) lfo.copy(rate = ((lfo.rate * 8).roundToInt() + 1) / 10f) else lfo
            } + List(2) { SharedLfo() }
        } else {
            saved
        }
        return migrated.map { it.withValidRoutes() }
    }
}

@Serializable
data class StepExpression(
    // Preserve the amplitude of older presets that omitted this field.
    val velocities: List<Int> = List(Patch.CHANNELS * Patch.STEPS) { 100 },
    // -1 follows the original voice pitch/chord, preserving legacy presets.
    val notes: List<Int> = List(2 * Patch.STEPS) { -1 },
    val synthChords: List<List<Int>> = List(Patch.STEPS) { emptyList() },
    val bassChords: List<List<Int>> = List(Patch.STEPS) { emptyList() },
    // Percentage-point offsets from each drum's main pitch; legacy steps are unchanged.
    val drumPitchOffsets: List<Int> = List(6 * Patch.STEPS) { 0 },
    val drumSemitones: Map<Int, Int> = emptyMap()
) {
    companion object {
        const val DEFAULT_VELOCITY = 75

        fun initial(): StepExpression = StepExpression(
            velocities = List(Patch.CHANNELS * Patch.STEPS) { DEFAULT_VELOCITY }
        )
    }

    // Only withVelocity creates this list. Its baseline is a fully validated, deeply immutable
    // expression with plain persistent gains, so successive edits never retain a chain of copies.
    private class EditedGains(
        val values: PersistentList<Int>,
        val baseline: StepExpression
    ) : AbstractList<Int>() {
        override val size: Int get() = values.size
        override fun get(index: Int): Int = values[index]

        fun matches(value: StepExpression): Boolean =
            baseline.notes === value.notes &&
                baseline.synthChords === value.synthChords &&
                baseline.bassChords === value.bassChords &&
                baseline.drumPitchOffsets === value.drumPitchOffsets &&
                baseline.drumSemitones === value.drumSemitones
    }

    init {
        if (velocities !is EditedGains || !velocities.matches(this)) validate()
    }

    private fun validate() {
        require(drumSemitones.all { (index, pitch) -> index in 0 until 6 * Patch.STEPS && pitch in -24..24 })
        require(drumPitchOffsets.size == 6 * Patch.STEPS && drumPitchOffsets.all { it in -100..100 })
        require(velocities.size == Patch.CHANNELS * Patch.STEPS && velocities.all { it in 0..100 })
        require(notes.size == 2 * Patch.STEPS)
        for (step in 0 until Patch.STEPS) {
            val bass = notes[step]
            val synth = notes[Patch.STEPS + step]
            require(bass == -1 || bass in 24..96)
            require(synth == -1 || synth in Synth.LOWEST_MIDI_NOTE..Synth.HIGHEST_MIDI_NOTE)
        }
        require(
            bassChords.size == Patch.STEPS &&
                bassChords.all { chord ->
                    chord.size <= 4 &&
                        (chord.size < 2 || chord.distinct().size == chord.size) &&
                        chord.all { it in 24..96 }
                }
        )
        require(synthChords.size == Patch.STEPS)
        require(
            synthChords.all { chord ->
                chord.size <= 8 &&
                    (chord.size < 2 || chord.distinct().size == chord.size) &&
                    chord.all { it in Synth.LOWEST_MIDI_NOTE..Synth.HIGHEST_MIDI_NOTE }
            }
        )
    }

    fun velocity(channel: Int, step: Int): Int = velocities[channel * Patch.STEPS + step]

    fun drumPitchOffset(channel: Int, step: Int): Int = drumPitchOffsets[channel * Patch.STEPS + step]

    fun drumSemitone(channel: Int, step: Int): Int = drumSemitones[channel * Patch.STEPS + step] ?: 0

    fun note(channel: Int, step: Int): Int = notes[(channel - 6) * Patch.STEPS + step]

    fun synthNotes(step: Int): List<Int> = synthChords[step].ifEmpty {
        note(7, step).takeIf { it >= 0 }?.let { listOf(it) } ?: emptyList()
    }

    fun bassNotes(step: Int): List<Int> = bassChords[step].ifEmpty {
        note(6, step).takeIf { it >= 0 }?.let { listOf(it) } ?: emptyList()
    }

    fun pitchedNotes(channel: Int, step: Int): List<Int> =
        if (channel == 6) bassNotes(step) else synthNotes(step)

    fun withPitchedNotes(channel: Int, step: Int, pitches: List<Int>): StepExpression =
        if (channel == 6) withBassNotes(step, pitches) else withSynthNotes(step, pitches)

    fun withBassNotes(step: Int, pitches: List<Int>): StepExpression {
        require(step in 0 until Patch.STEPS && pitches.all { it in 24..96 })
        val chord = pitches.distinct().take(4)
        return copy(
            notes = notes.mapIndexed { i, old -> if (i == step) chord.firstOrNull() ?: -1 else old },
            bassChords = bassChords.mapIndexed { i, old ->
                if (i == step) chord.takeIf { it.size > 1 } ?: emptyList() else old
            }
        )
    }

    fun withSynthNotes(step: Int, pitches: List<Int>): StepExpression {
        require(step in 0 until Patch.STEPS && pitches.all { it in Synth.LOWEST_MIDI_NOTE..Synth.HIGHEST_MIDI_NOTE })
        val chord = pitches.distinct().take(8)
        return copy(
            notes = notes.mapIndexed { i, old ->
                if (i == Patch.STEPS + step) chord.firstOrNull() ?: -1 else old
            },
            synthChords = synthChords.mapIndexed { i, old ->
                if (i == step) chord.takeIf { it.size > 1 } ?: emptyList() else old
            }
        )
    }

    fun withVelocity(channel: Int, step: Int, value: Int): StepExpression {
        require(channel in 0 until Patch.CHANNELS && step in 0 until Patch.STEPS)
        val index = channel * Patch.STEPS + step
        val gain = value.coerceIn(0, 100)
        if (velocities[index] == gain) return this
        val edited = velocities as? EditedGains
        if (edited != null && edited.matches(this)) {
            return copy(velocities = EditedGains(edited.values.set(index, gain), edited.baseline))
        }
        val gains = (edited?.values ?: velocities.toPersistentList()).set(index, gain)
        val frozen = copy(
            velocities = gains,
            notes = notes.toPersistentList(),
            synthChords = synthChords.map { it.toPersistentList() }.toPersistentList(),
            bassChords = bassChords.map { it.toPersistentList() }.toPersistentList(),
            drumPitchOffsets = drumPitchOffsets.toPersistentList(),
            drumSemitones = drumSemitones.toPersistentMap()
        )
        return frozen.copy(velocities = EditedGains(gains, frozen))
    }

    fun withNote(channel: Int, step: Int, note: Int): StepExpression {
        require(channel in 6..7 && step in 0 until Patch.STEPS)
        if (channel == 7) {
            require(note == -1 || note in Synth.LOWEST_MIDI_NOTE..Synth.HIGHEST_MIDI_NOTE)
            return withSynthNotes(step, if (note >= 0) listOf(note) else emptyList())
        }
        require(note == -1 || note in 24..96)
        return withBassNotes(step, if (note >= 0) listOf(note) else emptyList())
    }

    fun pastePage(source: StepExpression, sourcePage: Int, destinationPage: Int): StepExpression {
        require(sourcePage in 0..3 && destinationPage in 0..3)
        fun sourceIndex(index: Int): Int =
            (index / Patch.STEPS) * Patch.STEPS + sourcePage * Patch.PAGE_STEPS + index % Patch.PAGE_STEPS
        fun inDestination(index: Int): Boolean = (index % Patch.STEPS) / Patch.PAGE_STEPS == destinationPage
        return copy(
            drumSemitones = drumSemitones.filterKeys { !inDestination(it) } + source.drumSemitones
                .filterKeys { (it % Patch.STEPS) / Patch.PAGE_STEPS == sourcePage }
                .mapKeys { (index, _) -> index + (destinationPage - sourcePage) * Patch.PAGE_STEPS },
            drumPitchOffsets = drumPitchOffsets.mapIndexed { i, old ->
                if (inDestination(i)) source.drumPitchOffsets[sourceIndex(i)] else old
            },
            velocities = velocities.mapIndexed { i, old ->
                if (inDestination(i)) source.velocities[sourceIndex(i)] else old
            },
            notes = notes.mapIndexed { i, old -> if (inDestination(i)) source.notes[sourceIndex(i)] else old },
            synthChords = synthChords.mapIndexed { i, old ->
                if (inDestination(i)) source.synthChords[sourceIndex(i)] else old
            },
            bassChords = bassChords.mapIndexed { i, old ->
                if (inDestination(i)) source.bassChords[sourceIndex(i)] else old
            }
        )
    }
}

@Serializable
data class Synth(
    @Serializable(with = SynthValuesSerializer::class)
    val values: List<Float> = SynthControls.parameters.map { it.default },
    val notes: List<Int> = emptyList(),
    val hold: Boolean = false,
    val octave: Int = 0,
    val lastNote: Int = 48
) {
    companion object {
        const val LOWEST_MIDI_NOTE = 24
        const val HIGHEST_MIDI_NOTE = 96
    }

    init {
        require(values.size == SynthControls.parameters.size && values.all { it.isFinite() && it in 0f..1f })
        require(
            notes.size <= 8 &&
                notes.distinct().size == notes.size &&
                notes.all { it in LOWEST_MIDI_NOTE..HIGHEST_MIDI_NOTE }
        )
        require(octave in 0..2)
        require(lastNote in LOWEST_MIDI_NOTE..HIGHEST_MIDI_NOTE)
    }

    fun withValue(index: Int, value: Float): Synth {
        if (index !in values.indices) return this
        val updated = ArrayList(values)
        val bounded = value.coerceIn(0f, 1f)
        updated[index] = if (index == SynthControls.FILTER_ROUTING) SynthControls.filterRouting(bounded) else bounded
        return copy(values = updated)
    }
}

/** Append missing filter controls to older patches without shifting stored IDs. */
object SynthValuesSerializer : KSerializer<List<Float>> {
    private val delegate = ListSerializer(Float.serializer())
    override val descriptor = delegate.descriptor
    override fun serialize(encoder: Encoder, value: List<Float>) = delegate.serialize(encoder, value)
    override fun deserialize(decoder: Decoder): List<Float> =
        SynthControls.withFilterDefaults(delegate.deserialize(decoder))
}

@Serializable
data class SharedLfo(
    val sync: Boolean = true,
    val rate: Float = .5f,
    val wave: Int = 0,
    val routes: List<ModulationRoute> = emptyList(),
    val enabled: Boolean = routes.isNotEmpty(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val seed: Int? = null
) {
    init {
        require(seed == null || seed in 1..COUNT)
        require(rate.isFinite() && rate in 0f..1f && wave in 0..4)
        require(routes.size <= 64)
        require(routes.map { it.channel to it.parameter }.distinct().size == routes.size)
        val assignedSlots = routes.filter { it.slot != null }.map { it.channel to it.slot }
        require(assignedSlots.distinct().size == assignedSlots.size)
    }

    // Keep in sync with updateLfoRate in performance_bridge.cpp.
    fun freeHz(index: Int): Double = when {
        index == 3 -> .01 + 4.99 * rate
        rate <= .667f -> .01 + 15.99 * (rate / .667f)
        else -> 16.0 * 2.5.pow((rate - .667f) / (1f - .667f).toDouble())
    }

    internal inline fun withValidRoutes(remove: (ModulationRoute) -> Boolean = { false }): SharedLfo {
        if (routes.none { remove(it) || !LfoDestinations.supports(it.channel, it.parameter) }) return this
        return copy(routes = routes.filter { !remove(it) && LfoDestinations.supports(it.channel, it.parameter) })
    }

    companion object {
        const val COUNT = 4
        const val DESTINATION_SLOTS = 12
        const val DELAY_SEND = 61
        const val REVERB_SEND = 62
        const val EFFECT_FIRST = 64
        const val SAT_DRIVE = 76
        const val SAT_MIX = 77
        const val SAT_OUTPUT_TRIM = 78
        const val SAT_SEND = 79
        const val RATCHET_RATE = 80
        const val MODAL_SEND = 81
        const val MODAL_TUNE = 82
        const val MODAL_BODY = 83
        const val MODAL_DECAY = 84
        const val MODAL_RETURN = 85
        const val MODAL_ECHO = 86
        const val EFFECT_LAST = MODAL_ECHO

        val divisions = listOf(
            "4 patterns", "4 bars", "2 bars", "1 bar", "1/2", "1/4", "1/8", "1/16", "1/32", "1/64", "1/128"
        )

        // The first duration follows four repetitions of the current pattern (steps / 4 beats each).
        val beats = floatArrayOf(0f, 16f, 8f, 4f, 2f, 1f, .5f, .25f, .125f, .0625f, .03125f)

        fun divisionIndices(steps: Int): List<Int> = divisions.indices.filter { it == 0 || beats[it] <= steps }

        // Keep stored waveform IDs compatible with existing presets; Sine uses the new ID 4.
        val waveIds = listOf(4, 0, 1, 2, 3)
        val waves = listOf("Sine", "Saw", "Ramp", "Square", "S & H")
    }
}

/** Current destinations shared by the picker, preset loading and engine delivery. */
object LfoDestinations {
    val voiceTargets: List<List<Pair<Int, String>>> by lazy {
        val channels = defaultPatch().channels
        List(8) { targetChannel ->
            if (targetChannel == 7) {
                buildList {
                    repeat(3) { osc ->
                        val offset = osc * 11
                        val name = "OSC${osc + 1}"
                        add(offset + 1 to "$name Pitch")
                        add(offset + 4 to "$name PWM")
                        add(offset to "$name Morph")
                        add(offset + 6 to "$name Fold")
                    }
                    add(33 to "F1 Cutoff")
                    add(34 to "F1 Reso")
                    add(36 to "F2 Cutoff")
                    add(37 to "F2 Reso")
                    add(19 to "OSC2 FM")
                    add(30 to "OSC3 FM")
                    add(63 to "Pan")
                }
            } else if (targetChannel == 6) {
                BassControls.modulationTargets
            } else {
                channels[targetChannel].settings
                    .flatMap { listOf(it.hIndex to it.hText, it.vIndex to it.vText) }
                    .distinctBy { it.first } + (63 to "Pan")
            }
        }.map { it + (SharedLfo.RATCHET_RATE to "Ratchet Rate") }
    }

    fun isVoiceParameter(parameter: Int): Boolean =
        parameter < SharedLfo.EFFECT_FIRST || parameter in SharedLfo.SAT_SEND..SharedLfo.MODAL_SEND

    fun supports(channel: Int, parameter: Int): Boolean {
        if (channel !in voiceTargets.indices) return false
        return parameter in SharedLfo.DELAY_SEND..SharedLfo.EFFECT_LAST ||
            voiceTargets[channel].any { it.first == parameter }
    }
}

@Serializable
data class ModulationRoute(
    val channel: Int,
    val parameter: Int,
    val depth: Float = 0f,
    val slot: Int? = null,
    val enabled: Boolean = true
) {
    init {
        require(channel in 0..7 && parameter in 0..SharedLfo.EFFECT_LAST && depth.isFinite() && depth in -1f..1f)
        require(channel != 7 || LfoDestinations.supports(channel, parameter))
        require(slot == null || slot in 0 until SharedLfo.DESTINATION_SLOTS)
    }
}

data class SynthControl(
    val label: String,
    val default: Float,
    val kind: String = "%"
)

object SynthControls {
    const val OSC_SIZE = 11
    const val FILTER = 33
    const val AMP = 39
    const val ENVELOPE = 43
    const val GAIN = 47
    const val GLIDE = 49
    const val FILTER2_TYPE = 50
    const val FILTER2_DRIVE = 51
    const val FILTER2_TRACK = 52
    const val FILTER_ROUTING = 53
    const val FILTER1_SATURATION = 54

    fun filterRouting(value: Float): Float = (value * 2).roundToInt().coerceIn(0, 2) / 2f

    fun withFilterDefaults(values: List<Float>): List<Float> =
        if (values.size == 50 || values.size == 53 || values.size == 54) {
            values + parameters.drop(values.size).map { it.default }
        } else {
            values
        }

    val parameters: List<SynthControl> = buildList {
        repeat(3) { osc ->
            addAll(
                listOf(
                    SynthControl("Morph", 2f / 3f, "wave"),
                    SynthControl("Tune", .5f, "note"),
                    SynthControl("Fine", .5f, "cent"),
                    SynthControl("Level", if (osc == 0) 1f else 0f),
                    SynthControl("Pulse width", .5f),
                    SynthControl("Waveshape", 0f),
                    SynthControl("Wavefold", 0f),
                    SynthControl("Sync", 0f, "switch"),
                    SynthControl("FM", 0f),
                    SynthControl("Ring", 0f),
                    SynthControl("Source", 0f, "source")
                )
            )
        }
        repeat(2) {
            add(SynthControl("Cutoff", .85f, "hz"))
            add(SynthControl("Resonance", .1f))
            add(SynthControl("Env mod", .5f, "bipolar"))
        }
        repeat(2) {
            add(SynthControl("Attack", .22f, "attack"))
            add(SynthControl("Decay", .5f, "decay"))
            add(SynthControl("Sustain", .7f, "sustain"))
            add(SynthControl("Release", .45f, "release"))
        }
        add(SynthControl("Gain", .8f))
        // Retain the unused Gate slot so stored presets and Glide's index stay compatible.
        add(SynthControl("Gate", .75f, "gate"))
        add(SynthControl("Glide", 0f, "ms"))
        add(SynthControl("Type", .3f, "filterType"))
        add(SynthControl("Drive", 0f))
        add(SynthControl("Key track", 0f))
        add(SynthControl("Route", .5f, "filterRouting"))
        add(SynthControl("Saturation", 1f / 3f, "saturation"))
    }
}

fun defaultSynthChannel(): Channel = Channel("syn", emptyList(), 0, Pan(.5f))
