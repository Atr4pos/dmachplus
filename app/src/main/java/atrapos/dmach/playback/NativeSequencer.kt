package atrapos.dmach.playback

import androidx.annotation.Keep

enum class RatchetCommand {
    STEP_HOLD,
    STEP_RELEASE,
    VOICE_PRESS,
    VOICE_TAP,
    VOICE_HOLD,
    VOICE_RELEASE,
    RATE,
    CLEAR,
    RANDOM_START,
    RANDOM_END,
    ROOT_PRESS,
    ROOT_RELEASE,
    ROOT_TAP,
    LATCH_HIT,
    DIRECT_HOLD,
    DIRECT_RELEASE,
    DIRECT_RANDOM_HOLD,
    DIRECT_RANDOM_RELEASE,
    ROOT_FOLLOW
}

@Keep
object NativeSequencer {
    init {
        System.loadLibrary("dmach_sequencer")
    }

    external fun registerEffects(): Boolean
    external fun modalEchoPending(): Boolean
    external fun registerPerformance(): Boolean
    external fun benchmark(begin: Boolean): LongArray?

    // [packed lane positions and global step + 1, monotonic tick time in milliseconds]
    // LIVE appends eight ratchet timestamps and the triggered lane mask for this tick.
    external fun sample(snapshot: LongArray)
    external fun liveBend(channel: Int, cents: Float)

    // Channel -1 releases this pad and returns its sequencer XY snapshot if available.
    external fun livePad(slot: Int, channel: Int, x: Int, y: Int, vx: Float, vy: Float): FloatArray?
    external fun liveDrumHit(channel: Int, semitone: Int)
    external fun liveRatchet(channel: Int, command: Int, rate: Int)
    external fun drumHit(channel: Int, command: Int, semitone: Int = 0): Long

    // Returns [engine playhead step, recorded pitches...] or an empty array when stopped/exporting.
    external fun recordLiveNotes(channel: Int, sounding: IntArray, owned: Int, overdub: Boolean): IntArray
}
