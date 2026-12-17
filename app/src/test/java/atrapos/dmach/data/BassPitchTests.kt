package atrapos.dmach.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BassPitchTests {

    @Test
    fun sixOctavesHaveSeventyThreeNamedPositions() {
        assertThat(BassPitch.NOTE_COUNT).isEqualTo(73)
        assertThat(BassPitch.noteName(BassPitch.index(0f))).isEqualTo("C1")
        assertThat(BassPitch.noteName(BassPitch.index(36f / 72f))).isEqualTo("C4")
        assertThat(BassPitch.noteName(BassPitch.index(1f))).isEqualTo("C7")
        assertThat(BassPitch.noteName(31)).isEqualTo("G3")
        assertThat(BassPitch.noteName(1)).isEqualTo("C♯1")
        for (note in 0..72) {
            val position = note / 72f
            assertThat(BassPitch.index(position)).isEqualTo(note)
            assertThat(BassPitch.position(BassPitch.position(position))).isEqualTo(position)
        }
    }

    @Test
    fun roundingUsesNearestSemitoneAndClampsPadExtremes() {
        assertThat(BassPitch.index(9.49f / 72f)).isEqualTo(9)
        assertThat(BassPitch.index(9.51f / 72f)).isEqualTo(10)
        assertThat(BassPitch.position(-1f)).isEqualTo(0f)
        assertThat(BassPitch.position(2f)).isEqualTo(1f)
    }

    @Test
    fun everyGuideMarksTheExactTransitionBetweenItsAdjacentNotes() {
        for (width in listOf(600f, 1118f, 1600f)) {
            for (firstNote in listOf(0, 17, 35)) {
                val geometry = BassPitch.PadGeometry(width, firstNote)
                assertThat(geometry.semitoneWidth).isWithin(.001f).of(width / 38)
                assertThat(geometry.noteAt(0f)).isEqualTo(firstNote)
                assertThat(geometry.noteAt(width)).isEqualTo(firstNote + 37)
                for (lowerNote in firstNote until firstNote + 37) {
                    val boundary = geometry.boundaryX(lowerNote)
                    assertThat(geometry.noteAt(boundary - .01f)).isEqualTo(lowerNote)
                    assertThat(geometry.noteAt(boundary + .01f)).isEqualTo(lowerNote + 1)
                    if (lowerNote > firstNote) {
                        assertThat(boundary - geometry.boundaryX(lowerNote - 1))
                            .isWithin(.001f).of(geometry.semitoneWidth)
                    }
                }
                for (note in firstNote..firstNote + 37) {
                    assertThat(geometry.noteAt(geometry.xFor(note))).isEqualTo(note)
                }
            }
        }
    }

    @Test
    fun storedPitchEncodingPreservesNotesWithinRangeAndClampsHigherLegacyNotes() {
        for (note in 0..72) {
            val stored = note / 48f
            val pad = BassPitch.toPadPosition(stored)
            assertThat(BassPitch.index(pad)).isEqualTo(note)
            assertThat(BassPitch.toStoredPosition(pad)).isEqualTo(stored)
            assertThat(BassPitch.enginePosition(stored)).isEqualTo(stored)
        }
        assertThat(BassPitch.toPadPosition(1f)).isEqualTo(48f / 72f)
        assertThat(BassPitch.enginePosition(1f)).isEqualTo(1f)
        assertThat(BassPitch.toStoredPosition(1f)).isEqualTo(72f / 48f)
        assertThat(BassPitch.enginePosition(2f)).isEqualTo(72f / 48f)
        assertThat(BassPitch.enginePosition(-1f)).isEqualTo(0f)
    }
}
