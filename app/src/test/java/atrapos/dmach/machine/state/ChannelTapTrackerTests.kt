package atrapos.dmach.machine.state

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ChannelTapTrackerTests {
    @Test
    fun firstTapIsImmediateAndSecondTapIncludesThe400MsBoundary() {
        val tracker = ChannelTapTracker()
        assertThat(tracker.shouldMute(6, 1000, false)).isFalse()
        assertThat(tracker.shouldMute(6, 1400, false)).isTrue()
    }

    @Test
    fun slowTapsStartANewPairAndDifferentChannelsBreakThePair() {
        val tracker = ChannelTapTracker()
        assertThat(tracker.shouldMute(0, 1000, false)).isFalse()
        assertThat(tracker.shouldMute(0, 1401, false)).isFalse()
        assertThat(tracker.shouldMute(1, 1500, false)).isFalse()
        assertThat(tracker.shouldMute(0, 1600, false)).isFalse()
        assertThat(tracker.shouldMute(0, 1800, false)).isTrue()
    }

    @Test
    fun mutedTapUnmutesAndClearsThePairEvenWhenTapsAreRapid() {
        val tracker = ChannelTapTracker()
        assertThat(tracker.shouldMute(6, 1000, false)).isFalse()
        assertThat(tracker.shouldMute(6, 1100, false)).isTrue()
        assertThat(tracker.shouldMute(6, 1200, true)).isFalse()
        assertThat(tracker.shouldMute(6, 1300, false)).isFalse()
        assertThat(tracker.shouldMute(6, 1400, false)).isTrue()
    }

    @Test
    fun reloadAndClockReversalCannotCompleteAnOldPair() {
        val tracker = ChannelTapTracker()
        tracker.shouldMute(0, 1000, false)
        tracker.reset()
        assertThat(tracker.shouldMute(0, 1100, false)).isFalse()
        assertThat(tracker.shouldMute(0, 100, false)).isFalse()
    }
}
