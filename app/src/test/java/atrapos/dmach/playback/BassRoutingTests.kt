package atrapos.dmach.playback

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Performance
import atrapos.dmach.data.Position
import atrapos.dmach.data.StepExpression
import atrapos.dmach.data.Steps
import atrapos.dmach.data.TrackSettings
import atrapos.dmach.data.defaultBassChannel
import atrapos.dmach.data.defaultCowbellOscillators
import atrapos.dmach.data.defaultPatch
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import net.simno.kortholt.Kortholt
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.P])
class BassRoutingTests {
    @Test
    fun fourTouchesKeepStableIdsAndFixedLevels() {
        val player = mock<Kortholt.Player>()
        PureData(player).bassTouches(listOf(Position(0f, .1f), null, Position(0f, .3f), Position(0f, .4f)))
        verify(player).sendList("dmach-performance", 32, 0, 24, 1f, 2, 24, 1f, 3, 24, 1f)
    }

    @Test
    fun bassChordEditsAndEraseReachTheEngine() {
        val player = mock<Kortholt.Player>()
        val pd = PureData(player)
        val expression = StepExpression().withBassNotes(5, listOf(24, 48, 72, 96))
        pd.changeExpression(expression)
        verify(player).sendList("dmach-performance", 34, 5, 24, 48, 72, 96)
        clearInvocations(player)
        pd.changeExpression(expression.withNote(6, 5, -1))
        verify(player).sendList("dmach-performance", 34, 5)
    }

