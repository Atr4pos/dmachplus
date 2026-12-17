package atrapos.dmach.machine.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import atrapos.dmach.data.Patch.Companion.CHANNELS
import atrapos.dmach.playback.NativeSequencer
import kotlinx.coroutines.isActive

@Stable
class SequencerPlayhead {
    var step by mutableIntStateOf(-1)
        internal set
    var lanePositions by androidx.compose.runtime.mutableLongStateOf(0L)
        internal set
    var tickMillis by androidx.compose.runtime.mutableLongStateOf(0L)
        internal set
    var glow by mutableFloatStateOf(0f)
        internal set
    var pageBoundaryFlash by mutableStateOf(false)
        internal set

    internal var triggeredLanes by mutableIntStateOf(0)
    internal val ratchetGlow = Array(CHANNELS) { mutableFloatStateOf(0f) }

    fun laneStep(channel: Int): Int {
        require(channel in 0 until CHANNELS)
        return ((lanePositions ushr (6 * channel)) and 63L).toInt()
    }

    internal fun observeLaneTrigger(channel: Int) = derivedStateOf(structuralEqualityPolicy()) {
        triggeredLanes and (1 shl channel) != 0
    }

    internal fun observeColumnChannels(columnStep: Int, length: Int) = derivedStateOf(structuralEqualityPolicy()) {
        if (step < 0 || columnStep >= length) return@derivedStateOf 0
        var lanes = lanePositions
        var channels = 0
        for (channel in 0 until CHANNELS) {
            if ((lanes and 63L).toInt() == columnStep) channels = channels or (1 shl channel)
            lanes = lanes ushr 6
        }
        channels
    }
}

@Composable
fun rememberSequencerPlayhead(isPlaying: Boolean, tempo: Int, swing: Int, live: Boolean): SequencerPlayhead {
    val playhead = remember { SequencerPlayhead() }
    val showLive by rememberUpdatedState(live)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Fade within the shortest swung interval, leaving a gap before its neighbor.
    val fadeMs by rememberUpdatedState((15000f / tempo * (1f - swing / 100f) * .75f).coerceIn(1f, 90f))
    LaunchedEffect(isPlaying, lifecycle) {
        playhead.step = -1
        playhead.glow = 0f
        playhead.pageBoundaryFlash = false
        if (isPlaying) {
            val basic = LongArray(2)
            val detailed = LongArray(3 + CHANNELS)
            var snapshot = basic
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    while (isActive) {
                        withFrameNanos {
                            val next = if (showLive) detailed else basic
                            if (next !== snapshot) {
                                snapshot.copyInto(next, endIndex = 2)
                                if (next === basic) {
                                    playhead.ratchetGlow.forEach { it.floatValue = 0f }
                                    detailed.fill(0L, fromIndex = 2)
                                }
                                snapshot = next
                            }
                            NativeSequencer.sample(snapshot)
                            val step = (snapshot[0] ushr 48).toInt() - 1
                            val now = SystemClock.uptimeMillis()
                            val age = now - snapshot[1]
                            playhead.triggeredLanes = if (snapshot === detailed) detailed.last().toInt() else 0
                            if (snapshot === detailed) {
                                for (voice in 0 until CHANNELS) {
                                    val hitAge = now - detailed[2 + voice]
                                    playhead.ratchetGlow[voice].floatValue =
                                        if (step >= 0) (1f - hitAge / 70f).coerceIn(0f, 1f) else 0f
                                }
                            }
                            playhead.lanePositions = snapshot[0]
                            val firstFrame = snapshot[1] != playhead.tickMillis && age in 0L..34L
                            playhead.tickMillis = snapshot[1]
                            playhead.step = step
                            val minimum = if (firstFrame) .5f else 0f
                            playhead.glow = if (step >= 0) (1f - age / fadeMs).coerceIn(minimum, 1f) else 0f
                            playhead.pageBoundaryFlash = step >= 0 && age < 125L
                        }
                    }
                } finally {
                    playhead.ratchetGlow.forEach { it.floatValue = 0f }
                    playhead.step = -1
                    playhead.glow = 0f
                    playhead.pageBoundaryFlash = false
                }
            }
        }
    }
    return playhead
}
