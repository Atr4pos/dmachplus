package atrapos.dmach.data

import atrapos.dmach.db.PatchRepository.Companion.toEntity
import atrapos.dmach.db.PatchRepository.Companion.toPatch
import com.google.common.truth.Truth.assertThat
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Test

class EffectsTests {
    @Test
    fun synchronizedDivisionsFollowTempoAndBoundUnsupportedTimes() {
        val quarter = Effects().withParameter("DLY", 1, 6f / 9f)
        assertThat(quarter.delayMs(120)).isEqualTo(500f)
        assertThat(quarter.delayMs(60)).isEqualTo(1000f)
        assertThat(quarter.delayMs(1)).isEqualTo(1800f)
        assertThat(quarter.delayMs(1000)).isEqualTo(80f)
        val free = quarter.withParameter("DLY", 0, 0f)
        assertThat(free.delayMs(60)).isEqualTo(free.delayMs(120))
    }

    @Test
    fun oldPresetsHaveSilentSendsAndDefaultEffects() {
        val channel = Json.decodeFromString<Channel>(
            """{"name":"bd","settings":[],"selectedSetting":0,"pan":0.5}"""
        )
        assertThat(channel.reverbSend).isEqualTo(0f)
        assertThat(channel.delaySend).isEqualTo(0f)
        assertThat(channel.modalSend).isEqualTo(0f)
        assertThat(channel.secondaryReverbSend).isEqualTo(0f)
        assertThat(Json.decodeFromString<Effects>("{}")).isEqualTo(Effects())
    }

    @Test
    fun modalSettingsRoundTripWithoutChangingOtherEffects() {
        val effects = Effects().withParameter("MODAL", 0, 1f)
            .withParameter("MODAL", 5, 1f / 24f)
            .withParameter("MODAL", 2, 1f)
            .withParameter("MODAL", 3, .2f)
            .withParameter("MODAL", 4, .75f)
        assertThat(effects.modal).isEqualTo(ModalControls(1, 23, 255, .2f, .75f))
        assertThat(effects.engineParameters(120)).isEqualTo(Effects().engineParameters(120))
        assertThat(Json.decodeFromString<Effects>(Json.encodeToString(Effects.serializer(), effects)))
            .isEqualTo(effects)
    }

    @Test
    fun echoTimingUsesTheFullTempoRangeBeforeTheEightSecondLimit() {
        val modal = ModalControls(tune = 18)
        assertThat(modal.requestedEchoSeconds(15)).isEqualTo(4.0)
        assertThat(modal.requestedEchoSeconds(1000)).isEqualTo(.06)
        assertThat(modal.requestedEchoSeconds(15, 24)).isEqualTo(16.0)
        assertThat(modal.requestedEchoSeconds(30, 24)).isEqualTo(8.0)
        assertThat(modal.requestedEchoSeconds(120, 0)).isEqualTo(0.0)
    }

    @Test
    fun modalEchoRestoresPitchAfterReloadAndReadsLegacyDivisions() {
        val pitched = ModalControls().withParameter(1, 1f)
        val echo = pitched.withParameter(5, 1f).withParameter(5, .25f)
        assertThat(echo.tune).isEqualTo(18)
        val restored = Json.decodeFromString<ModalControls>(Json.encodeToString(ModalControls.serializer(), echo))
        assertThat(restored.withParameter(5, 0f).tune).isEqualTo(255)
        for (tune in 0..23) {
            val legacy = Json.decodeFromString<ModalControls>("""{"tune":$tune}""")
            assertThat(legacy.echo).isEqualTo(24 - tune)
            assertThat(legacy.withParameter(5, 0f).tune).isEqualTo(127)
        }
        assertThat(pitched.withParameter(1, 0f).tune).isEqualTo(24)
    }

    @Test
    fun modalEchoModulationCanExposePitchWithoutChangingTheBaseDivision() {
        val echo = ModalControls(tune = 18)
        val route = ModulationRoute(0, SharedLfo.MODAL_ECHO, .25f)
        val lfo = SharedLfo(routes = listOf(route))
        assertThat(echo.canEditPitch(listOf(lfo))).isTrue()
        assertThat(echo.canEditPitch(listOf(lfo.copy(enabled = false)))).isFalse()
        assertThat(echo.canEditPitch(listOf(lfo.copy(routes = listOf(route.copy(enabled = false)))))).isFalse()
        val cancelled = lfo.copy(routes = listOf(route, route.copy(channel = 1, depth = -.25f)))
        assertThat(echo.canEditPitch(listOf(cancelled))).isFalse()
        val changed = echo.withParameter(1, 1f)
        assertThat(changed.echo).isEqualTo(6)
        assertThat(changed.pitch).isEqualTo(255)
        assertThat(changed.withParameter(5, 0f).tune).isEqualTo(255)
    }

