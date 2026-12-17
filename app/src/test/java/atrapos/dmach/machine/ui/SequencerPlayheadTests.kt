package atrapos.dmach.machine.ui

import android.os.Build
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.test.ext.junit.runners.AndroidJUnit4
import atrapos.dmach.data.Patch.Companion.CHANNELS
import atrapos.dmach.data.Patch.Companion.PAGE_STEPS
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.P])
class SequencerPlayheadTests {
    @Test
    fun triggerMaskChangesInvalidateOnlyLampsWhoseBitChanged() {
        val playhead = SequencerPlayhead()
        val triggers = List(CHANNELS) { playhead.observeLaneTrigger(it) }
        val invalidated = mutableSetOf<Int>()
        val onChanged: (Int) -> Unit = { invalidated.add(it) }
        val observer = SnapshotStateObserver { callback -> callback() }
        fun observeLamps() {
            triggers.forEachIndexed { channel, trigger ->
                observer.observeReads(channel, onChanged) {
                    if (trigger.value) playhead.glow
                }
            }
            invalidated.clear()
        }
        Snapshot.sendApplyNotifications()
        observer.start()
        try {
            observeLamps()
            Snapshot.withMutableSnapshot { playhead.triggeredLanes = 0b10000001 }
            assertThat(invalidated).containsExactly(0, 7)
            observeLamps()
            Snapshot.withMutableSnapshot { playhead.triggeredLanes = 0b10000100 }
            assertThat(invalidated).containsExactly(0, 2)
            observeLamps()
            Snapshot.withMutableSnapshot { playhead.glow = .5f }
            assertThat(invalidated).containsExactly(2, 7)
            observeLamps()
            Snapshot.withMutableSnapshot { playhead.triggeredLanes = 0 }
            assertThat(invalidated).containsExactly(2, 7)
        } finally {
            observer.stop()
        }
    }

    @Test
    fun visibleColumnsMatchPerLaneGlowAcrossPagesAndTrackLengths() {
        val playhead = SequencerPlayhead()
        val lengths = listOf(1, 15, 16, 17, 37, 64)
        for (length in lengths) {
            val columns = List(64) { playhead.observeColumnChannels(it, length) }
            for (tick in 0 until 64) {
                playhead.step = tick
                playhead.lanePositions = (0 until CHANNELS).fold(0L) { packed, channel ->
                    packed or ((tick % (64 - channel * 7)).toLong() shl (6 * channel))
                }
                for (columnStep in columns.indices) {
                    for (channel in 0 until CHANNELS) {
                        val lit = columns[columnStep].value and (1 shl channel) != 0
                        assertThat(lit).isEqualTo(columnStep < length && playhead.laneStep(channel) == columnStep)
                    }
                }
            }
            playhead.step = -1
            assertThat(columns.all { it.value == 0 }).isTrue()
        }
    }

    @Test
    fun glowChangesInvalidateOnlyActiveColumns() {
        val playhead = SequencerPlayhead()
        playhead.step = 0
        val columns = List(PAGE_STEPS) { playhead.observeColumnChannels(it, PAGE_STEPS) }
        val invalidated = mutableSetOf<Int>()
        val onChanged: (Int) -> Unit = { invalidated.add(it) }
        val observer = SnapshotStateObserver { callback -> callback() }
        fun observeDraws() {
            columns.forEachIndexed { column, channels ->
                observer.observeReads(column, onChanged) {
                    if (channels.value != 0) playhead.glow
                }
            }
            invalidated.clear()
        }
        Snapshot.sendApplyNotifications()
        observer.start()
        try {
            observeDraws()
            Snapshot.withMutableSnapshot { playhead.glow = .5f }
            assertThat(invalidated).containsExactly(0)
            // Channel zero advances to column 3, while the other lanes remain in column zero.
            Snapshot.withMutableSnapshot { playhead.lanePositions = 3L }
            observeDraws()
            Snapshot.withMutableSnapshot { playhead.glow = .25f }
            assertThat(invalidated).containsExactly(0, 3)
            Snapshot.withMutableSnapshot { playhead.step = -1 }
            observeDraws()
            Snapshot.withMutableSnapshot { playhead.glow = 0f }
            assertThat(invalidated).isEmpty()
        } finally {
            observer.stop()
        }
    }
}
