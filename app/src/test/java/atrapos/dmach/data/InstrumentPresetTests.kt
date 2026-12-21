package atrapos.dmach.data

import atrapos.dmach.db.PatchRepository
import atrapos.dmach.db.PatchRepository.Companion.toEntity
import atrapos.dmach.db.PatchRepository.Companion.toPatch
import atrapos.dmach.db.TestPatchDao
import atrapos.dmach.db.acceptPatch
import atrapos.dmach.patch.PresetEntry
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertThrows
import org.junit.Test

class InstrumentPresetTests {
    @Test
    fun faderEditsLeaveTheOriginalAndOtherSlotsIntact() {
        val bass = BassSynth()
        val poly = Synth()
        val bassStart = bass.values.toList()
        val polyStart = poly.values.toList()
        for (request in listOf(-1f, .37f, 2f)) {
            val bounded = request.coerceIn(0f, 1f)
            for (id in bassStart.indices) {
                val expected = bassStart.toMutableList().apply { set(id, bounded) }
                assertThat(bass.withValue(id, request).values).isEqualTo(expected)
            }
            for (id in polyStart.indices) {
                val value = if (id == SynthControls.FILTER_ROUTING) SynthControls.filterRouting(bounded) else bounded
                val expected = polyStart.toMutableList().apply { set(id, value) }
                assertThat(poly.withValue(id, request).values).isEqualTo(expected)
            }
        }
        assertThat(bass.values).isEqualTo(bassStart)
        assertThat(poly.values).isEqualTo(polyStart)
        assertThat(bass.withValue(-1, .2f)).isEqualTo(bass)
        assertThat(poly.withValue(polyStart.size, .2f)).isEqualTo(poly)
    }

    @Test
    fun mergedInstrumentReusesValidatedControlsAndOmitsThemFromStorage() {
        val preset = InstrumentPreset.capture(defaultPatch(), "Bass", InstrumentPreset.BASS)
            .copy(reverbSend = .2f)
        assertThat(preset.withMergedReverbSend()).isSameInstanceAs(preset)
        val merged = preset.copy(secondaryReverbSend = .7f).withMergedReverbSend()
        assertThat(merged.secondaryReverbSend).isEqualTo(0f)
        assertThat(PresetEntry.fromInstrument(merged).reverbPercent).isEqualTo(70)
        val json = Json.encodeToString(InstrumentPreset.serializer(), merged)
        assertThat(json).doesNotContain("validatedControls")
        assertThat(Json.decodeFromString<InstrumentPreset>(json).validatedControls).isEqualTo(merged.validatedControls)
    }

    @Test
    fun repeatedRecallReusesUpgradedControlsAndPreservesTheOriginalInstrumentPayload() {
        val patch = defaultPatch()
        val bass = InstrumentPreset.capture(patch, "Bass", InstrumentPreset.BASS)
        val poly = InstrumentPreset.capture(patch, "Poly", InstrumentPreset.RETRO)
        val presets = (2..4).map { revision ->
            val values = patch.performance.bass.withValue(16, .625f).withValue(35, .75f).values
            bass.copy(bass = InstrumentBass(values, revision))
        } + listOf(50, 53, 54, 55).map { size ->
            poly.copy(retro = patch.performance.synth.values.take(size))
        }
        for (preset in presets) {
            val encoded = Json.encodeToString(InstrumentPreset.serializer(), preset)
            val decoded = Json.decodeFromString<InstrumentPreset>(encoded)
            val expected = preset.bass?.toBass()?.values ?: SynthControls.withFilterDefaults(checkNotNull(preset.retro))
            repeat(2) {
                val recalled = decoded.applyTo(patch).performance
                val values = if (preset.bass != null) recalled.bass.values else recalled.synth.values
                assertThat(values).isEqualTo(expected)
                assertThat(values).isSameInstanceAs(decoded.validatedControls)
            }
            assertThat(Json.encodeToString(InstrumentPreset.serializer(), decoded)).isEqualTo(encoded)
        }
    }

    @Test
    fun bassInstrumentRecallKeepsIndependentTuningAndCentersLegacySlots() {
        val patch = defaultPatch()
        val tuned = patch.performance.bass.withValue(35, .75f).withValue(36, .25f)
        val source = patch.copy(performance = patch.performance.copy(bass = tuned))
        val preset = InstrumentPreset.capture(source, "Tuned", InstrumentPreset.BASS)
        val encoded = Json.encodeToString(InstrumentPreset.serializer(), preset)
        assertThat(Json.decodeFromString<InstrumentPreset>(encoded).applyTo(patch).performance.bass).isEqualTo(tuned)
        val previous = preset.copy(bass = InstrumentBass(tuned.values, 4)).applyTo(source)
        assertThat(previous.performance.bass.independentBands).isFalse()
        val resaved = InstrumentPreset.capture(previous, "Legacy", InstrumentPreset.BASS)
        assertThat(resaved.applyTo(source).performance.bass).isEqualTo(previous.performance.bass)
        val old = preset.copy(bass = InstrumentBass(tuned.values, 3))
        assertThat(old.applyTo(source).performance.bass.values.slice(35..36)).containsExactly(.5f, .5f)
    }

