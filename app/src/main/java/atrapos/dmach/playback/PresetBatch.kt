package atrapos.dmach.playback

import atrapos.dmach.data.Patch
import atrapos.dmach.data.mutedSequence
import atrapos.dmach.util.StartupDiagnostics
import net.simno.kortholt.Kortholt

internal interface AxisSink {
    fun sendAxis(channel: Int, parameter: Int, value: Float)
}

internal interface PresetSink {
    fun commitPreset(names: Array<String>, sizes: IntArray, values: FloatArray, edit: Boolean)
}

// A bang has size 0, a scalar -1 and a list its positive length.
// In particular, a one-element list must stay a list.
internal class PresetBatch(
    player: Kortholt.Player
) : Kortholt.Player by player {
    private val names = mutableListOf<String>()
    private val sizes = mutableListOf<Int>()
    private val values = mutableListOf<Float>()

    override fun sendBang(receiver: String) {
        names.add(receiver)
        sizes.add(0)
    }

    override fun sendFloat(receiver: String, x: Float) {
        names.add(receiver)
        sizes.add(-1)
        values.add(x)
    }

    override fun sendList(receiver: String, vararg args: Any) {
        require(args.isNotEmpty())
        names.add(receiver)
        sizes.add(args.size)
        args.forEach { values.add((it as Number).toFloat()) }
    }

    fun commit(sink: PresetSink, edit: Boolean = false) {
        if (names.isNotEmpty()) sink.commitPreset(names.toTypedArray(), sizes.toIntArray(), values.toFloatArray(), edit)
    }
}

// Publish expression, chord and trigger changes under one Pd lock without recalling effects.
internal fun PureData.editSequence(send: PureData.() -> Unit) = commitBatch(edit = true, send = send)

private inline fun PureData.commitBatch(edit: Boolean = false, send: PureData.() -> Unit) {
    // Comparison players send directly. Isolated WAV controls already target a PresetBatch.
    val sink = player as? PresetSink ?: return send()
    synchronized(this) {
        check(staged.get() == null)
        val batch = PresetBatch(player)
        staged.set(batch)
        try {
            send()
            batch.commit(sink, edit)
        } catch (error: Throwable) {
            // The diff caches describe staged values. Retry from a complete snapshot.
            invalidateSequence()
            throw error
        } finally {
            staged.remove()
        }
    }
}

// Do not send full-load resets or rewind when replacing just one playing voice.
internal fun PureData.recallInstrument(patch: Patch, channel: Int) = commitBatch {
    val voice = patch.channels[channel]
    when (channel) {
        7 -> {
            synthNotes(emptyList(), false)
            sendSynthSound(patch.performance.synth.values)
        }
        6 -> {
            bassTouches(emptyList())
            bassNotes(emptyList())
            sendBassSound(patch.performance.bass)
            for (setting in voice.settings) {
                if (setting.hIndex == 0 || setting.vIndex == 9) changeSetting("bas", setting)
            }
        }
        else -> error("Invalid instrument channel $channel")
    }
    recallLfos(patch.performance.lfos)
    changePan(voice.name, voice.pan)
    changeEffects(patch)
}

internal fun PureData.recallPreset(patch: Patch, fourNotes: Boolean, focus: Boolean) = commitBatch {
    StartupDiagnostics.event("load.performance.send.begin")
    changePerformance(patch.performance)
    StartupDiagnostics.event("load.performance.send.end")
    synthPolyphony(fourNotes)
    monitorFocus(focus)
    suspendSynth(!focus)
    for (lane in 0..5) drumMuted(lane, lane in patch.mutedChannels)
    synthMuted(7 in patch.mutedChannels)
    bassMuted(6 in patch.mutedChannels)
    changeTempoAndEffects(patch)
    changeSequence(patch.mutedSequence(), patch.sequence)
    changeSwing(patch.swing)
    changeSteps(patch.steps)
    patch.channels.forEach { channel ->
        changePan(channel.name, channel.pan)
        channel.settings.forEach { changeSetting(channel.name, it) }
    }
    // Preserve effect tails and leave the next tick at the first step.
    rewindSequencer()
}
