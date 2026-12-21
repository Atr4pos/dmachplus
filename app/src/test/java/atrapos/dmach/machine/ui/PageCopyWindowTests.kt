package atrapos.dmach.machine.ui

import atrapos.dmach.data.Patch
import atrapos.dmach.data.StepExpression
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PageCopyWindowTests {
    private val sequence = Patch.EMPTY_SEQUENCE.set(0, 3)
    private val expression = StepExpression()

    private fun start(source: Int, pages: Int, now: Long) =
        PageCopyWindow.start(source, pages, now, sequence, expression)

    @Test
    fun laterPastesKeepTheOriginalSnapshot() {
        val window = checkNotNull(start(0, 4, 1000)).pasted(1)
        val paste = window.paste(2)
        assertThat(paste.sequence).isSameInstanceAs(sequence)
        assertThat(paste.expression).isSameInstanceAs(expression)
        assertThat(paste.sourcePage).isEqualTo(0)
        assertThat(paste.destinationPage).isEqualTo(2)
    }

    @Test
    fun singlePageDoesNotStartCopyMode() {
        assertThat(start(0, 1, 1000)).isNull()
    }

    @Test
    fun destinationsAreAvailableImmediatelyAndSourceCannotReceivePaste() {
        val window = checkNotNull(start(1, 4, 1000))
        assertThat(window.canPaste(1, 1000)).isFalse()
        assertThat(window.canPaste(0, 1000)).isTrue()
        assertThat(window.canPaste(2, 1100)).isTrue()
        assertThat(window.canPaste(3, 1200)).isTrue()
        assertThat(window.canPaste(4, 1200)).isFalse()
    }

    @Test
    fun eachDestinationCanReceiveOnceWithoutExtendingTheDeadline() {
        val window = checkNotNull(start(0, 4, 1000)).pasted(1)
        assertThat(window.canPaste(1, 2000)).isFalse()
        assertThat(window.canPaste(2, 5999)).isTrue()
        val afterSecondPaste = window.pasted(2)
        assertThat(afterSecondPaste.startedAtMillis).isEqualTo(1000L)
        assertThat(afterSecondPaste.canPaste(3, 5999)).isTrue()
        assertThat(afterSecondPaste.canPaste(3, 6000)).isFalse()
        assertThat(afterSecondPaste.isActive(6000)).isFalse()
    }

    @Test
    fun finishingAllDestinationsKeepsTheWindowActiveUntilExpiry() {
        val window = checkNotNull(start(0, 2, 1000)).pasted(1)
        assertThat(window.pendingPages).isEmpty()
        assertThat(window.isActive(2000)).isTrue()
        assertThat(window.isActive(6000)).isFalse()
    }
}
