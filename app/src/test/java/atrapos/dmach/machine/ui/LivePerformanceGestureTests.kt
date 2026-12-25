package atrapos.dmach.machine.ui

import atrapos.dmach.playback.RatchetCommand
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Test

class LivePerformanceGestureTests {
    @Test
    fun velocityHoldPinsOnlyItsStripUntilTheLastFingerLeaves() {
        val page = androidx.compose.runtime.mutableIntStateOf(16)
        val kick = LiveVelocityHold()
        val snare = LiveVelocityHold()
        // Playback passed step 16 during the long-press timeout.
        kick.begin(15)
        assertThat(kick.displayedStart(page)).isEqualTo(0)
        assertThat(snare.displayedStart(page)).isEqualTo(16)
        kick.begin(7)
        page.intValue = 32
        kick.end()
        assertThat(kick.displayedStart(page)).isEqualTo(0)
        kick.end()
        assertThat(kick.displayedStart(page)).isEqualTo(32)
        kick.begin(47)
        page.intValue = 0
        assertThat(kick.displayedStart(page)).isEqualTo(32)
        kick.end()
        assertThat(kick.displayedStart(page)).isEqualTo(0)
    }

    @Test
    fun retiredRandomSwitchesKeepTheirNativeSlots() {
        assertThat(RatchetCommand.RESERVED_8.ordinal).isEqualTo(8)
        assertThat(RatchetCommand.RESERVED_9.ordinal).isEqualTo(9)
        assertThat(RatchetCommand.ROOT_PRESS.ordinal).isEqualTo(10)
        assertThat(RatchetCommand.LATCH_HIT.ordinal).isEqualTo(13)
        assertThat(RatchetCommand.DIRECT_RANDOM_HOLD.ordinal).isEqualTo(16)
        assertThat(RatchetCommand.DIRECT_RANDOM_RELEASE.ordinal).isEqualTo(17)
        assertThat(RatchetCommand.ROOT_FOLLOW.ordinal).isEqualTo(18)
    }

    private class Switches {
        val pair = LiveSwitchPair()
        val events = mutableListOf<String>()

        init {
            for ((key, button) in listOf(pair.roll, pair.random).withIndex()) {
                button.width = 40 + key
                button.start = {
                    events.add("down$key")
                    val release: () -> Unit = { events.add("up$key") }
                    release
                }
            }
        }

        // ROLL face [6, 46), gap [46, 50), RND face [50, 91).
        fun touch(
            id: Long,
            x: Float,
            y: Float = 20f,
            move: Boolean = false,
            up: Boolean = false,
            consumed: Boolean = false
        ) = pair.contact(id, move || up, !up, consumed, x, y, 40, 6, 4, 8f)
    }

    @Test
    fun rollAndRandomCanStartAndReleaseInEitherOrder() {
        for (first in 0..1) {
            for (lift in 0..1) {
                val switches = Switches()
                fun press(key: Int, id: Long) {
                    assertThat(switches.touch(id, if (key == 0) 20f else 70f)).isTrue()
                }
                fun release(id: Long) {
                    assertThat(switches.touch(id, 20f, up = true)).isTrue()
                }
                press(first, first.toLong())
                press(1 - first, (1 - first).toLong())
                release(lift.toLong())
                press(lift, 42L)
                release((1 - lift).toLong())
                release(42L)
                assertThat(switches.events).containsExactly(
                    "down$first",
                    "down${1 - first}",
                    "up$lift",
                    "down$lift",
                    "up${1 - lift}",
                    "up$lift"
                ).inOrder()
            }
        }
    }

    @Test
    fun repeatedRollPressesReachTheEdgeAndHalfGapWhileRandomStaysDown() {
        val switches = Switches()
        assertThat(switches.touch(1, 48f)).isTrue()
        for (x in listOf(0f, 6f, 25f, 45.9f, 46f, 47.9f)) {
            assertThat(switches.touch(2, x, 0f)).isTrue()
            assertThat(switches.touch(2, x, up = true)).isTrue()
        }
        assertThat(switches.events).isEqualTo(listOf("down1") + List(6) { listOf("down0", "up0") }.flatten())
        assertThat(switches.touch(1, 90.9f, up = true)).isTrue()
        assertThat(switches.events.last()).isEqualTo("up1")
        assertThat(switches.touch(3, 91f)).isFalse()
        assertThat(switches.touch(4, 120f)).isFalse()
    }

    @Test
    fun driftKeepsOriginalSwitchUntilSlopIsExceededAndNeverTransfers() {
        val switches = Switches()
        switches.touch(1, 47f)
        switches.touch(2, 50f)
        switches.touch(1, 55f, -7f, move = true)
        switches.touch(2, 41f, 47f, move = true)
        assertThat(switches.events).containsExactly("down0", "down1").inOrder()
        switches.touch(1, 57f, move = true)
        assertThat(switches.events.last()).isEqualTo("up0")
        switches.touch(2, 70f, 49f, move = true)
        assertThat(switches.touch(1, 70f, move = true)).isFalse()
        assertThat(switches.events).containsExactly("down0", "down1", "up0", "up1").inOrder()
    }

    @Test
    fun switchIgnoresUnrelatedContactsAndReleasesOnceOnCancellation() {
        val switches = Switches()
        assertThat(switches.touch(3, 20f, consumed = true)).isFalse()
        assertThat(switches.touch(4, 20f)).isTrue()
        assertThat(switches.touch(5, 20f)).isFalse()
        assertThat(switches.touch(5, 20f, up = true)).isFalse()
        assertThat(switches.touch(4, 20f, move = true, consumed = true)).isFalse()
        switches.pair.cancel()
        switches.pair.cancel()
        assertThat(switches.touch(4, 20f, move = true)).isFalse()
        assertThat(switches.events).containsExactly("down0", "up0").inOrder()
    }

