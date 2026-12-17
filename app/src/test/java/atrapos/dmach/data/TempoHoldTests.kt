package atrapos.dmach.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TempoHoldTests {

    @Test
    fun tapsStartWithOneBpmAndHoldAcceleratesAtTheChosenBoundaries() {
        for (time in listOf(0L, 1L, 500L, 1499L)) {
            assertThat(TempoHold.step(time)).isEqualTo(1)
        }
        assertThat(TempoHold.step(1500)).isEqualTo(2)
        assertThat(TempoHold.step(2999)).isEqualTo(2)
        assertThat(TempoHold.step(3000)).isEqualTo(5)
        assertThat(TempoHold.step(4999)).isEqualTo(5)
        assertThat(TempoHold.step(5000)).isEqualTo(10)
        assertThat(TempoHold.step(60000)).isEqualTo(10)
    }
}
