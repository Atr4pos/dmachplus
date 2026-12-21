package atrapos.dmach.machine.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StepEditAxisTests {
    @Test
    fun horizontalPaintLocksBothDirectionsAndDiagonalsCrossLanes() {
        assertTrue(lockPaintLane(Offset(-10f, 4f)))
        assertTrue(lockPaintLane(Offset(10f, -5f)))
        assertFalse(lockPaintLane(Offset(9f, 6f)))
        assertFalse(lockPaintLane(Offset(0f, -10f)))
    }

    @Test
    fun accessibleCellNamesIdentifyTheVoiceAbsoluteStepAndSilentLanes() {
        assertEquals("KICK step 1", stepDescription(0, 0, muted = false, outsideLane = false))
        assertEquals("SNARE step 1", stepDescription(1, 0, muted = false, outsideLane = false))
        assertEquals("BASS step 17, muted", stepDescription(6, 16, muted = true, outsideLane = false))
        assertEquals("POLY step 64, outside lane length", stepDescription(7, 63, muted = false, outsideLane = true))
    }

    @Test
    fun continuousTouchSwitchesBothWaysAndDiscardsSelectingMovement() {
        val tracker = StepEditAxisTracker(0, Offset.Zero, 5f)
        assertNull(tracker.move(Offset(0f, -6f)))
        assertEquals(2, tracker.axis)
        assertEquals(Offset(0f, -3f), tracker.move(Offset(0f, -9f)))
        // Small sideways motion must not change gain, even with some vertical drift.
        assertNull(tracker.move(Offset(2f, -9.5f)))
        assertEquals(2, tracker.axis)
        assertNull(tracker.move(Offset(6f, -9.5f)))
        assertEquals(1, tracker.axis)
        assertEquals(Offset(2f, 0f), tracker.move(Offset(8f, -9.5f)))
        assertNull(tracker.move(Offset(8f, -7.5f)))
        assertNull(tracker.move(Offset(8f, -3.5f)))
        assertEquals(2, tracker.axis)
        assertEquals(Offset(0f, 2f), tracker.move(Offset(8f, -1.5f)))
    }

    @Test
    fun continuationIsImmediateAndSwitchingUsesTheLatestPositionAfterALongDrag() {
        val tracker = StepEditAxisTracker(2, Offset(20f, 100f), 5f)
        assertEquals(Offset(0f, -1f), tracker.move(Offset(20f, 99f)))
        assertEquals(Offset(0f, -90f), tracker.move(Offset(20f, 9f)))
        assertNull(tracker.move(Offset(25f, 9f)))
        assertEquals(2, tracker.axis)
        assertNull(tracker.move(Offset(26f, 9f)))
        assertEquals(1, tracker.axis)
        assertEquals(Offset(1f, 0f), tracker.move(Offset(27f, 9f)))
    }

    @Test
    fun ambiguousMotionDoesNotAdjustOrSwitchEitherControl() {
        val tracker = StepEditAxisTracker(1, Offset.Zero, 5f)
        assertNull(tracker.move(Offset(6f, 6f)))
        assertNull(tracker.move(Offset(8f, 8f)))
        assertEquals(1, tracker.axis)
        assertNull(tracker.move(Offset(8f, 12f)))
        assertEquals(2, tracker.axis)
        assertEquals(Offset(0f, 1f), tracker.move(Offset(8f, 13f)))
    }

    @Test
    fun jitterAndThresholdDoNotChooseAnAxis() {
        listOf(Offset.Zero, Offset(-10f, 0f), Offset(0f, 10f), Offset(8f, -8f)).forEach {
            assertEquals(0, stepEditAxis(it, 10f))
        }
    }

    @Test
    fun deliberateMovementSelectsPitchOrGainInEitherDirection() {
        assertEquals(1, stepEditAxis(Offset(-11f, 2f), 10f))
        assertEquals(1, stepEditAxis(Offset(11f, -2f), 10f))
        assertEquals(2, stepEditAxis(Offset(2f, -11f), 10f))
        assertEquals(2, stepEditAxis(Offset(-2f, 11f), 10f))
    }

    @Test
    fun ambiguousDiagonalsWaitForClearIntent() {
        assertEquals(0, stepEditAxis(Offset(30f, -30f), 10f))
        assertEquals(0, stepEditAxis(Offset(-30f, 25f), 10f))
        assertEquals(1, stepEditAxis(Offset(-40f, 25f), 10f))
        assertEquals(2, stepEditAxis(Offset(-25f, 40f), 10f))
    }

    @Test
    fun enlargedReadoutFitsEveryStepAndAlignsAdjacentCorners() {
        val cellSize = Size(48f, 36f)
        val gap = 2f
        for (row in 0 until 8) {
            for (column in 0 until 16) {
                val panel = Rect(Offset(column * 50f, row * 38f), cellSize)
                val info = stepEditInfoBounds(panel, gap)
                assertTrue(info.left >= 0f && info.top >= 0f)
                assertTrue(info.right <= 798f && info.bottom <= 302f)
                assertFalse(info.overlaps(panel))
                val horizontalGap = if (info.left > panel.right) info.left - panel.right else panel.left - info.right
                val verticalGap = if (info.top > panel.bottom) info.top - panel.bottom else panel.top - info.bottom
                assertEquals(gap, horizontalGap, .001f)
                assertEquals(gap, verticalGap, .001f)
                assertEquals(Size(72f, 54f), info.size)
            }
        }
    }

    @Test
    fun readoutUsesPreferredAvailableDiagonalAtGridEdges() {
        val cellSize = Size(48f, 36f)
        for ((row, column) in listOf(3 to 4, 3 to 0, 0 to 4, 0 to 0, 1 to 1, 7 to 15)) {
            val panel = Rect(Offset(column * 50f, row * 38f), cellSize)
            val info = stepEditInfoBounds(panel, 2f)
            val expectedLeft = if (column >= 2) panel.left - 74f else panel.right + 2f
            val expectedTop = if (row >= 2) panel.top - 56f else panel.bottom + 2f
            assertEquals(Offset(expectedLeft, expectedTop), info.topLeft)
        }
    }
}
