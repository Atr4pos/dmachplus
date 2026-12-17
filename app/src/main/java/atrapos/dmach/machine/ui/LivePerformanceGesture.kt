package atrapos.dmach.machine.ui

import atrapos.dmach.playback.RatchetCommand
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val PERFORMANCE_HOLD_MILLIS = 150L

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
