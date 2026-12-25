package atrapos.dmach.machine.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import atrapos.dmach.BuildConfig
import atrapos.dmach.data.Patch.Companion.CHANNELS
import atrapos.dmach.data.Patch.Companion.PAGE_STEPS
import atrapos.dmach.data.Patch.Companion.STEPS
import atrapos.dmach.playback.NativeSequencer
import atrapos.dmach.util.FollowTrace
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive

internal const val PAGE_HELD = -2

private const val TAIL_MS = 70f
private const val TAIL_LEVEL = .2f

internal fun previewFlash(ageMs: Long, intervalMicros: Long, firstFrame: Boolean): Float = when {
    intervalMicros <= 0L || ageMs * 1000L >= intervalMicros -> 0f
    firstFrame -> 1f
    else -> (1f - ageMs * 1000f / intervalMicros).coerceIn(0f, 1f)
}

// Keep the last visit to each LED so a short swung interval can overlap its neighbor.
// One byte per lane lets only columns with changing opacity invalidate their draw layer.
internal class GridFlashes {
    private val ticks = LongArray(STEPS * CHANNELS) { -1L }
    private val durations = FloatArray(STEPS * CHANNELS)
    private val columns = Array(STEPS) { androidx.compose.runtime.mutableLongStateOf(0L) }
    private var active = 0L
    private var lastTick = -1L

    fun column(step: Int): Long = columns[step].longValue

    fun clear() {
        if (lastTick == -1L) return
        ticks.fill(-1L)
        columns.forEach { it.longValue = 0L }
        active = 0L
        lastTick = -1L
    }

    fun frame(lanes: Long, tick: Long, now: Long, fadeMs: Float) {
        val timing = FollowTrace.work?.fades?.start()
        val fresh = tick != lastTick
        if (fresh) {
            lastTick = tick
            for (voice in 0 until CHANNELS) {
                val step = ((lanes ushr (voice * 6)) and 63L).toInt()
                val cell = step * CHANNELS + voice
                ticks[cell] = tick
                durations[cell] = fadeMs
                active = active or (1L shl step)
            }
        }
        var pending = active
        val columnsVisited = if (timing != null) pending.countOneBits() else 0
        while (pending != 0L) {
            val step = pending.countTrailingZeroBits()
            pending = pending and (pending - 1)
            var packed = 0L
            for (voice in 0 until CHANNELS) {
                val cell = step * CHANNELS + voice
                val start = ticks[cell]
                if (start < 0L) continue
                val age = (now - start).coerceAtLeast(0L)
                val duration = durations[cell]
                if (age >= duration + TAIL_MS) {
                    ticks[cell] = -1L
                    continue
                }
                val alpha = if (age < duration) {
                    1f - (1f - TAIL_LEVEL) * age / duration
                } else {
                    val remaining = 1f - (age - duration) / TAIL_MS
                    TAIL_LEVEL * remaining * remaining
                }
                val level = if (fresh && start == tick && age <= 34L) maxOf(.5f, alpha) else alpha
                packed = packed or ((level * 255).roundToInt().toLong() shl (voice * 8))
            }
            columns[step].longValue = packed
            if (packed == 0L) active = active and (1L shl step).inv()
        }
        timing?.end(columnsVisited)
    }
}

@Stable
class SequencerPlayhead {
    internal val flashes = GridFlashes()
    var step by mutableIntStateOf(-1)
        internal set
    var lanePositions by androidx.compose.runtime.mutableLongStateOf(0L)
        internal set
    var glow by mutableFloatStateOf(0f)
        internal set
    internal var previewGlow by mutableFloatStateOf(0f)

    internal var triggeredLanes by mutableIntStateOf(0)
    internal val ratchetGlow = Array(CHANNELS) { mutableFloatStateOf(0f) }

    // A one-step final page can fall entirely between two UI samples.
    internal suspend fun awaitPage(page: Int, fromStep: Int, length: Int) {
        val target = page * PAGE_STEPS
        var previous = fromStep
        snapshotFlow { step }.first { next ->
            val before = previous
            previous = next
            when {
                next !in 0 until length -> false
                next / PAGE_STEPS == page -> true
                before !in 0 until length -> false
                next < before -> target > before || target <= next
                else -> target > before && target <= next
            }
        }
    }

    // Stop reading the clock during a gesture. Closing the editor samples the current page once.
    internal fun followPages(lastPage: Int, editing: () -> Boolean) = snapshotFlow {
        when {
            editing() -> PAGE_HELD
            step < 0 -> -1
            else -> (step / PAGE_STEPS).coerceAtMost(lastPage)
        }
    }

    internal fun updateFeedback(
        lanes: Long,
        age: Long,
        newTick: Boolean,
        fadeMs: Float,
        showLanes: Boolean,
        showGlow: Boolean
    ) {
        if (showLanes) {
            lanePositions = lanes
        } else if (lanePositions != 0L) {
            lanePositions = 0L
        }
        if (showGlow && step >= 0) {
            val minimum = if (newTick && age in 0L..34L) .5f else 0f
            glow = (1f - age / fadeMs).coerceIn(minimum, 1f)
        } else if (glow != 0f) {
            glow = 0f
        }
    }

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
fun rememberSequencerPlayhead(
    isPlaying: Boolean,
    tempo: Int,
    swing: Int,
    live: Boolean,
    gridVisible: Boolean,
    staticHighlight: Boolean,
    capture: Boolean
): SequencerPlayhead {
    val playhead = remember { SequencerPlayhead() }
    val showLive by rememberUpdatedState(live)
    val showGrid by rememberUpdatedState(gridVisible && !live && !staticHighlight)
    val showLanes by rememberUpdatedState(live || gridVisible)
    val showGlow by rememberUpdatedState(live || capture)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // The grid adds a soft tail to this primary fade. Live retains its original envelope.
    val fadeMs by rememberUpdatedState((15000f / tempo * (1f - swing / 100f) * .75f).coerceIn(1f, 90f))
    LaunchedEffect(isPlaying, lifecycle) {
        playhead.step = -1
        playhead.glow = 0f
        if (isPlaying) {
            val basic = LongArray(3)
            val detailed = LongArray(3 + CHANNELS)
            var snapshot = basic
            var tickMillis = 0L
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    while (isActive) {
                        withFrameNanos { frameNs ->
                            val next = if (showLive) detailed else basic
                            if (next !== snapshot) {
                                snapshot.copyInto(next, endIndex = 2)
                                if (next === basic) {
                                    basic[2] = 0L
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
                            val newTick = snapshot[1] != tickMillis
                            tickMillis = snapshot[1]
                            playhead.step = step
                            if (BuildConfig.DEBUG && step >= 0) FollowTrace.active?.playhead(step / PAGE_STEPS, frameNs)
                            playhead.previewGlow = if (snapshot === basic && step >= 0) {
                                previewFlash(age, snapshot[2], newTick)
                            } else {
                                0f
                            }
                            playhead.updateFeedback(snapshot[0], age, newTick, fadeMs, showLanes, showGlow)
                            if (step >= 0 && showGrid) {
                                playhead.flashes.frame(snapshot[0], snapshot[1], now, fadeMs)
                            } else {
                                playhead.flashes.clear()
                            }
                        }
                    }
                } finally {
                    playhead.flashes.clear()
                    playhead.ratchetGlow.forEach { it.floatValue = 0f }
                    playhead.step = -1
                    playhead.lanePositions = 0L
                    playhead.previewGlow = 0f
                    playhead.glow = 0f
                }
            }
        }
    }
    return playhead
}
