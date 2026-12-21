package atrapos.dmach.playback

import androidx.annotation.Size
import atrapos.dmach.data.BassPitch
import atrapos.dmach.data.BassSynth
import atrapos.dmach.data.Channel
import atrapos.dmach.data.Effects
import atrapos.dmach.data.FocusEffect
import atrapos.dmach.data.LfoDestinations
import atrapos.dmach.data.ModalControls
import atrapos.dmach.data.ModulationRoute
import atrapos.dmach.data.Pan
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Performance
import atrapos.dmach.data.Position
import atrapos.dmach.data.Setting
import atrapos.dmach.data.SharedLfo
import atrapos.dmach.data.StepExpression
import atrapos.dmach.data.StepParameterChange
import atrapos.dmach.data.Steps
import atrapos.dmach.data.Swing
import atrapos.dmach.data.mutedSequence
import atrapos.dmach.util.logSequence
import kotlin.math.abs
import kotlin.math.roundToInt
import net.simno.kortholt.Kortholt

class PureData(
    internal val player: Kortholt.Player
) {
    // Only the synchronous recall sender stages messages. Other threads still
    // address the current patch while the replacement is being prepared.
    internal val staged = ThreadLocal<PresetBatch>()
    private val kortholt: Kortholt.Player get() = staged.get() ?: player

    private var sentSequence: IntArray? = null
    private var sentOccupied: IntArray? = null
    private var sequenceSource: List<Int>? = null
    private data class SentStepExpression(
        val velocity: Int,
        val note: Int,
        val drumPitch: Int,
        val drumSemitone: Int,
        val chord: List<Int>
    )

    private val sentExpression = arrayOfNulls<SentStepExpression>(Patch.CHANNELS * Patch.STEPS)
    private var expressionInitialized = false

    // Repository expressions are immutable snapshots. Targeted sends invalidate
    // this shortcut because they may leave other differences unsynchronized.
    private var sentFullExpression: StepExpression? = null
    private class SentLfo(
        val config: SharedLfo,
        val routes: List<ModulationRoute>
    )

    private val sentLfos = arrayOfNulls<SentLfo>(SharedLfo.COUNT)
    private val sentReverbSends = FloatArray(Patch.CHANNELS) { Float.NaN }
    private val sentSatSends = FloatArray(Patch.CHANNELS) { Float.NaN }
    private val sentDelaySends = FloatArray(Patch.CHANNELS) { Float.NaN }
    private val sentModalSends = FloatArray(Patch.CHANNELS) { Float.NaN }
    private var sentChannels: List<Channel>? = null
    private var sentModal: ModalControls? = null
    private var modalBypassed = false
    private var sentEffects: List<Float>? = null
    private var sentEffectsSource: Effects? = null
    private var sentEffectsTempo = 0
    private val channelNames = listOf("bd", "sd", "cp", "tt", "cb", "hh", "bas", "syn")

    // Shared destinations sum across lanes within each generator.
    @Synchronized
    internal fun modalReturnModulated(): Boolean {
        if (modalBypassed) return false
        return sentLfos.any { sent ->
            if (sent == null || !sent.config.enabled) return@any false
            sent.routes.fold(0f) { sum, route ->
                if (route.parameter == SharedLfo.MODAL_RETURN) sum + route.depth else sum
            } != 0f
        }
    }

    // Estimate the longest possible repeat from the controls sent to Pd. Only
    // the export warning uses this bound. Never trim or extend audio based on it.
    @Synchronized
    internal fun modalEchoWindowSeconds(bpm: Int): Double {
        val modal = sentModal ?: return 0.0
        if (modalBypassed) return 0.0
        var hasSend = sentModalSends.any { it > 0f }
        val hasReturn = modal.returnLevel > 0f || modalReturnModulated()
        var echoRouted = false
        var echoRange = 0f
        var tuneRange = 0f
        for (sent in sentLfos) {
            if (sent == null || !sent.config.enabled) continue
            var echoDepth = 0f
            var tuneDepth = 0f
            for (route in sent.routes) {
                val depth = route.depth
                when (route.parameter) {
                    SharedLfo.MODAL_SEND -> hasSend = true
                    SharedLfo.MODAL_TUNE -> tuneDepth += depth
                    SharedLfo.MODAL_ECHO -> {
                        echoRouted = true
                        echoDepth += depth
                    }
                }
            }
            echoRange += abs(echoDepth)
            tuneRange += abs(tuneDepth)
        }
        if (!hasSend || !hasReturn) return 0.0
        val step = if (echoRouted) {
            (modal.echo + 24f * echoRange).roundToInt()
        } else {
            24 - (modal.tune - 255f * tuneRange).roundToInt()
        }
        return modal.requestedEchoSeconds(bpm, step.coerceIn(0, 24)).coerceAtMost(8.0)
    }

    @Synchronized
    fun exportControlSummary(): String {
        val hh = channelNames.indexOf("hh")
        return "sentHhSat=${sentSatSends[hh]} sentHhModal=${sentModalSends[hh]} " +
            "sentMasterSatBypass=${sentEffectsSource?.saturation?.bypassed} sentModal=$sentModal"
    }

    private fun performance(vararg values: Number) = kortholt.sendList("dmach-performance", *values)

    private fun sendAxis(channel: Int, parameter: Int, value: Float) {
        val sink = kortholt
        if (sink is AxisSink) {
            sink.sendAxis(channel, parameter, value)
        } else {
            sink.sendList("dmach-performance", 0, channel, parameter, value)
        }
    }

    fun liveDrumHit(channel: Int, semitone: Int) = NativeSequencer.liveDrumHit(channel, semitone)
    fun drumHit(channel: Int, command: Int, semitone: Int = 0): Long =
        NativeSequencer.drumHit(channel, command, semitone)

    fun changeMixerGain(channel: Int, gain: Float) = kortholt.sendFloat("${channelNames[channel]}vol", gain)

    fun changeTrackLength(channel: Int, length: Int?) = performance(35, channel, length ?: 0)

    internal fun changeRandomArms(value: Performance) {
        var mask = 0
        value.tracks.forEachIndexed { index, track ->
            if (track.randomArmed) mask = mask or (1 shl index)
        }
        performance(47, mask)
    }

    // History is a live edit. Keep the clock, held voices and effect tails running.
    internal fun restoreEdit(previous: Patch, patch: Patch, singleCell: Int = -1) = editSequence {
        val old = previous.performance
        val next = patch.performance
        var randomArmsChanged = false
        next.tracks.forEachIndexed { index, track ->
            val prior = old.tracks[index]
            if (prior.randomArmed != track.randomArmed) randomArmsChanged = true
            if (prior.volume != track.volume) changeMixerGain(index, track.mixerGain())
            if (prior.ratchetRate != track.ratchetRate) {
                performance(35, index, track.lengthOverride ?: 0, track.ratchetRate)
            } else if (prior.lengthOverride != track.lengthOverride) {
                changeTrackLength(index, track.lengthOverride)
            }
        }
        if (randomArmsChanged) changeRandomArms(next)
        if (singleCell >= 0) {
            changeEditedStep(old.expression, next.expression, singleCell / Patch.STEPS, singleCell % Patch.STEPS)
        } else if (next.expression != old.expression) {
            changeExpression(next.expression)
        }
        if (patch.sequence != previous.sequence) changeSequence(patch.mutedSequence(), patch.sequence)
        if (patch.steps != previous.steps) changeSteps(patch.steps)
        if (patch.swing != previous.swing) changeSwing(patch.swing)
        var sendsChanged = false
        patch.channels.forEachIndexed { index, channel ->
            val prior = previous.channels[index]
            if (channel.pan != prior.pan) changePan(channel.name, channel.pan)
            if (channel.plateauSend != prior.plateauSend ||
                channel.delaySend != prior.delaySend ||
                channel.saturationSend != prior.saturationSend ||
                channel.modalSend != prior.modalSend
            ) {
                sendsChanged = true
            }
            channel.settings.forEachIndexed { pad, setting ->
                val oldSetting = prior.settings.getOrNull(pad)
                if (setting != oldSetting) changeSetting(channel.name, setting, oldSetting?.position)
            }
        }
        if (patch.tempo != previous.tempo) {
            changeTempoAndEffects(patch)
        } else if (sendsChanged || patch.effects != previous.effects) {
            changeEffects(patch)
        }
        if (next.bass.independentBands != old.bass.independentBands) changeBassBands(next.bass)
        next.bass.values.forEachIndexed { id, value ->
            if (value != old.bass.values[id]) changeBassParameter(id, value)
        }
        if (next.synth.lastNote != old.synth.lastNote) changeSynthFallback(next.synth.lastNote)
        next.synth.values.forEachIndexed { id, value ->
            if (value != old.synth.values[id]) changeSynthParameter(id, value)
        }
        next.lfos.forEachIndexed { index, lfo ->
            if (lfo != old.lfos[index]) changeLfo(index, lfo)
        }
    }

    fun changePerformance(value: Performance) {
        value.tracks.forEachIndexed { channel, track ->
            // Full recall also seeds the ratchet base rate. Gestures never restore a UI snapshot.
            performance(35, channel, track.lengthOverride ?: 0, track.ratchetRate)
            changeMixerGain(channel, track.mixerGain())
        }
        changeRandomArms(value)
        performance(11)
        changeExpression(value.expression)
        sendSynthSound(value.synth.values)
        sendBassSound(value.bass)
        recallLfos(value.lfos)
        // Legacy latch fields remain in presets, but are no longer restored for playback.
        changeSynthFallback(value.synth.lastNote)
    }

    internal fun sendSynthSound(values: List<Float>) {
        // OSC 1 has no source, OSC 2 has a fixed source, and legacy Gate is disconnected.
        values.forEachIndexed { id, value ->
            if (id !in 7..10 && id != 21 && id != 48) changeSynthParameter(id, value)
        }
    }

    fun changeSynthParameter(index: Int, value: Float) = sendAxis(7, index, value)
    fun changeSynthFallback(note: Int) = performance(23, note)
    fun synthNotes(notes: List<Int>, held: Boolean) =
        performance(if (held) 2 else 3, *notes.toTypedArray())
    fun releaseBassPad() = performance(26, -1)

    internal fun changeBassBands(bass: BassSynth) =
        kortholt.sendFloat("dmbb-independent-bands", if (bass.independentBands) 1f else 0f)

    // Keep all 65 stored values. Command 29 accepts only livePadParameter(6, id)
    // mappings. Pitch comes from the separate XY controls.
    internal fun sendBassSound(bass: BassSynth) {
        changeBassBands(bass)
        val values = bass.values
        for (id in 1..36) changeBassParameter(id, values[id])
        for (id in 40..44) changeBassParameter(id, values[id])
        changeBassParameter(48, values[48])
        changeBassParameter(49, values[49])
        changeBassParameter(53, values[53])
        changeBassParameter(64, values[64])
    }

    fun changeBassParameter(index: Int, value: Float) = performance(29, index, value)
    fun bassNotes(notes: List<Int>) = performance(28, *notes.takeLast(8).toTypedArray())
    fun bassTouches(positions: List<Position?>) = performance(
        32,
        *positions.take(4).flatMapIndexed { id, position ->
            if (position == null) {
                emptyList()
            } else {
                listOf<Number>(
                    id,
                    BassPitch.LOWEST_MIDI_NOTE + BassPitch.index(BassPitch.toPadPosition(position.x)),
                    1f // Fretboard touches use full level; channel Gain controls volume.
                )
            }
        }.toTypedArray()
    )
    fun recordLiveNotes(channel: Int, notes: List<Int>, soundingNotes: List<Int>, overdub: Boolean): List<Int> {
        // Audition both controls, but only capture pitches owned by this attack.
        val sounding = soundingNotes.toIntArray()
        var owned = 0
        sounding.forEachIndexed { index, note -> if (note in notes) owned = owned or (1 shl index) }
        return NativeSequencer.recordLiveNotes(channel, sounding, owned, overdub).toList()
    }

    fun bassPerformance(hold: Boolean, sustain: Boolean) = performance(33, if (hold) 1 else 0, if (sustain) 1 else 0)
    fun drumMuted(channel: Int, muted: Boolean) = performance(39, channel, if (muted) 1 else 0)
    fun bassMuted(muted: Boolean) = performance(30, if (muted) 1 else 0)
    fun synthPolyphony(fourNotes: Boolean) = performance(4, if (fourNotes) 4 else 8)
    fun synthMuted(muted: Boolean) = performance(12, if (muted) 1 else 0)
    fun suspendSynth(suspended: Boolean) = performance(13, if (suspended) 1 else 0)
    fun pauseForLifecycle(paused: Boolean) = performance(46, if (paused) 1 else 0)
    fun monitorFocus(granted: Boolean) = performance(44, if (granted) 1 else 0)

    @Synchronized
    fun changeLfo(index: Int, lfo: SharedLfo) = sendLfo(index, lfo, recall = false)

    @Synchronized
    fun recallLfos(lfos: List<SharedLfo>) {
        require(lfos.size == sentLfos.size)
        if (lfos.indices.all { sentLfos[it]?.config == lfos[it] }) return
        // The last slot commits the set. Never cache a partial delivery as live.
        try {
            lfos.forEachIndexed { index, lfo -> sendLfo(index, lfo, recall = true) }
        } catch (error: Exception) {
            sentLfos.fill(null)
            throw error
        }
    }

    private fun sendLfo(index: Int, lfo: SharedLfo, recall: Boolean) {
        require(index in sentLfos.indices)
        val previous = sentLfos[index]
        if (!recall && previous?.config == lfo) return
        val routes = if (previous != null && previous.config.routes == lfo.routes) {
            previous.routes
        } else {
            lfo.routes.filter { it.enabled && it.depth != 0f && LfoDestinations.supports(it.channel, it.parameter) }
                .sortedBy { it.channel * (SharedLfo.EFFECT_LAST + 1) + it.parameter }
                .map { if (it.slot == null) it else it.copy(slot = null) }
        }
        val seed = lfo.seed ?: (index + 1)
        val sync = if (lfo.sync) 1 else 0
        // Invalidate before sending so a failed update falls back to a complete snapshot.
        sentLfos[index] = null
        if (!recall &&
            previous != null &&
            previous.config.enabled == lfo.enabled &&
            (previous.config.seed ?: (index + 1)) == seed &&
            previous.routes == routes
        ) {
            val config = previous.config
            if (config.sync != lfo.sync || config.rate != lfo.rate || config.wave != lfo.wave) {
                performance(40, index, sync, lfo.rate, lfo.wave)
            }
        } else {
            val parameters = buildList<Number> {
                add(sync)
                add(lfo.rate)
                add(lfo.wave)
                add(if (lfo.enabled) 1 else 0)
                if (recall || seed != index + 1) add(seed)
                for (route in routes) {
                    add(route.channel)
                    add(route.parameter)
                    add(route.depth)
                }
            }
            val command = when {
                recall -> 42
                seed == index + 1 -> 27
                else -> 41
            }
            performance(command, index, *parameters.toTypedArray())
        }
        sentLfos[index] = SentLfo(lfo, routes)
    }

    @Synchronized
    fun invalidateSequence() {
        // A reopened patch also needs its LFO/effects state initialized again.
        sentSequence = null
        sentOccupied = null
        sequenceSource = null
        sentExpression.fill(null)
        expressionInitialized = false
        sentFullExpression = null
        sentLfos.fill(null)
        sentReverbSends.fill(Float.NaN)
        sentDelaySends.fill(Float.NaN)
        sentSatSends.fill(Float.NaN)
        sentModalSends.fill(Float.NaN)
        sentChannels = null
        sentModal = null
        sentEffects = null
        sentEffectsSource = null
    }

    fun startPlayback() {
        kortholt.sendBang("play")
    }

    fun stopPlayback() {
        kortholt.sendBang("stop")
    }

    fun rewindSequencer() {
        kortholt.sendBang("dmach-rewind")
    }

    @Synchronized
    fun changeSequence(@Size(192) sequence: List<Int>, occupied: List<Int> = sequence) {
        require(sequence.size == Patch.GROUPS * Patch.STEPS)
        require(occupied.size == sequence.size)
        sequenceSource = null
        val previous = sentSequence
        val sent = previous ?: IntArray(sequence.size)
        val previousOccupied = sentOccupied
        val occupancy = previousOccupied ?: IntArray(sequence.size)
        var changed = previous == null
        for (step in 0 until Patch.STEPS) {
            for (group in 0 until Patch.GROUPS) {
                val index = group * Patch.STEPS + step
                val audibleChanged = previous == null || sent[index] != sequence[index]
                if (audibleChanged || previousOccupied == null || occupancy[index] != occupied[index]) {
                    performance(22, group, step, occupied[index], sequence[index])
                    occupancy[index] = occupied[index]
                }
                if (audibleChanged) {
                    changed = true
                    sent[index] = sequence[index]
                }
            }
        }
        sentSequence = sent
        sentOccupied = occupancy
        sequenceSource = occupied
        if (changed) logSequence("PureData", sequence)
    }

    @Synchronized
    fun changeMutedLane(patch: Patch, channel: Int) {
        val sent = sentSequence
        if (sequenceSource !== patch.sequence || sent == null || sentOccupied == null) {
            changeSequence(patch.mutedSequence(), patch.sequence)
            return
        }
        sequenceSource = null
        val start = Patch.sequenceIndex(channel, 0)
        val mask = Patch.sequenceMask(channel)
        val muted = channel in patch.mutedChannels
        for (step in 0 until Patch.STEPS) {
            val index = start + step
            val occupied = patch.sequence[index]
            val bits = if (muted) sent[index] and mask.inv() else sent[index] or (occupied and mask)
            if (bits != sent[index]) {
                performance(22, start / Patch.STEPS, step, occupied, bits)
                sent[index] = bits
            }
        }
        sequenceSource = patch.sequence
    }

    @Synchronized
    fun changeSingleStep(before: Patch, patch: Patch, channel: Int, step: Int) = editSequence {
        changeEditedStep(before.performance.expression, patch.performance.expression, channel, step)
        val sent = sentSequence
        val occupancy = sentOccupied
        if (sequenceSource !== before.sequence ||
            before.mutedChannels != patch.mutedChannels ||
            sent == null ||
            occupancy == null
        ) {
            changeSequence(patch.mutedSequence(), patch.sequence)
            return@editSequence
        }
        // Only the edited lane can change. Keep sibling triggers and their mute masks intact.
        val index = Patch.sequenceIndex(channel, step)
        val group = index / Patch.STEPS
        val mask = Patch.sequenceMask(channel)
        val occupied = patch.sequence[index]
        val trigger = if (channel in patch.mutedChannels) 0 else occupied and mask
        val audible = (sent[index] and mask.inv()) or trigger
        if (occupied != occupancy[index] || audible != sent[index]) {
            performance(22, group, step, occupied, audible)
            occupancy[index] = occupied
            sent[index] = audible
        }
        sequenceSource = patch.sequence
    }

    @Synchronized
    fun changeExpression(value: StepExpression) {
        if (value === sentFullExpression) return
        sentFullExpression = null
        for (channel in 0 until Patch.CHANNELS) {
            for (step in 0 until Patch.STEPS) {
                sendStepExpression(value, channel, step)
            }
        }
        expressionInitialized = true
        sentFullExpression = value
    }

    @Synchronized
    fun changeEditedStep(before: StepExpression, value: StepExpression, channel: Int, step: Int) {
        if (sentFullExpression !== before) {
            changeExpression(value)
            return
        }
        if (before === value) return
        sentFullExpression = null
        sendStepExpression(value, channel, step)
        sentFullExpression = value
    }

    @Synchronized
    fun changePaintedSteps(before: StepExpression, value: StepExpression, changes: List<StepParameterChange>) {
        if (sentFullExpression !== before) {
            changeExpression(value)
            return
        }
        if (before === value) return
        val first = changes.first()
        if (changes.all { it.channel == first.channel && it.step == first.step }) {
            changeEditedStep(before, value, first.channel, first.step)
            return
        }
        // Match the channel-major order of a full refresh even when the drag runs backwards.
        val masks = LongArray(Patch.CHANNELS)
        for (change in changes) {
            masks[change.channel] = masks[change.channel] or (1L shl change.step)
        }
        sentFullExpression = null
        for (channel in masks.indices) {
            var bits = masks[channel]
            while (bits != 0L) {
                sendStepExpression(value, channel, bits.countTrailingZeroBits())
                bits = bits and (bits - 1)
            }
        }
        sentFullExpression = value
    }

    @Synchronized
    fun changeStepExpressions(value: StepExpression, changes: List<StepParameterChange>) {
        if (!expressionInitialized) {
            changeExpression(value)
            return
        }
        if (changes.isEmpty()) return
        sentFullExpression = null
        if (changes.size == 1) {
            val change = changes[0]
            sendStepExpression(value, change.channel, change.step)
            return
        }
        // Both parameters share command 18; send each affected step only once.
        for ((channel, step) in changes.map { it.channel to it.step }.distinct()) {
            sendStepExpression(value, channel, step)
        }
    }

    private fun sendStepExpression(value: StepExpression, channel: Int, step: Int) {
        require(channel in 0 until Patch.CHANNELS && step in 0 until Patch.STEPS)
        val index = channel * Patch.STEPS + step
        val previous = sentExpression[index]
        val velocity = value.velocity(channel, step)
        val note = if (channel >= 6) value.note(channel, step) else -1
        val pitch = if (channel < 6) value.drumPitchOffset(channel, step) else 0
        val semitone = if (channel < 6) value.drumSemitone(channel, step) else 0
        val chord = if (channel >= 6) value.pitchedNotes(channel, step) else emptyList()
        val controlsChanged = previous == null ||
            velocity != previous.velocity ||
            note != previous.note ||
            pitch != previous.drumPitch ||
            semitone != previous.drumSemitone
        val chordChanged = channel >= 6 && (previous == null || chord != previous.chord)
        if (controlsChanged) {
            if (semitone != 0) {
                performance(18, channel, step, velocity / 100f, note, pitch / 100f, semitone)
            } else if (channel < 6) {
                performance(18, channel, step, velocity / 100f, note, pitch / 100f)
            } else {
                performance(18, channel, step, velocity / 100f, note)
            }
        }
        if (chordChanged) {
            performance(if (channel == 6) 34 else 24, step, *chord.toTypedArray())
        }
        // Update only entries actually sent, leaving unrelated bulk differences visible.
        if (controlsChanged || chordChanged) {
            sentExpression[index] = SentStepExpression(velocity, note, pitch, semitone, chord)
        }
    }

    fun changeSetting(channel: String, setting: Setting, previous: Position? = null) {
        val x = when {
            channel == "bas" && setting.hIndex == 0 -> BassPitch.enginePosition(setting.x)
            else -> setting.x
        }
        val y = setting.y
        val instrument = channelNames.indexOf(channel)
        if (previous?.x != setting.x) sendAxis(instrument, setting.hIndex, x)
        if (previous?.y != y) sendAxis(instrument, setting.vIndex, y)
    }

    @Synchronized
    fun changeSend(before: Patch, patch: Patch, index: Int, effect: FocusEffect) {
        if (sentChannels !== before.channels ||
            sentEffectsSource !== patch.effects ||
            sentEffectsTempo != patch.tempo.value
        ) {
            changeEffects(patch)
            return
        }
        val channel = patch.channels[index]
        when (effect) {
            FocusEffect.MODAL -> sendGain(sentModalSends, index, SharedLfo.MODAL_SEND, channel.modalSend)
            FocusEffect.PLATEAU -> sendGain(sentReverbSends, index, SharedLfo.REVERB_SEND, channel.plateauSend)
            FocusEffect.SAT -> sendGain(sentSatSends, index, SharedLfo.SAT_SEND, channel.saturationSend)
            FocusEffect.DELAY -> sendGain(sentDelaySends, index, SharedLfo.DELAY_SEND, channel.delaySend)
        }
        sentChannels = patch.channels
    }

    private fun sendGain(cache: FloatArray, index: Int, parameter: Int, gain: Float) {
        if (cache[index] == gain) return
        sentChannels = null
        sendAxis(index, parameter, gain)
        cache[index] = gain
    }

    @Synchronized
    fun changeEffects(patch: Patch) = sendEffects(patch, includeTempo = false)

    @Synchronized
    fun changeTempoAndEffects(patch: Patch) = sendEffects(patch, includeTempo = true)

    private fun sendEffects(patch: Patch, includeTempo: Boolean) {
        val modal = patch.effects.modal
        if (sentModal != modal) {
            performance(38, modal.model, modal.tune, modal.body, modal.decay, modal.returnLevel, modal.pitch)
            sentModal = modal
        }
        patch.channels.forEachIndexed { index, channel ->
            sendGain(sentModalSends, index, SharedLfo.MODAL_SEND, channel.modalSend)
            sendGain(sentReverbSends, index, SharedLfo.REVERB_SEND, channel.plateauSend)
            sendGain(sentSatSends, index, SharedLfo.SAT_SEND, channel.saturationSend)
            sendGain(sentDelaySends, index, SharedLfo.DELAY_SEND, channel.delaySend)
        }
        sentChannels = patch.channels
        val tempo = patch.tempo.value
        if (!includeTempo &&
            sentEffectsTempo == tempo &&
            sentEffectsSource?.hasSameEngineInputs(patch.effects) == true
        ) {
            sentEffectsSource = patch.effects
            return
        }
        val parameters = patch.effects.engineParameters(tempo)
        if (includeTempo || sentEffects != parameters) {
            sentEffects = null
            sentEffectsSource = null
            if (includeTempo) {
                performance(25, *parameters.toTypedArray(), tempo)
            } else {
                performance(25, *parameters.toTypedArray())
            }
            sentEffects = parameters
        }
        sentEffectsSource = patch.effects
        sentEffectsTempo = tempo
    }

    // Reset clears both the old tails and any input received while changing controls.
    fun clearRecallTails() = kortholt.sendBang("dmach-recall")

    fun cutEffects() {
        kortholt.sendBang("dmach-fx-cut")
    }

    @Synchronized
    fun setEffectBypass(mask: Int) {
        val satBit = FocusEffect.SAT.bypassBit
        // Validate both receivers before changing either bypass state on the live engine.
        editSequence {
            performance(37, if (mask and satBit != 0) 1 else 0)
            kortholt.sendFloat("dmach-fx-bypass", (mask and satBit.inv()).toFloat())
        }
        modalBypassed = mask and FocusEffect.MODAL.bypassBit != 0
    }

    fun changePan(channel: String, pan: Pan) {
        sendAxis(channelNames.indexOf(channel), 63, pan.value)
    }

    fun changeSwing(swing: Swing) {
        kortholt.sendFloat("swing", swing.value / 100f)
    }

    fun changeSteps(steps: Steps) {
        kortholt.sendFloat("steps", steps.value.coerceIn(8, Patch.STEPS).toFloat())
    }
}
