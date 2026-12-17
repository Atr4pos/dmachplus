package atrapos.dmach.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BassEnvelopeTests {
    @Test
    fun fullAttackAxisRemainsResponsiveAcrossTemposAndGateLengths() {
        for (tempo in listOf(1, 15, 40, 120, 240, 300, 1000)) {
            for (gate in listOf(0f, .5f, 1f)) {
                val duration = BassEnvelope.gateMs(tempo, gate)
                val values = (0..100).map { BassEnvelope.attackMs(it / 100f, duration) }
                assertThat(values.first()).isEqualTo(1.0)
                val limit = maxOf(1.0, minOf(500.0, .8 * duration))
                assertThat(values.last()).isWithin(.0001).of(limit)
                if (limit > 1.0) {
                    assertThat(values.zipWithNext().all { (a, b) -> b > a }).isTrue()
                } else {
                    assertThat(values.all { it == 1.0 }).isTrue()
                }
            }
        }
    }

    @Test
    fun logarithmicDecayGivesMoreSpaceToShortTimes() {
        assertThat(BassEnvelope.decayMs(0f)).isEqualTo(10.0)
        assertThat(BassEnvelope.decayMs(1f)).isEqualTo(3000.0)
        assertThat(BassEnvelope.decayMs(.5f)).isWithin(.001).of(173.205081)
    }

    @Test
    fun hybridAttackTracksTempoWithAnAbsoluteUpperLimit() {
        assertThat(BassEnvelope.attackMs(1f, BassEnvelope.gateMs(120, .5f))).isWithin(.001).of(50.0)
        assertThat(BassEnvelope.attackMs(1f, BassEnvelope.gateMs(240, .5f))).isWithin(.001).of(25.0)
        assertThat(BassEnvelope.attackMs(1f, 10000.0)).isEqualTo(500.0)
    }

    @Test
    fun convertingOldEnvelopeValuesPreservesEffectiveTimes() {
        for (tempo in listOf(40, 120, 240, 300)) {
            for (gate in listOf(0f, .5f, 1f)) {
                val duration = BassEnvelope.gateMs(tempo, gate)
                for (value in listOf(0f, .1f, .5f, 1f)) {
                    val attack = BassEnvelope.fromPreviousAttack(value, duration)
                    val expected = minOf(1.0 + 499.0 * value * value, .8 * duration)
                    assertThat(BassEnvelope.attackMs(attack, duration)).isWithin(.001).of(expected)
                    val decay = BassEnvelope.fromPreviousDecay(value)
                    assertThat(BassEnvelope.decayMs(decay)).isWithin(.001).of(10.0 + 1490.0 * value * value)
                }
            }
        }
    }
}
