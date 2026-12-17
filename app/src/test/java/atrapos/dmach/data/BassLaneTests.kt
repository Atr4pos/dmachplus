package atrapos.dmach.data

import atrapos.dmach.machine.state.Randomizer
import com.google.common.truth.Truth.assertThat
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import org.junit.Test

class BassLaneTests {

    @Test
    fun allEightLanesHaveStableAbsoluteAddressesAcrossFourPages() {
        val expectedGroups = listOf(0, 0, 0, 64, 64, 64, 128, 128)
        val expectedMasks = listOf(1, 2, 4, 1, 2, 4, 1, 2)
        for (channel in 0..7) {
            for (step in 0..63) {
                assertThat(Patch.sequenceIndex(channel, step)).isEqualTo(expectedGroups[channel] + step)
                assertThat(Patch.sequenceMask(channel)).isEqualTo(expectedMasks[channel])
            }
        }
        assertThat(Patch.EMPTY_SEQUENCE).hasSize(192)
        assertThat(defaultPatch().channels.map { it.name })
            .containsExactly("bd", "sd", "cp", "tt", "cb", "hh", "bas", "syn").inOrder()
    }

    @Test
    fun mutingAnyLaneClearsOnlyItsTriggersAndPreservesTheDraft() {
        val sequence = (List(128) { 7 } + List(64) { 3 }).toPersistentList()
        for (channel in 0..7) {
            val patch = defaultPatch().copy(sequence = sequence, mutedChannels = persistentSetOf(channel))
            val muted = patch.mutedSequence()
            for (lane in 0..7) {
                for (step in 0..63) {
                    val enabled = muted[Patch.sequenceIndex(lane, step)] and Patch.sequenceMask(lane)
                    assertThat(enabled != 0).isEqualTo(lane != channel)
                }
            }
            assertThat(patch.sequence).isEqualTo(sequence)
        }
    }

    @Test
    fun randomPatternsHaveOnlyTheEightSupportedLanes() {
        repeat(100) {
            val sequence = Randomizer.DEFAULT.nextSequence()
            assertThat(sequence).hasSize(192)
            assertThat(sequence.take(128).all { it in 0..7 }).isTrue()
            assertThat(sequence.drop(128).all { it in 0..3 }).isTrue()
        }
    }
}