    @Test
    fun legacyInstrumentFiltersMigrateAndNewOffSelectionsSurviveRecall() {
        val patch = defaultPatch()
        val oldBass = BassControls.defaults.mapIndexed { id, value -> if (id == 16) .625f else value }
        val savedBass = InstrumentPreset.capture(patch, "Old band", InstrumentPreset.BASS)
            .copy(bass = InstrumentBass(oldBass, 2))
        assertThat(savedBass.applyTo(patch).performance.bass.values[16]).isEqualTo(.7f)
        val offPatch = patch.copy(performance = patch.performance.copy(bass = BassSynth().withValue(16, 0f)))
        val off = InstrumentPreset.capture(offPatch, "Off", InstrumentPreset.BASS)
        val decoded = Json.decodeFromString<InstrumentPreset>(Json.encodeToString(InstrumentPreset.serializer(), off))
        assertThat(decoded.applyTo(patch).performance.bass.values[16]).isEqualTo(0f)
        val oldRetro = InstrumentPreset.capture(patch, "Old retro", InstrumentPreset.RETRO)
            .copy(retro = patch.performance.synth.values.take(50))
        val restoredRetro = oldRetro.applyTo(patch).performance.synth.values
        assertThat(restoredRetro.take(50)).isEqualTo(patch.performance.synth.values.take(50))
        assertThat(restoredRetro.drop(50)).containsExactly(.3f, 0f, 0f, .5f, 1f / 3f).inOrder()
    }

    @Test
    fun retroSaturationDefaultsAndEditsSurviveSoundRecall() {
        val patch = defaultPatch()
        val edited = patch.copy(
            performance = patch.performance.copy(
                synth = patch.performance.synth.withValue(SynthControls.FILTER1_SATURATION, .8f)
            )
        )
        val sound = InstrumentPreset.capture(edited, "Saturation", InstrumentPreset.RETRO)
        val decoded = Json.decodeFromString<InstrumentPreset>(
            Json.encodeToString(InstrumentPreset.serializer(), sound)
        )
        assertThat(decoded.applyTo(patch).performance.synth.values[SynthControls.FILTER1_SATURATION])
            .isEqualTo(.8f)
        val previous = sound.copy(retro = edited.performance.synth.values.take(54))
        assertThat(previous.applyTo(edited).performance.synth.values[SynthControls.FILTER1_SATURATION])
            .isEqualTo(1f / 3f)
    }

    @Test
    fun retroRoutingSurvivesSoundRecallAndOlderSoundsDefaultToSeries() {
        val patch = defaultPatch()
        val previous = InstrumentPreset.capture(patch, "Previous filters", InstrumentPreset.RETRO)
            .copy(retro = patch.performance.synth.values.take(53))
        val parallel = patch.copy(
            performance = patch.performance.copy(
                synth = patch.performance.synth.withValue(SynthControls.FILTER_ROUTING, 1f)
            )
        )
        assertThat(previous.applyTo(parallel).performance.synth.values[SynthControls.FILTER_ROUTING])
            .isEqualTo(.5f)
        listOf(0f, .5f, 1f).forEach { route ->
            val source = patch.copy(
                performance = patch.performance.copy(
                    synth = patch.performance.synth.withValue(SynthControls.FILTER_ROUTING, route)
                )
            )
            val saved = InstrumentPreset.capture(source, "Routing", InstrumentPreset.RETRO)
            val decoded = Json.decodeFromString<InstrumentPreset>(
                Json.encodeToString(InstrumentPreset.serializer(), saved)
            )
            assertThat(decoded.applyTo(parallel).performance.synth).isEqualTo(source.performance.synth)
        }
    }

    @Test
    fun retiredBassRoutesDoNotConsumeLfoSlotsOnRecall() {
        val patch = defaultPatch()
        val preset = InstrumentPreset.capture(patch, "Old bass", InstrumentPreset.BASS).copy(
            lfos = listOf(InstrumentLfo(routes = listOf(InstrumentRoute(57, .5f))))
        )
        val occupied = patch.copy(
            performance = patch.performance.copy(
                lfos = List(SharedLfo.COUNT) { SharedLfo(routes = listOf(ModulationRoute(0, 0, .5f))) }
            )
        )
        assertThat(preset.applyTo(occupied).performance.lfos).isEqualTo(occupied.performance.lfos)
    }

