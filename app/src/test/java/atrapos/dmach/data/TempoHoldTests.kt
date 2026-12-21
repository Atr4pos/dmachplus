package atrapos.dmach.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TempoHoldTests {

    @Test
    fun eachPressStartsAtOneAndOnlyRepeatsBeyond300ms() {
        for (tempo in listOf(true, false)) {
            val taps = listOf(0L, 10L, 90L, 299L, 300L)
            assertThat(taps.map { TempoHold.change(it, tempo) }).containsExactly(1, 1, 1, 1, 1)
            assertThat(TempoHold.change(301, tempo)).isEqualTo(2)
            assertThat(TempoHold.change(50, tempo)).isEqualTo(1)
        }
    }

    @Test
    fun accelerationCapsEarlierForSwingAndSteps() {
        fun increments(tempo: Boolean): List<Int> {
            val totals = (0..7).map { TempoHold.change(300L + it * 1000L, tempo) }
            return totals.zipWithNext { a, b -> b - a }
        }
        assertThat(increments(true)).containsExactly(8, 13, 25, 43, 67, 81, 81).inOrder()
        assertThat(increments(false)).containsExactly(8, 13, 18, 18, 18, 18, 18).inOrder()
    }

    @Test
    fun tempoAdvancesByAtMostTwoBpmIn16ms() {
        for (ms in 0L..8000L) {
            val delta = TempoHold.change(ms + 16, true) - TempoHold.change(ms, true)
            assertThat(delta in 0..2).isTrue()
        }
    }
}
