package atrapos.dmach.machine.state

class ChannelTapTracker {
    private var lastChannel: Int? = null
    private var lastTapMs: Long = 0

    fun reset() {
        lastChannel = null
    }

    fun shouldMute(channel: Int, tappedAtMs: Long, isMuted: Boolean): Boolean {
        if (isMuted) {
            reset()
            return false
        }
        if (lastChannel == channel && tappedAtMs - lastTapMs in 0..DOUBLE_TAP_MS) {
            reset()
            return true
        }
        lastChannel = channel
        lastTapMs = tappedAtMs
        return false
    }

    companion object {
        const val DOUBLE_TAP_MS = 400L
    }
}