    @Test
    fun retroCaptureContainsOnlyItsSoundSendsAndLocalModulation() {
        val patch = defaultPatch().let {
            it.copy(
                performance = it.performance.copy(
                    lfos = listOf(
                        SharedLfo(
                            rate = .2f,
                            routes = listOf(
                                ModulationRoute(7, 33, .8f, 0),
                                ModulationRoute(0, 0, -.4f),
                                ModulationRoute(7, 64, .5f)
                            )
                        ),
                        SharedLfo(),
                        SharedLfo(),
                        SharedLfo()
                    )
                )
            )
        }
        val saved = InstrumentPreset.capture(patch, "Soft lead", InstrumentPreset.RETRO)
        assertThat(saved.lfos).hasSize(1)
        assertThat(saved.lfos.single().routes).containsExactly(InstrumentRoute(33, .8f, 0))
        val encoded = Json.encodeToString(InstrumentPreset.serializer(), saved)
        assertThat(encoded).doesNotContain("sequence")
        assertThat(encoded).doesNotContain("expression")
        assertThat(encoded).doesNotContain("effects")
        assertThat(encoded).doesNotContain("bass")
        assertThat(encoded).doesNotContain("channel")
        assertThat(Json.decodeFromString<InstrumentPreset>(encoded)).isEqualTo(saved)
        val metadata = PresetEntry.fromInstrument(
            saved.copy(reverbSend = .4f, delaySend = .25f, modalSend = .31f, saturationSend = .65f)
        )
        assertThat(metadata.lfoCount).isEqualTo(1)
        assertThat(metadata.reverbPercent).isEqualTo(40)
        assertThat(metadata.delayPercent).isEqualTo(25)
        assertThat(metadata.modalPercent).isEqualTo(31)
        assertThat(metadata.saturationPercent).isEqualTo(65)
        assertThat(metadata.changedParameters).isEqualTo(0)
        val altered = saved.copy(retro = saved.retro!!.mapIndexed { index, value -> if (index == 33) .2f else value })
        assertThat(PresetEntry.fromInstrument(altered).changedParameters).isEqualTo(1)
        val legacy = saved.copy(retro = saved.retro.take(SynthControls.FILTER_ROUTING))
        val recalled = legacy.applyTo(defaultPatch()).performance.synth.values
        val expected = recalled.zip(defaultPatch().performance.synth.values).count { (actual, initial) ->
            kotlin.math.abs(actual - initial) > .00001f
        }
        assertThat(expected).isGreaterThan(0)
        assertThat(PresetEntry.fromInstrument(legacy).changedParameters).isEqualTo(expected)
    }

    @Test
    fun recallDisablesOnlyNewlyVacatedGenerators() {
        val patch = defaultPatch()
        val prepared = SharedLfo(enabled = true, wave = 3)
        val occupied = SharedLfo(routes = listOf(ModulationRoute(7, 33, .5f)))
        val lfos = listOf(prepared, occupied, SharedLfo(), SharedLfo())
        val destination = patch.copy(performance = patch.performance.copy(lfos = lfos))
        val preset = InstrumentPreset.capture(patch, "No routes", InstrumentPreset.RETRO)
        val result = preset.applyTo(destination).performance.lfos
        assertThat(result[0]).isEqualTo(prepared)
        assertThat(result[1].routes).isEmpty()
        assertThat(result[1].enabled).isFalse()
    }

    @Test
    fun sampleAndHoldKeepsItsSeedWhenMovedAndCapturedAgain() {
        val patch = defaultPatch()
        val random = SharedLfo(wave = 3, routes = listOf(ModulationRoute(7, 33, .5f)))
        val source = patch.copy(performance = patch.performance.copy(lfos = List(3) { SharedLfo() } + random))
        val preset = InstrumentPreset.capture(source, "Random", InstrumentPreset.RETRO)
        val occupied = SharedLfo(routes = listOf(ModulationRoute(0, 0, .3f)))
        val destination = patch.copy(performance = patch.performance.copy(lfos = List(3) { SharedLfo() } + occupied))
        val moved = preset.applyTo(destination)
        assertThat(moved.performance.lfos.first().seed).isEqualTo(4)
        assertThat(moved.performance.lfos.first().routes).isEqualTo(random.routes)
        assertThat(moved.performance.lfos.last()).isEqualTo(occupied)
        val saved = InstrumentPreset.capture(moved, "Recalled", InstrumentPreset.RETRO)
        val encoded = Json.encodeToString(InstrumentPreset.serializer(), saved)
        val decoded = Json.decodeFromString(InstrumentPreset.serializer(), encoded)
        assertThat(decoded.lfos.single().sourceIndex).isEqualTo(0)
        assertThat(decoded.applyTo(patch).performance.lfos.first().seed).isEqualTo(4)
        assertThat(preset.lfos.single().copy(seed = null).toShared(7).seed).isEqualTo(4)
        assertThat(preset.lfos.single().copy(seed = null, sourceIndex = null).toShared(7).seed).isNull()
    }