    @Test
    fun focusSliderChangesSensitivityWithoutFlickeringAtIntermediateSpeeds() {
        val motion = FocusSliderMotion()
        motion.start(8f, 100L)
        assertThat(motion.gain(1f, 16L)).isEqualTo(.5f)
        assertThat(motion.gain(-.5f, 0L)).isEqualTo(.5f)
        repeat(5) { assertThat(motion.gain(3f, 16L)).isEqualTo(.5f) }
        assertThat(motion.gain(-6f, 16L)).isEqualTo(1f)
        repeat(5) { assertThat(motion.gain(-3f, 16L)).isEqualTo(1f) }
        repeat(4) { motion.gain(1f, 16L) }
        assertThat(motion.gain(1f, 16L)).isEqualTo(.5f)
    }

    @Test
    fun focusSliderResetsAfterPausesAndAtTheStartOfEachDrag() {
        val motion = FocusSliderMotion()
        motion.start(-8f, 16L)
        assertThat(motion.gain(-4f, 8L)).isEqualTo(1f)
        assertThat(motion.gain(1f, 200L)).isEqualTo(.5f)
        motion.start(8f, 40L)
        assertThat(motion.gain(1.6f, 8L)).isEqualTo(1f)
        motion.start(-8f, 100L)
        assertThat(motion.gain(-1.6f, 8L)).isEqualTo(.5f)
    }

    @Test
    fun synthSlideFollowsAllReportedNotesIncludingReversalsAtLift() {
        fun slide(start: Int, end: Int, vararg history: Int) = buildList {
            walkSynthSlide(start, end, history.size, { history[it] }) { add(it) }
        }
        assertThat(slide(55, 57)).containsExactly(56, 57).inOrder()
        assertThat(slide(55, 57, 56)).isEqualTo(slide(55, 56) + slide(56, 57))
        assertThat(slide(55, 55, 57)).containsExactly(56, 57, 56, 55).inOrder()
        assertThat(slide(57, 54, 57, 56, 56)).containsExactly(56, 55, 54).inOrder()
        assertThat(slide(55, 55)).isEmpty()
    }

    @Test
    fun keyboardReusesDistinctSnapshotAndPreservesPadPriorityAtCapacity() {
        val contacts = LiveNoteContacts()
        val keys = (48..55).toList()
        assertThat(contacts.keysChanged(keys)).isSameInstanceAs(keys)
        assertThat(contacts.padChanged(56)).containsExactlyElementsIn(49..56).inOrder()
        assertThat(contacts.keysChanged(keys)).isEqualTo(keys)
        assertThat(contacts.padChanged(48)).isEqualTo(keys)
        assertThat(contacts.keysChanged(keys + 56)).containsExactlyElementsIn(49..56).inOrder()
        assertThat(contacts.padChanged(48)).containsExactlyElementsIn(49..56).inOrder()
        assertThat(contacts.keysChanged(emptyList())).containsExactly(48)
    }

    @Test
    fun keyboardAndPadReleaseOnlyTheirOwnNotes() {
        val contacts = LiveNoteContacts()
        assertThat(contacts.keysChanged(listOf(60, 64))).containsExactly(60, 64)
        assertThat(contacts.padChanged(67)).containsExactly(60, 64, 67)
        assertThat(contacts.padChanged(null)).containsExactly(60, 64)
        assertThat(contacts.padChanged(60)).containsExactly(60, 64)
        assertThat(contacts.keysChanged(emptyList())).containsExactly(60)
        assertThat(contacts.padChanged(null)).isEmpty()
    }

    @Test
    fun cancellingArmedVoicePressDiscardsPendingTap() = runBlocking {
        val commands = mutableListOf<RatchetCommand>()
        val gesture = LivePerformanceGesture(this) { commands.add(it) }
        val release = gesture.press(true, false, false)
        gesture.cancel()
        requireNotNull(release).invoke()
        assertThat(commands).containsExactly(RatchetCommand.VOICE_PRESS, RatchetCommand.VOICE_RELEASE).inOrder()
    }

    @Test
    fun delayedShortReleaseCorrectsAProvisionalHold() = runBlocking {
        val commands = mutableListOf<RatchetCommand>()
        val gesture = LivePerformanceGesture(this) { commands.add(it) }
        var elapsed = 160L
        val release = requireNotNull(gesture.press(true, false, false) { elapsed })
        yield()
        elapsed = 120L // The delivered up event has an earlier timestamp.
        release()
        assertThat(commands).containsExactly(
            RatchetCommand.VOICE_PRESS,
            RatchetCommand.VOICE_HOLD,
            RatchetCommand.VOICE_TAP
        ).inOrder()
    }

    @Test
    fun releaseAtTheHoldThresholdNeverQueuesATap() = runBlocking {
        val commands = mutableListOf<RatchetCommand>()
        val gesture = LivePerformanceGesture(this) { commands.add(it) }
        val release = requireNotNull(gesture.press(true, false, false) { 150L })
        yield()
        release()
        assertThat(commands).containsExactly(
            RatchetCommand.VOICE_PRESS,
            RatchetCommand.VOICE_HOLD,
            RatchetCommand.VOICE_RELEASE
        ).inOrder()
    }

    @Test
    fun ordinaryPadAndLatchedPadHaveDistinctAttackPaths() = runBlocking {
        val commands = mutableListOf<RatchetCommand>()
        val gesture = LivePerformanceGesture(this) { commands.add(it) }
        assertThat(gesture.press(false, false, false)).isNull()
        val release = gesture.press(true, true, false)
        requireNotNull(release).invoke()
        assertThat(commands).containsExactly(RatchetCommand.LATCH_HIT).inOrder()
    }
}
