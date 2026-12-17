package atrapos.dmach.machine.ui

import atrapos.dmach.playback.RatchetCommand
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Test

class LivePerformanceGestureTests {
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