    @Test
    fun legacyReverbSendsMergeIntoOneEditableSend() {
        val legacy = Channel("bd", emptyList(), 0, Pan(.5f), reverbSend = .4f, secondaryReverbSend = .8f)
        assertThat(legacy.plateauSend).isEqualTo(.8f)
        assertThat(legacy.withPlateauSend(0f).plateauSend).isEqualTo(0f)
        assertThat(legacy.copy(secondaryReverbSend = .2f).plateauSend).isEqualTo(.4f)
    }

    @Test
    fun plateauEditsPreserveLegacyValues() {
        val legacy = Effects(reverb = listOf(.2f, .3f, .4f, .5f, .6f, .7f, .8f, .9f))
        val converted = legacy.reverbParameters()
        assertThat(converted.take(6)).isEqualTo(legacy.reverb.take(6))
        assertThat(converted[6]).isWithin(.00001f).of(.16f)
        assertThat(converted[7]).isEqualTo(.9f)
        val edited = legacy.withParameter("REV", 3, .85f)
        assertThat(edited.reverb).isEqualTo(legacy.reverb)
        assertThat(edited.reverbParameters()[3]).isEqualTo(.85f)
        assertThat(Json.decodeFromString<Effects>(Json.encodeToString(Effects.serializer(), edited)))
            .isEqualTo(edited)
        assertThat(edited.engineParameters(120).drop(6).take(8)).isEqualTo(edited.reverbParameters())
    }

    @Test
    fun additionalPlateauControlsDefaultForExistingPresetsAndPreserveReverb() {
        val old = Json.decodeFromString<Effects>(
            """{"plateauReverb":[0.2,0.3,0.4,0.5,0.6,0.7,0.8,0.9]}"""
        )
        assertThat(old.plateauControls).isEqualTo(PlateauControls())
        assertThat(old.plateauControls.parameters()).containsExactly(.5f, .5f, 0f, 0f, 1f).inOrder()
        val edited = old.withParameter("REV", 8, .75f)
            .withParameter("REV", 10, .4f).withParameter("REV", 11, .6f).withParameter("REV", 12, 0f)
        assertThat(edited.reverb).isEqualTo(old.reverb)
        assertThat(edited.plateauReverb).isEqualTo(old.plateauReverb)
        assertThat(edited.plateauControls.modulationSpeed).isEqualTo(.75f)
        assertThat(edited.plateauControls.inputDiffusion).isFalse()
        assertThat(edited.engineParameters(120).drop(14).take(5)).isEqualTo(edited.plateauControls.parameters())
        assertThat(Json.decodeFromString<Effects>(Json.encodeToString(Effects.serializer(), edited)))
            .isEqualTo(edited)
        assertThat(
            Json.decodeFromString<Effects>("""{"plateauControls":{"tailLowCut":0.5}}""")
                .plateauControls
        ).isEqualTo(PlateauControls(tailLowCut = .5f))
    }

    @Test
    fun saturationDefaultsToBypassAndAppendsControlsAfterLegacyParameters() {
        val old = Json.decodeFromString<Effects>("{}")
        val edited = old.withParameter("SAT", 0, .5f).withParameter("SAT", 1, .4f).withParameter("SAT", 2, 0f)
        assertThat(old.engineParameters(120).drop(19)).containsExactly(0f, 1f, 1f, 1f).inOrder()
        assertThat(edited.saturation.driveDb).isEqualTo(12f)
        assertThat(edited.engineParameters(120).take(19)).isEqualTo(old.engineParameters(120).take(19))
        assertThat(edited.engineParameters(120).drop(19)).containsExactly(.5f, .4f, 0f, 1f).inOrder()
    }

    @Test
    fun plateauDecayTargetSpansShortRoomsAndLongTails() {
        assertThat(Effects().withParameter("REV", 3, 0f).reverbDecaySeconds()).isEqualTo(.3f)
        assertThat(Effects().withParameter("REV", 3, 1f).reverbDecaySeconds()).isEqualTo(30f)
    }

    @Test
    fun databaseRoundTripPreservesSharedEffectsAndIndependentVoiceSends() = runBlocking {
        val original = defaultPatch().let { patch ->
            patch.copy(
                effects = patch.effects.withParameter("REV", 3, .73f).withParameter("DLY", 2, .61f)
                    .withParameter("REV", 9, .3f).withParameter("REV", 12, 0f)
                    .withParameter("SAT", 0, .7f).withParameter("SAT", 2, 0f).withParameter("SAT", 3, .35f)
                    .withParameter("MODAL", 0, 1f).withParameter("MODAL", 2, .75f),
                channels = patch.channels.mapIndexed { index, channel ->
                    channel.copy(
                        reverbSend = index / 7f,
                        delaySend = (7 - index) / 7f,
                        saturationSend = index / 8f,
                        modalSend = (7 - index) / 8f
                    )
                }.toPersistentList()
            )
        }
        assertThat(original.toEntity(original.title).toPatch()).isEqualTo(original)
    }
}
