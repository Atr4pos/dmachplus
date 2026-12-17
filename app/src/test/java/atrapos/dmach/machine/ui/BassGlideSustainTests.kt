package atrapos.dmach.machine.ui

import atrapos.dmach.data.Position
import atrapos.dmach.data.defaultBassChannel
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BassGlideSustainTests {
    @Test
    fun newPadsStartNeutralWithCorrectTimes() {
        val pads = defaultBassChannel().settings
        assertThat(pads).hasSize(6)
        assertThat(pads[4].x).isEqualTo(.5f)
        assertThat(pads[5].x).isEqualTo(.5f)
        assertThat(padReadout(6, 4, pads[4].position, 120, .4f)).isEqualTo("Filter Env: +0.0 oct  Time: 100 ms")
        assertThat(padReadout(6, 5, pads[5].position, 120, .4f)).isEqualTo("Sweep: +0.0 st  Time: 50 ms")
    }

    @Test
    fun newRangesAndIndependentEnvelopeReadoutsMatchThePlan() {
        assertThat(padReadout(6, 1, Position(0f, 0f), 300, 0f)).isEqualTo("Decay: 10 ms  Attack: 1 ms")
        assertThat(padReadout(6, 1, Position(1f, 1f), 15, 1f)).isEqualTo("Decay: 2500 ms  Attack: 125 ms")
        assertThat(padReadout(6, 4, Position(0f, 0f), 120, .4f)).isEqualTo("Filter Env: -4.0 oct  Time: 5 ms")
        assertThat(padReadout(6, 4, Position(1f, 1f), 120, .4f)).isEqualTo("Filter Env: +4.0 oct  Time: 2500 ms")
        assertThat(padReadout(6, 5, Position(0f, 0f), 120, .4f)).isEqualTo("Sweep: -24.0 st  Time: 1 ms")
        assertThat(padReadout(6, 5, Position(1f, 1f), 120, .4f)).isEqualTo("Sweep: +24.0 st  Time: 500 ms")
    }
}
