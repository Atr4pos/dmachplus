package atrapos.dmach.machine.ui

import atrapos.dmach.playback.RatchetCommand
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val PERFORMANCE_HOLD_MILLIS = 150L

internal class LiveSwitchHold {
    var width = 0
    var start: (() -> (() -> Unit))? = null
    private var owner: Long? = null
    private var release: (() -> Unit)? = null

    fun owns(id: Long) = owner == id

    fun press(id: Long): Boolean {
        val down = start ?: return false
        if (owner != null) return false
        owner = id
        release = down()
        return true
    }

    fun cancel() {
        owner = null
        val stop = release
        release = null
        stop?.invoke()
    }
}

internal class LiveSwitchPair {
    val roll = LiveSwitchHold()
    val random = LiveSwitchHold()

    // x starts at the outer edge of the ROLL margin. Only a new down can choose a switch.
    fun contact(
        id: Long,
        wasPressed: Boolean,
        pressed: Boolean,
        consumed: Boolean,
        x: Float,
        y: Float,
        height: Int,
        inset: Int,
        gap: Int,
        slop: Float
    ): Boolean {
        val split = inset + roll.width + gap / 2f
        val end = inset + roll.width + gap + random.width
        val owner = when {
            roll.owns(id) -> roll
            random.owns(id) -> random
            else -> null
        }
        if (owner != null) {
            val left = if (owner === roll) 0f else split
            val right = if (owner === roll) split else end.toFloat()
            val outside = x < left - slop || x > right + slop || y < -slop || y > height + slop
            if (!pressed || consumed || outside) owner.cancel()
            return !consumed
        }
        if (consumed || wasPressed || !pressed || roll.width == 0 || random.width == 0) return false
        if (x < 0f || x >= end || y < 0f || y >= height) return false
        return (if (x < split) roll else random).press(id)
    }

    fun cancel() {
        roll.cancel()
        random.cancel()
    }
}

internal class LivePerformanceGesture(
    private val scope: CoroutineScope,
    private val dispatch: (RatchetCommand) -> Unit
) {
    private var active: ((Boolean) -> Unit)? = null

    fun press(
        ratchet: Boolean,
        latched: Boolean,
        random: Boolean,
        elapsedMillis: (() -> Long)? = null
    ): (() -> Unit)? {
        cancel()
        if (!ratchet && !random) return null

        val started = TimeSource.Monotonic.markNow()
        fun elapsed() = elapsedMillis?.invoke() ?: started.elapsedNow().inWholeMilliseconds
        var holdStarted = false
        val hold = when {
            ratchet && latched -> {
                dispatch(RatchetCommand.LATCH_HIT)
                null
            }
            else -> {
                dispatch(if (ratchet) RatchetCommand.VOICE_PRESS else RatchetCommand.ROOT_PRESS)
                scope.launch {
                    delay((PERFORMANCE_HOLD_MILLIS - elapsed()).coerceAtLeast(0L))
                    holdStarted = true
                    dispatch(if (ratchet) RatchetCommand.VOICE_HOLD else RatchetCommand.ROOT_FOLLOW)
                }
            }
        }

        val finish: (Boolean) -> Unit = { cancelled ->
            hold?.cancel()
            // The up timestamp can prove a short RACH tap after the hold timer ran.
            // Native knows whether that provisional hold already sounded a repeat.
            val tap = !cancelled && (ratchet || !holdStarted) && elapsed() < PERFORMANCE_HOLD_MILLIS
            if (ratchet && !latched) {
                dispatch(if (tap) RatchetCommand.VOICE_TAP else RatchetCommand.VOICE_RELEASE)
            } else if (!ratchet) {
                dispatch(if (tap) RatchetCommand.ROOT_TAP else RatchetCommand.ROOT_RELEASE)
            }
        }
        active = finish
        return {
            if (active === finish) {
                active = null
                finish(false)
            }
        }
    }

    fun cancel() {
        val finish = active
        active = null
        finish?.invoke(true)
    }
}
