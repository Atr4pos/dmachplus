package atrapos.dmach.machine.ui

import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.ArmedStep
import atrapos.dmach.machine.state.DrumHitAction
import atrapos.dmach.machine.state.DrumHitGesture
import atrapos.dmach.machine.state.KeyboardStepAction
import atrapos.dmach.machine.state.LiveDrumAction
import atrapos.dmach.machine.state.LiveNotesAction
import atrapos.dmach.machine.state.ViewState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SequencerKeyboardTests {
    private val playing = ViewState(isPlaying = true)
    private val target = ArmedStep(7, 5)
    private val events = mutableListOf<Action>()

    @Test
    fun accidentalsOnlyCoverTheUpperKeysAndNeverAppearBetweenEAndFOrBAndC() {
        assertEquals(1, pianoNote(.98f, .4f, 21))
        assertEquals(0, pianoNote(.98f, .8f, 21))
        assertEquals(2, pianoNote(1.02f, .8f, 21))
        assertEquals(5, pianoNote(3f, .2f, 21))
        assertEquals(12, pianoNote(7f, .2f, 21))
        assertEquals(72, pianoNote(42.9f, .1f, 43))
        assertNull(pianoNote(21f, 0f, 21))
        assertNull(pianoNote(0f, -1f, 21))
    }

    @Test
    fun selectedPlaybackWritesOnlyAttacksAndChordModeTogglesOnlyNewNotes() {
        val c = listOf(60)
        val pair = listOf(60, 64)
        performKeys(playing, 7, target, RecordMode.OFF, false, c, pair, events::add)
        performKeys(playing, 7, target, RecordMode.OFF, false, pair, c, events::add)
        performKeys(playing, 7, target, RecordMode.OFF, true, c, pair, events::add)
        performKeys(playing, 7, null, RecordMode.OFF, false, emptyList(), c, events::add)
        assertEquals(
            listOf(
                KeyboardStepAction(target, pair),
                KeyboardStepAction(target, listOf(64), chord = true)
            ),
            events.filterIsInstance<KeyboardStepAction>()
        )
        assertEquals(4, events.filterIsInstance<LiveNotesAction>().size)
    }

    @Test
    fun recordingSuspendsTheManualTargetAndReleaseNeverStartsACapture() {
        val notes = listOf(60, 64)
        performKeys(playing, 7, target, RecordMode.OVERDUB, true, emptyList(), notes, events::add)
        performKeys(playing, 7, target, RecordMode.OVERDUB, true, notes, emptyList(), events::add)
        performKeys(playing, 0, null, RecordMode.RECORD, false, emptyList(), listOf(62), events::add)
        performKeys(ViewState(), 1, null, RecordMode.RECORD, false, emptyList(), listOf(60), events::add)
        assertEquals(
            listOf(
                LiveNotesAction(7, notes, recording = true, overdub = true, attack = true),
                LiveNotesAction(7, emptyList(), recording = true, overdub = true),
                DrumHitAction(0, playing.presetKey, DrumHitGesture.TAP, 2),
                LiveDrumAction(1, 0)
            ),
            events
        )
    }

    @Test
    fun armingDuringAChordWaitsForANewAttackBeforeRecording() {
        val chord = listOf(60, 64)
        val partial = listOf(60)
        val next = listOf(60, 67)
        performKeys(playing, 7, null, RecordMode.OFF, false, emptyList(), chord, events::add)
        performKeys(playing, 7, target, RecordMode.RECORD, false, chord, partial, events::add)
        performKeys(playing, 7, target, RecordMode.RECORD, false, partial, next, events::add)
        assertEquals(
            listOf(
                LiveNotesAction(7, chord, attack = true),
                LiveNotesAction(7, partial, recording = true),
                LiveNotesAction(7, next, recording = true, attack = true)
            ),
            events
        )
    }

    @Test
    fun disarmingAndSwitchingVoicesReleasesEachChordOnItsOriginalChannel() {
        val poly = listOf(60)
        val bass = listOf(48)
        performKeys(playing, 7, null, RecordMode.RECORD, false, emptyList(), poly, events::add)
        performKeys(playing, 7, null, RecordMode.OFF, false, poly, emptyList(), events::add)
        performKeys(playing, 6, null, RecordMode.OVERDUB, false, emptyList(), bass, events::add)
        performKeys(playing, 6, null, RecordMode.OVERDUB, false, bass, emptyList(), events::add)
        assertEquals(
            listOf(
                LiveNotesAction(7, poly, recording = true, attack = true),
                LiveNotesAction(7, emptyList()),
                LiveNotesAction(6, bass, recording = true, overdub = true, attack = true),
                LiveNotesAction(6, emptyList(), recording = true, overdub = true)
            ),
            events
        )
    }
}