    @Test
    fun recallReusesOwnSlotsButPreservesOtherVoiceAndGlobalEffectAssignments() {
        val original = defaultPatch()
        val source = original.copy(
            performance = original.performance.copy(
                lfos = listOf(
                    SharedLfo(rate = .1f, routes = listOf(ModulationRoute(7, 33, .7f))),
                    SharedLfo(rate = .2f, routes = listOf(ModulationRoute(7, 34, -.2f))),
                    SharedLfo(),
                    SharedLfo()
                )
            )
        )
        val preset = InstrumentPreset.capture(source, "Moving lead", InstrumentPreset.RETRO)
        val destination = original.copy(
            performance = original.performance.copy(
                lfos = listOf(
                    SharedLfo(rate = .8f, routes = listOf(ModulationRoute(0, 0, .5f), ModulationRoute(7, 33, .2f))),
                    SharedLfo(rate = .9f, routes = listOf(ModulationRoute(7, 64, -.5f))),
                    SharedLfo(routes = listOf(ModulationRoute(7, 34, .4f))),
                    SharedLfo()
                )
            )
        )
        val loaded = preset.applyTo(destination)
        assertThat(loaded.performance.lfos[0]).isEqualTo(
            destination.performance.lfos[0].copy(routes = listOf(ModulationRoute(0, 0, .5f)))
        )
        assertThat(loaded.performance.lfos[1]).isEqualTo(destination.performance.lfos[1])
        assertThat(loaded.performance.lfos[2]).isEqualTo(preset.lfos[0].toShared(7))
        assertThat(loaded.performance.lfos[3]).isEqualTo(preset.lfos[1].toShared(7))
    }

    @Test
    fun bassRecallChangesOnlyItsSynthPitchGainPanAndSends() = runBlocking {
        val source = defaultPatch().let { patch ->
            patch.copy(
                channels = patch.channels.set(
                    6,
                    patch.channels[6].copy(
                        pan = Pan(.25f),
                        delaySend = .3f,
                        reverbSend = .7f,
                        settings = patch.channels[6].settings.map {
                            if (it.hIndex == 0) it.copy(x = .6f, y = .4f) else it
                        }
                    )
                ),
                performance = patch.performance.copy(bass = BassSynth().withValue(43, .77f))
            )
        }
        val saved = InstrumentPreset.capture(source, "Wide bass", InstrumentPreset.BASS)
        val destination = defaultPatch().copy(title = "Keep my pattern", selectedChannel = 0)
        val loaded = saved.applyTo(destination)
        assertThat(loaded.channels[6].settings.first()).isEqualTo(source.channels[6].settings.first())
        assertThat(loaded.performance.bass).isEqualTo(source.performance.bass)
        assertThat(
            loaded.copy(
                channels = loaded.channels.set(6, destination.channels[6]),
                performance = loaded.performance.copy(bass = destination.performance.bass)
            )
        ).isEqualTo(destination)
        // Complete patches still embed the recalled sound, without any library reference.
        assertThat(loaded.toEntity(loaded.title).toPatch()).isEqualTo(loaded)
    }

    @Test
    fun capacityFailureDoesNotChangeTheWorkingBuffer() = runBlocking {
        val repository = PatchRepository(TestPatchDao())
        val original = defaultPatch().let { patch ->
            patch.copy(
                performance = patch.performance.copy(
                    lfos = List(4) {
                        SharedLfo(routes = listOf(ModulationRoute(0, 0)))
                    }
                )
            )
        }
        repository.acceptPatch(original)
        val preset = InstrumentPreset(
            "Needs a slot",
            InstrumentPreset.RETRO,
            retro = original.performance.synth.values,
            lfos = listOf(InstrumentLfo(routes = listOf(InstrumentRoute(33))))
        )
        try {
            repository.recallInstrument(preset)
            error("Expected capacity failure")
        } catch (error: InstrumentLfoCapacityException) {
            assertThat(error.available).isEqualTo(0)
            assertThat(error.required).isEqualTo(1)
        }
        assertThat(repository.unsavedPatch()).isEqualTo(original)
    }

    @Test
    fun instrumentCannotImportRoutesForGlobalEffectsOrInvalidValues() {
        val original = InstrumentPreset.capture(defaultPatch(), "Lead", InstrumentPreset.RETRO)
        assertThrows(IllegalArgumentException::class.java) {
            original.copy(lfos = listOf(InstrumentLfo(routes = listOf(InstrumentRoute(64)))))
        }
        assertThrows(IllegalArgumentException::class.java) { original.copy(delaySend = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { original.copy(retro = listOf(.5f)) }
    }
}
