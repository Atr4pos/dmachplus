package atrapos.dmach.playback

import atrapos.dmach.data.FocusEffect
import atrapos.dmach.data.ModulationRoute
import atrapos.dmach.data.SharedLfo
import atrapos.dmach.data.StepExpression
import atrapos.dmach.data.StepParameterChange
import atrapos.dmach.data.Tempo
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.data.withChanges
import com.google.common.truth.Truth.assertThat
import kotlinx.collections.immutable.toPersistentList
import net.simno.kortholt.Kortholt
import org.junit.Test
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions

class ControlRoutingTests {
    private val player = mock<Kortholt.Player>()
    private val pureData = PureData(player)

    @Test
    fun singleStepEditFallsBackWhenAnotherChangeHasNotReachedPlayback() {
        val initial = StepExpression()
        pureData.changeExpression(initial)
        clearInvocations(player)

        val before = initial.withVelocity(2, 7, 30)
        val edited = before.withBassNotes(5, listOf(48, 52))
        pureData.changeEditedStep(before, edited, 6, 5)
        verify(player).sendList("dmach-performance", 18, 2, 7, .3f, -1, 0f)
        verify(player).sendList("dmach-performance", 18, 6, 5, 1f, 48)
        verify(player).sendList("dmach-performance", 34, 5, 48, 52)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun blockedPitchEditCatchesUpMissingChangesAndThenStaysSilent() {
        val initial = StepExpression()
        pureData.changeExpression(initial)
        clearInvocations(player)

        val before = initial.withVelocity(2, 7, 30).withSynthNotes(0, listOf(89, 93, 96))
        val changes = listOf(StepParameterChange.Notes(7, 0, before.synthNotes(0)))
        val unchanged = before.withChanges(changes)
        assertThat(unchanged).isSameInstanceAs(before)
        pureData.changePaintedSteps(before, unchanged, changes)
        verify(player).sendList("dmach-performance", 18, 2, 7, .3f, -1, 0f)
        clearInvocations(player)

        pureData.changePaintedSteps(before, unchanged, changes)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun paintCombinesGainAndPitchAtBothEndsOfTheStepMask() {
        val initial = StepExpression()
        pureData.changeExpression(initial)
        clearInvocations(player)
        val changes = listOf(
            StepParameterChange.Gain(0, 63, 40),
            StepParameterChange.DrumPitch(0, 63, -12),
            StepParameterChange.Gain(0, 0, 60),
            StepParameterChange.Notes(7, 63, listOf(60))
        )
        val edited = initial.withChanges(changes)
        pureData.changePaintedSteps(initial, edited, changes)
        verify(player).sendList("dmach-performance", 18, 0, 0, .6f, -1, 0f)
        verify(player).sendList("dmach-performance", 18, 0, 63, .4f, -1, -.12f)
        verify(player).sendList("dmach-performance", 18, 7, 63, 1f, 60)
        verify(player).sendList("dmach-performance", 24, 63, 60)
        verifyNoMoreInteractions(player)
        clearInvocations(player)
        pureData.changeExpression(edited)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun fullSnapshotRestoresValuesAfterATargetedUpdate() {
        val initial = StepExpression()
        pureData.changeExpression(initial)
        val changes = listOf(StepParameterChange.Gain(0, 3, 20))
        pureData.changeStepExpressions(initial.withChanges(changes), changes)
        clearInvocations(player)

        pureData.changeExpression(initial)

        verify(player).sendList("dmach-performance", 18, 0, 3, 1f, -1, 0f)
        verifyNoMoreInteractions(player)
        clearInvocations(player)
        pureData.changeExpression(initial)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun expandedSynthStepEndpointsReachBothNativeNoteAndChordMessages() {
        val initial = StepExpression()
        pureData.changeExpression(initial)
        clearInvocations(player)
        val changes = listOf(
            StepParameterChange.Notes(7, 0, listOf(24)),
            StepParameterChange.Notes(7, 1, listOf(96))
        )
        pureData.changeStepExpressions(initial.withChanges(changes), changes)
        verify(player).sendList("dmach-performance", 18, 7, 0, 1f, 24)
        verify(player).sendList("dmach-performance", 24, 0, 24)
        verify(player).sendList("dmach-performance", 18, 7, 1, 1f, 96)
        verify(player).sendList("dmach-performance", 24, 1, 96)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun stepBatchSendsOneFinalMessagePerAffectedStepAndKeepsFullSyncCacheCurrent() {
        val initial = StepExpression()
        pureData.changeExpression(initial)
        clearInvocations(player)
        val changes = listOf(
            StepParameterChange.Gain(0, 3, 20),
            StepParameterChange.DrumPitch(0, 3, -12),
            StepParameterChange.Gain(0, 3, 60),
            StepParameterChange.Gain(1, 3, 45)
        )
        val updated = initial.withChanges(changes)
        pureData.changeStepExpressions(updated, changes)
        verify(player).sendList("dmach-performance", 18, 0, 3, .6f, -1, -.12f)
        verify(player).sendList("dmach-performance", 18, 1, 3, .45f, -1, 0f)
        verifyNoMoreInteractions(player)
        clearInvocations(player)
        pureData.changeStepExpressions(updated, changes)
        pureData.changeExpression(updated)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun targetedChordUpdateDoesNotHideUnsentChangesElsewhereFromLaterFullSync() {
        val initial = StepExpression()
        pureData.changeExpression(initial)
        clearInvocations(player)
        val changes = listOf(StepParameterChange.Notes(7, 5, listOf(48, 52, 55)))
        val updated = initial.withChanges(changes).withVelocity(2, 7, 30)
        pureData.changeStepExpressions(updated, changes)
        verify(player).sendList("dmach-performance", 18, 7, 5, 1f, 48)
        verify(player).sendList("dmach-performance", 24, 5, 48, 52, 55)
        verifyNoMoreInteractions(player)
        clearInvocations(player)
        pureData.changeExpression(updated)
        verify(player).sendList("dmach-performance", 18, 2, 7, .3f, -1, 0f)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun targetedUpdateFallsBackToFullInitializationAfterInvalidation() {
        val initial = StepExpression()
        pureData.changeExpression(initial)
        pureData.invalidateSequence()
        clearInvocations(player)
        val changes = listOf(StepParameterChange.Gain(0, 3, 60))
        val updated = initial.withChanges(changes)
        pureData.changeStepExpressions(updated, changes)
        verify(player).sendList("dmach-performance", 18, 0, 3, .6f, -1, 0f)
        verify(player).sendList("dmach-performance", 18, 5, 63, 1f, -1, 0f)
        verify(player).sendList("dmach-performance", 34, 63)
        clearInvocations(player)
        pureData.changeExpression(updated)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun lfoConfigurationUsesOneMessageAndOmitsDisabledZeroDepthAndUnsupportedRoutes() {
        val lfo = SharedLfo(
            routes = listOf(
                ModulationRoute(7, 36, -.5f),
                ModulationRoute(0, 0, .25f),
                ModulationRoute(1, 0, .4f, enabled = false),
                ModulationRoute(2, 0, 0f),
                ModulationRoute(6, 57, .5f),
                ModulationRoute(6, 58, .5f),
                ModulationRoute(6, 59, .5f),
                ModulationRoute(0, 60, .5f)
            )
        )

        pureData.changeLfo(0, lfo)

        verify(player).sendList("dmach-performance", 27, 0, 1, .5f, 0, 1, 0, 0, .25f, 7, 36, -.5f)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun unchangedEngineConfigurationIgnoresRouteOrderAndSlotPositions() {
        val routes = listOf(ModulationRoute(0, 0, .25f, slot = 0), ModulationRoute(1, 0, -.5f, slot = 1))
        val lfo = SharedLfo(routes = routes)
        pureData.changeLfo(0, lfo)
        clearInvocations(player)

        pureData.changeLfo(0, lfo)
        pureData.changeLfo(0, lfo.copy(routes = routes.reversed().map { it.copy(slot = null) }))

        verifyNoMoreInteractions(player)
    }

    @Test
    fun seedTravelsWithTheSnapshotAndRateOrWaveEditsDoNotResendRoutes() {
        val lfo = SharedLfo(wave = 3, routes = listOf(ModulationRoute(0, 0, .5f)), seed = 4)
        pureData.changeLfo(0, lfo)
        pureData.changeLfo(0, lfo.copy(rate = .25f))
        pureData.changeLfo(0, lfo.copy(rate = .25f, wave = 2))
        pureData.changeLfo(0, lfo.copy(seed = null))

        verify(player).sendList("dmach-performance", 41, 0, 1, .5f, 3, 1, 4, 0, 0, .5f)
        verify(player).sendList("dmach-performance", 40, 0, 1, .25f, 3)
        verify(player).sendList("dmach-performance", 40, 0, 1, .25f, 2)
        verify(player).sendList("dmach-performance", 27, 0, 1, .5f, 3, 1, 0, 0, .5f)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun removingTheLastRouteSendsAnEmptySnapshotToRestoreItsBaseValue() {
        val lfo = SharedLfo(routes = listOf(ModulationRoute(0, 0, .25f)))
        pureData.changeLfo(0, lfo)
        clearInvocations(player)

        pureData.changeLfo(0, lfo.copy(routes = emptyList()))

        verify(player).sendList("dmach-performance", 27, 0, 1, .5f, 0, 1)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun disablingLfoSendsOneSnapshotWithItsRoutesRetained() {
        val lfo = SharedLfo(routes = listOf(ModulationRoute(0, 0, .25f)))
        pureData.changeLfo(0, lfo)
        clearInvocations(player)

        pureData.changeLfo(0, lfo.copy(enabled = false))

        verify(player).sendList("dmach-performance", 27, 0, 1, .5f, 0, 0, 0, 0, .25f)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun changingTrimSendsUpdatedMasterControls() {
        val original = defaultPatch()
        pureData.changeEffects(original)
        clearInvocations(player)
        val active = original.copy(
            effects = original.effects.withParameter("SAT", 3, .5f).withParameter("SAT", 2, 0f)
        )
        pureData.changeEffects(active)
        verify(player).sendList(
            "dmach-performance",
            25,
            *active.effects.engineParameters(active.tempo.value).toTypedArray()
        )
        verifyNoMoreInteractions(player)
    }

    @Test
    fun editingOneSendDoesNotResendOtherSendsOrEffects() {
        val patch = defaultPatch()
        pureData.changeEffects(patch)
        clearInvocations(player)
        val changed = patch.copy(
            channels = patch.channels.mapIndexed { index, channel ->
                if (index == 2) channel.withPlateauSend(.37f) else channel
            }.toPersistentList()
        )

        pureData.changeSend(patch, changed, 2, FocusEffect.PLATEAU)
        pureData.changeEffects(changed)

        verify(player).sendList("dmach-performance", 0, 2, SharedLfo.REVERB_SEND, .37f)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun changingOneSatSendUpdatesItsModulatableBaseValue() {
        val patch = defaultPatch()
        val wet = patch.copy(
            channels = patch.channels.mapIndexed { index, channel ->
                if (index == 1) channel.copy(saturationSend = .4f) else channel
            }.toPersistentList()
        )
        pureData.changeEffects(patch)
        clearInvocations(player)
        pureData.changeEffects(wet)
        verify(player).sendList("dmach-performance", 0, 1, SharedLfo.SAT_SEND, .4f)
        verifyNoMoreInteractions(player)
        clearInvocations(player)
        pureData.changeEffects(patch)
        verify(player).sendList("dmach-performance", 0, 1, SharedLfo.SAT_SEND, 0f)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun editingAnEffectDoesNotResendChannelSends() {
        val patch = defaultPatch()
        pureData.changeEffects(patch)
        clearInvocations(player)
        val changed = patch.copy(effects = patch.effects.withParameter("DLY", 2, .71f))

        pureData.changeEffects(changed)

        verify(player).sendList(
            "dmach-performance",
            25,
            *changed.effects.engineParameters(changed.tempo.value).toTypedArray()
        )
        verifyNoMoreInteractions(player)
    }

    @Test
    fun tempoAndSyncedDelayShareOneMessageWithoutResendingSends() {
        val patch = defaultPatch().copy(tempo = Tempo(120))
        pureData.changeEffects(patch)
        clearInvocations(player)
        val changed = patch.copy(tempo = Tempo(180))

        pureData.changeTempoAndEffects(changed)
        pureData.changeEffects(changed)

        verify(player).sendList("dmach-performance", 25, *changed.effects.engineParameters(180).toTypedArray(), 180)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun freeTimeKeepsItsTargetWhileTheClockChanges() {
        val patch = defaultPatch().let {
            it.copy(effects = it.effects.withParameter("DLY", 0, 0f), tempo = Tempo(120))
        }
        pureData.changeEffects(patch)
        clearInvocations(player)
        pureData.changeTempoAndEffects(patch.copy(tempo = Tempo(180)))
        verify(player).sendList("dmach-performance", 25, *patch.effects.engineParameters(120).toTypedArray(), 180)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun unchangedEffectsAndFreeDelayTempoChangeSendNothing() {
        val patch = defaultPatch().let {
            it.copy(effects = it.effects.withParameter("DLY", 0, 0f))
        }
        pureData.changeEffects(patch)
        clearInvocations(player)

        pureData.changeEffects(patch)
        pureData.changeEffects(patch.copy(tempo = Tempo(180)))

        verifyNoMoreInteractions(player)
    }

    @Test
    fun recallStagesEveryGeneratorWithItsEffectiveSeedAndSkipsIdenticalRepeats() {
        val lfos = List(SharedLfo.COUNT) { SharedLfo() }.toMutableList()
        lfos[0] = SharedLfo(seed = 4, routes = listOf(ModulationRoute(0, 0, .25f)))
        pureData.recallLfos(lfos)
        pureData.recallLfos(lfos)

        verify(player).sendList("dmach-performance", 42, 0, 1, .5f, 0, 1, 4, 0, 0, .25f)
        for (index in 1 until SharedLfo.COUNT) {
            verify(player).sendList("dmach-performance", 42, index, 1, .5f, 0, 0, index + 1)
        }
        verifyNoMoreInteractions(player)
    }

    @Test
    fun instrumentRecallKeepsRunningPhaseForAssignedAndSharedGenerators() {
        val lfos = listOf(
            SharedLfo(wave = 3, seed = 4, routes = listOf(ModulationRoute(7, 33, .5f))),
            SharedLfo(enabled = false, routes = listOf(ModulationRoute(7, 34, .25f))),
            SharedLfo(routes = listOf(ModulationRoute(0, 0, .5f), ModulationRoute(7, 33, .25f))),
            SharedLfo()
        )
        pureData.recallLfos(lfos)
        pureData.recallLfos(lfos)

        verify(player).sendList("dmach-performance", 42, 0, 1, .5f, 3, 1, 4, 7, 33, .5f)
        verify(player).sendList("dmach-performance", 42, 1, 1, .5f, 0, 0, 2, 7, 34, .25f)
        verify(player).sendList("dmach-performance", 42, 2, 1, .5f, 0, 1, 3, 0, 0, .5f, 7, 33, .25f)
        verify(player).sendList("dmach-performance", 42, 3, 1, .5f, 0, 0, 4)
        verifyNoMoreInteractions(player)
    }

    @Test
    fun modalReturnWarningRespectsOpposingRoutesAndBypass() {
        val routes = listOf(
            ModulationRoute(0, SharedLfo.MODAL_RETURN, .5f),
            ModulationRoute(1, SharedLfo.MODAL_RETURN, -.5f)
        )
        val patch = defaultPatch()
        val modal = patch.effects.modal.copy(tune = 0, returnLevel = 0f)
        pureData.changeEffects(patch.copy(effects = patch.effects.copy(modal = modal)))
        pureData.changeLfo(2, SharedLfo(routes = listOf(ModulationRoute(0, SharedLfo.MODAL_SEND, .5f))))
        pureData.changeLfo(0, SharedLfo(routes = routes))
        assertThat(pureData.modalEchoWindowSeconds(30)).isEqualTo(0.0)
        assertThat(pureData.modalReturnModulated()).isFalse()
        pureData.changeLfo(0, SharedLfo(routes = routes.dropLast(1)))
        assertThat(pureData.modalReturnModulated()).isTrue()
        assertThat(pureData.modalEchoWindowSeconds(30)).isEqualTo(8.0)
        pureData.changeLfo(1, SharedLfo(routes = routes.drop(1)))
        assertThat(pureData.modalEchoWindowSeconds(30)).isEqualTo(8.0)
        pureData.setEffectBypass(FocusEffect.MODAL.bypassBit)
        assertThat(pureData.modalReturnModulated()).isFalse()
    }

    @Test
    fun echoWindowTracksOpposingRoutesBypassAndTheBufferLimit() {
        pureData.changeEffects(defaultPatch())
        val routes = listOf(
            ModulationRoute(0, SharedLfo.MODAL_SEND, .5f),
            ModulationRoute(0, SharedLfo.MODAL_TUNE, 1f),
            ModulationRoute(0, SharedLfo.MODAL_ECHO, .5f),
            ModulationRoute(1, SharedLfo.MODAL_ECHO, -.5f)
        )
        pureData.changeLfo(0, SharedLfo(routes = routes))
        assertThat(pureData.modalEchoWindowSeconds(15)).isEqualTo(0.0)
        pureData.changeLfo(0, SharedLfo(routes = routes.dropLast(1)))
        assertThat(pureData.modalEchoWindowSeconds(10)).isEqualTo(8.0)
        pureData.setEffectBypass(FocusEffect.MODAL.bypassBit)
        assertThat(pureData.modalEchoWindowSeconds(10)).isEqualTo(0.0)
    }

    @Test
    fun reopeningTheEngineResendsLfoEffectsAndEverySend() {
        val patch = defaultPatch()
        val lfo = SharedLfo(
            routes = listOf(ModulationRoute(0, 0, .25f)) +
                (SharedLfo.MODAL_SEND..SharedLfo.MODAL_ECHO).map { ModulationRoute(7, it, -.5f) }
        )
        pureData.changeLfo(0, lfo)
        pureData.changeEffects(patch)
        clearInvocations(player)

        pureData.invalidateSequence()
        pureData.changeLfo(0, lfo)
        pureData.changeEffects(patch)

        verify(player).sendList(
            "dmach-performance",
            27, 0, 1, .5f, 0, 1, 0, 0, .25f,
            7, SharedLfo.MODAL_SEND, -.5f,
            7, SharedLfo.MODAL_TUNE, -.5f,
            7, SharedLfo.MODAL_BODY, -.5f,
            7, SharedLfo.MODAL_DECAY, -.5f,
            7, SharedLfo.MODAL_RETURN, -.5f,
            7, SharedLfo.MODAL_ECHO, -.5f
        )
        patch.channels.forEachIndexed { index, channel ->
            verify(player).sendList("dmach-performance", 0, index, SharedLfo.REVERB_SEND, channel.plateauSend)
            verify(player).sendList("dmach-performance", 0, index, SharedLfo.DELAY_SEND, channel.delaySend)
            verify(player).sendList("dmach-performance", 0, index, SharedLfo.SAT_SEND, channel.saturationSend)
            verify(player).sendList("dmach-performance", 0, index, SharedLfo.MODAL_SEND, channel.modalSend)
        }
        val modal = patch.effects.modal
        verify(player).sendList(
            "dmach-performance",
            38,
            modal.model,
            modal.tune,
            modal.body,
            modal.decay,
            modal.returnLevel,
            modal.pitch
        )
        verify(player).sendList(
            "dmach-performance",
            25,
            *patch.effects.engineParameters(patch.tempo.value).toTypedArray()
        )
        verifyNoMoreInteractions(player)
    }
}