    @Test
    fun newBassControlsUseSeparateMessagesFromSharedLfoSnapshots() {
        val player = mock<Kortholt.Player>()
        val pureData = PureData(player)
        pureData.changeBassParameter(40, .72f)
        pureData.changeBassParameter(64, .8f)
        pureData.bassMuted(true)
        verify(player).sendList("dmach-performance", 29, 40, .72f)
        verify(player).sendList("dmach-performance", 29, 64, .8f)
        verify(player).sendList("dmach-performance", 30, 1)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun bassHeldKeySnapshotSupportsAllNotesReleased() {
        val player = mock<Kortholt.Player>()
        val pureData = PureData(player)
        pureData.bassNotes(listOf(24, 31, 36))
        pureData.bassNotes(emptyList())
        verify(player).sendList("dmach-performance", 28, 24, 31, 36)
        verify(player).sendList("dmach-performance", 28)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun pitchSweepPadSendsDepthAndTimeWithoutChangingBasePitch() {
        val player = mock<Kortholt.Player>()
        val setting = defaultBassChannel().settings[5].copy(x = .2f, y = .8f)

        PureData(player).changeSetting("bas", setting)

        verify(player).sendList("dmach-performance", 0, 6, 16, .2f)
        verify(player).sendList("dmach-performance", 0, 6, 17, .8f)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun cowbellOscillatorPadSendsMixAndRatioToItsOwnVoice() {
        val player = mock<Kortholt.Player>()
        val setting = defaultCowbellOscillators().copy(x = .2f, y = .8f)

        PureData(player).changeSetting("cb", setting)

        verify(player).sendList("dmach-performance", 0, 4, 6, .2f)
        verify(player).sendList("dmach-performance", 0, 4, 7, .8f)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun envelopePadSendsHorizontalDecayAndVerticalAttack() {
        val player = mock<Kortholt.Player>()
        val setting = defaultBassChannel().settings[1].copy(x = .8f, y = .2f)

        PureData(player).changeSetting("bas", setting)

        verify(player).sendList("dmach-performance", 0, 6, 12, .8f)
        verify(player).sendList("dmach-performance", 0, 6, 13, .2f)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun filterEnvelopePadSendsDepthAndTime() {
        val player = mock<Kortholt.Player>()
        val setting = defaultBassChannel().settings[4].copy(x = .8f, y = .3f)

        PureData(player).changeSetting("bas", setting)

        verify(player).sendList("dmach-performance", 0, 6, 14, .8f)
        verify(player).sendList("dmach-performance", 0, 6, 15, .3f)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun waveformPadSendsBothMorphAxes() {
        val player = mock<Kortholt.Player>()
        val setting = defaultBassChannel().settings[3].copy(x = .1f, y = .9f)

        PureData(player).changeSetting("bas", setting)

        verify(player).sendList("dmach-performance", 0, 6, 3, .1f)
        verify(player).sendList("dmach-performance", 0, 6, 8, .9f)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun randomArmsReachPlaybackAndRestoreWithoutSendingGestureState() {
        val player = mock<Kortholt.Player>()
        val pureData = PureData(player)
        val patch = defaultPatch()
        val tracks = patch.performance.tracks.mapIndexed { voice, track ->
            track.copy(ratchetArmed = voice == 2, randomArmed = voice == 0 || voice >= 6)
        }
        val armed = patch.copy(performance = patch.performance.copy(tracks = tracks))
        pureData.changePerformance(armed.performance)
        verify(player).sendList("dmach-performance", 47, 193)
        clearInvocations(player)
        pureData.restoreEdit(armed, patch)
        verify(player).sendList("dmach-performance", 47, 0)
        pureData.restoreEdit(patch, armed)
        verify(player).sendList("dmach-performance", 47, 193)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun recallSeedsRatchetRatesAndLengthEditsLeaveThemAlone() {
        val player = mock<Kortholt.Player>()
        val pureData = PureData(player)
        val tracks = List(Patch.CHANNELS) { if (it == 0) TrackSettings() else TrackSettings(ratchetRate = it + 2) }
        pureData.changePerformance(Performance(tracks = tracks))
        tracks.forEachIndexed { channel, track ->
            verify(player).sendList("dmach-performance", 35, channel, 0, track.ratchetRate)
        }
        clearInvocations(player)
        pureData.changeTrackLength(7, 12)
        verify(player).sendList("dmach-performance", 35, 7, 12)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun everyStepIncludingTheLastBassStepReachesItsOwnEngineGroup() {
        val player = mock<Kortholt.Player>()
        val sequence = (List(128) { it % 8 } + List(64) { it % 2 }).toPersistentList()

        PureData(player).changeSequence(sequence)

        for (step in 0..63) {
            verify(player).sendList("dmach-performance", 22, 0, step, sequence[step], sequence[step])
            verify(player).sendList("dmach-performance", 22, 1, step, sequence[64 + step], sequence[64 + step])
            verify(player).sendList("dmach-performance", 22, 2, step, sequence[128 + step], sequence[128 + step])
        }
        verifyNoMoreInteractions(player)
    }

    @Test
    fun paintedAndErasedBitsRetainSiblingTriggersAndMutedOccupancy() {
        val player = mock<Kortholt.Player>()
        val pd = PureData(player)
        val index = Patch.sequenceIndex(6, 12)
        val before = defaultPatch().copy(
            sequence = Patch.EMPTY_SEQUENCE.set(index, 2),
            mutedChannels = persistentSetOf(6)
        )
        val painted = before.copy(sequence = before.sequence.set(index, 3))
        pd.changeExpression(before.performance.expression)
        pd.changeSequence(before.sequence)
        clearInvocations(player)
        pd.changeSingleStep(before, painted, 6, 12)
        pd.changeSingleStep(painted, before, 6, 12)
        verify(player).sendList("dmach-performance", 22, 2, 12, 3, 2)
        verify(player).sendList("dmach-performance", 22, 2, 12, 2, 2)
        verifyNoMoreInteractions(player)

        pd.invalidateSequence()
        pd.changeSingleStep(before, painted, 6, 12)
        verify(player, times(2)).sendList("dmach-performance", 22, 2, 12, 3, 2)
        verify(player).sendList("dmach-performance", 22, 0, 0, 0, 0)
    }

    @Test
    fun editingOneHitSendsOnlyItsGroupAndAbsoluteStepAndReopeningResendsAllSteps() {
        val player = mock<Kortholt.Player>()
        val pureData = PureData(player)
        pureData.changeSequence(Patch.EMPTY_SEQUENCE)
        clearInvocations(player)
        val sequence = Patch.EMPTY_SEQUENCE.set(Patch.sequenceIndex(6, 63), 1)

        pureData.changeSequence(sequence)
        pureData.changeSequence(sequence)

        verify(player).sendList("dmach-performance", 22, 2, 63, 1, 1)
        verifyNoMoreInteractions(player)
        clearInvocations(player)
        pureData.invalidateSequence()
        pureData.changeSequence(sequence)
        for (group in 0..2) {
            for (step in 0..63) {
                val mask = sequence[group * 64 + step]
                verify(player).sendList("dmach-performance", 22, group, step, mask, mask)
            }
        }
        verifyNoMoreInteractions(player)
    }

    @Test
    fun mutingAndUnmutingChangesRatchetSourcesWhilePreservingRecordingOccupancy() {
        val player = mock<Kortholt.Player>()
        val pureData = PureData(player)
        val snare = Patch.EMPTY_SEQUENCE.set(Patch.sequenceIndex(1, 3), Patch.sequenceMask(1))
        pureData.changeSequence(snare)
        clearInvocations(player)

        pureData.changeSequence(Patch.EMPTY_SEQUENCE, snare)
        pureData.changeSequence(snare, snare)

        val mask = Patch.sequenceMask(1)
        verify(player).sendList("dmach-performance", 22, 0, 3, mask, 0)
        verify(player).sendList("dmach-performance", 22, 0, 3, mask, mask)
    }

    @Test
    fun patternLengthCanReach64AndStillClampsAtBothLimits() {
        val player = mock<Kortholt.Player>()
        val pureData = PureData(player)
        pureData.changeSteps(Steps(64))
        pureData.changeSteps(Steps(7))
        pureData.changeSteps(Steps(65))
        verify(player, times(2)).sendFloat("steps", 64f)
        verify(player).sendFloat("steps", 8f)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun mainBassPadSendsPitchAndGain() {
        val player = mock<Kortholt.Player>()
        val setting = defaultBassChannel().settings.first().copy(x = .2f, y = .7f)

        PureData(player).changeSetting("bas", setting)

        verify(player).sendList("dmach-performance", 0, 6, 0, 10f / 48f)
        verify(player).sendList("dmach-performance", 0, 6, 9, .7f)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun upperBassNotesAndLegacyHigherPitchReachTheCorrectNoteWithoutChangingGain() {
        for ((pitch, expected) in listOf(.75f to .75f, 38f / 48f to 38f / 48f, 1f to 1f, 1.5f to 1.5f, 2f to 1.5f)) {
            val player = mock<Kortholt.Player>()
            val setting = defaultBassChannel().settings.first().copy(x = pitch, y = .7f)

            PureData(player).changeSetting("bas", setting)

            verify(player).sendList("dmach-performance", 0, 6, 0, expected)
            verify(player).sendList("dmach-performance", 0, 6, 9, .7f)
            verifyNoMoreInteractions(player)
        }
    }

    @Test
    fun otherInstrumentsKeepTheirOriginalUnquantizedPitchAndGain() {
        val player = mock<Kortholt.Player>()
        val setting = defaultBassChannel().settings.first().copy(x = .99f, y = .7f)

        PureData(player).changeSetting("bd", setting)

        verify(player).sendList("dmach-performance", 0, 0, 0, .99f)
        verify(player).sendList("dmach-performance", 0, 0, 9, .7f)
        verifyNoMoreInteractions(player)
    }
}
