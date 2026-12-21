package atrapos.dmach.playback

import atrapos.dmach.data.ModulationRoute
import atrapos.dmach.data.Pan
import atrapos.dmach.data.Patch
import atrapos.dmach.data.SharedLfo
import atrapos.dmach.data.StepParameterChange
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.data.withChanges
import com.google.common.truth.Truth.assertThat
import net.simno.kortholt.Kortholt
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions

class PresetBatchTests {
    @Test
    fun erasingSilentHitPublishesGainAndTriggerTogetherAndRetriesRejectedEdits() {
        val live = mock(Kortholt.Player::class.java)
        val edits = mutableListOf<List<Int>>()
        val player = object : Kortholt.Player by live, PresetSink {
            override fun commitPreset(names: Array<String>, sizes: IntArray, values: FloatArray, edit: Boolean) {
                if (!edit) return
                var offset = 0
                edits.add(sizes.map { size -> values[offset].toInt().also { offset += size } })
                check(edits.size != 1)
            }
        }
        val pd = PureData(player)
        val patch = defaultPatch()
        val silent = patch.performance.expression.withChanges(listOf(StepParameterChange.Gain(0, 0, 0)))
        val hit = patch.copy(
            sequence = Patch.EMPTY_SEQUENCE.set(0, Patch.sequenceMask(0)),
            performance = patch.performance.copy(expression = silent)
        )
        pd.recallPreset(hit, fourNotes = false, focus = true)
        fun erase() = pd.editSequence {
            changeExpression(silent.withChanges(listOf(StepParameterChange.Gain(0, 0, 75))))
            changeSequence(Patch.EMPTY_SEQUENCE)
        }

        assertThrows(IllegalStateException::class.java) { erase() }
        erase()
        erase()
        assertThat(edits).hasSize(2)
        assertThat(edits.first()).containsExactly(18, 22).inOrder()
        assertThat(edits.last()).containsAtLeast(18, 22).inOrder()
        verifyNoInteractions(live)
    }

    @Test
    fun instrumentRecallCommitsVoiceRoutesPanAndSendsWithoutRewind() {
        for (channel in 6..7) {
            val live = mock(Kortholt.Player::class.java)
            val deliveries = mutableListOf<List<List<Float>>>()
            val player = object : Kortholt.Player by live, PresetSink {
                override fun commitPreset(names: Array<String>, sizes: IntArray, values: FloatArray, edit: Boolean) {
                    var offset = 0
                    val messages = sizes.mapIndexed { i, size ->
                        val end = offset + kotlin.math.abs(size)
                        val message = values.copyOfRange(offset, end).toList()
                        offset = end
                        if (names[i] == "dmbb-independent-bands") {
                            assertThat(size).isEqualTo(-1)
                            assertThat(message).containsExactly(1f)
                        } else if (deliveries.isNotEmpty()) {
                            assertThat(names[i]).isEqualTo("dmach-performance")
                        }
                        message
                    }
                    assertThat(offset).isEqualTo(values.size)
                    deliveries.add(messages)
                }
            }
            val pd = PureData(player)
            val patch = defaultPatch()
            val performance = patch.performance
            val lfos = performance.lfos.toMutableList()
            val route = ModulationRoute(channel, if (channel == 6) 54 else 33, .4f)
            lfos[0] = SharedLfo(enabled = true, routes = listOf(route))
            pd.recallPreset(patch.copy(performance = performance.copy(lfos = lfos)), fourNotes = false, focus = true)

            val voice = patch.channels[channel].copy(pan = Pan(.25f), delaySend = .375f)
            val next = patch.copy(
                channels = patch.channels.set(channel, voice),
                performance = performance.copy(bass = performance.bass.withValue(64, .5f))
            )
            pd.recallInstrument(next, channel)
            verifyNoInteractions(live)
            assertThat(deliveries).hasSize(2)
            val messages = deliveries.last()
            val lane = channel.toFloat()
            val commands = messages.map { it.first().toInt() }
            assertThat(commands).containsNoneOf(11, 18, 22, 35, 38)
            assertThat(messages.filter { it.first() == 42f }.map { it[1] }).containsExactly(0f, 1f, 2f, 3f).inOrder()
            assertThat(messages).contains(listOf(0f, lane, 63f, .25f))
            assertThat(messages).contains(listOf(0f, lane, SharedLfo.DELAY_SEND.toFloat(), .375f))
            if (channel == 6) {
                assertThat(messages).contains(listOf(29f, 64f, .5f))
                assertThat(performance.bass.values).hasSize(65)
                val sent = messages.filter { it.first() == 29f }.map { it[1].toInt() }
                assertThat(sent).containsExactlyElementsIn((1..36) + (40..44) + listOf(48, 49, 53, 64)).inOrder()
            } else {
                assertThat(commands).doesNotContain(29)
                val active = messages.filter { it.first() == 0f && it[1] == 7f && it[2] < 55f }.map { it[2].toInt() }
                assertThat(active).containsExactlyElementsIn((0..54) - setOf(7, 8, 9, 10, 21, 48)).inOrder()
                assertThat(messages).contains(listOf(0f, 7f, 33f, performance.synth.values[33]))
            }
        }
    }

    @Test
    fun rejectedRecallRetriesEveryMessageAndRewindsLast() {
        val live = mock(Kortholt.Player::class.java)
        val deliveries = mutableListOf<List<String>>()
        val player = object : Kortholt.Player by live, PresetSink {
            override fun commitPreset(names: Array<String>, sizes: IntArray, values: FloatArray, edit: Boolean) {
                var offset = 0
                val messages = names.mapIndexed { i, name ->
                    val end = offset + kotlin.math.abs(sizes[i])
                    val args = values.copyOfRange(offset, end).contentToString()
                    offset = end
                    "$name ${sizes[i]} $args"
                }
                check(offset == values.size)
                deliveries.add(messages)
                check(deliveries.size > 1)
            }
        }
        val pd = PureData(player)
        val patch = defaultPatch()
        assertThrows(IllegalStateException::class.java) { pd.recallPreset(patch, fourNotes = true, focus = true) }
        pd.recallPreset(patch, fourNotes = true, focus = true)
        verifyNoInteractions(live)
        assertThat(deliveries).hasSize(2)
        assertThat(deliveries[0]).isEqualTo(deliveries[1])
        assertThat(deliveries[1]).contains("dmach-performance 1 [11.0]")
        assertThat(deliveries[1]).contains("steps -1 [16.0]")
        assertThat(deliveries[1].last()).isEqualTo("dmach-rewind 0 []")
        assertThat(deliveries[1]).doesNotContain("dmach-fx 0 []")
    }
}
