package atrapos.dmach.data

import atrapos.dmach.db.PatchRepository.Companion.toEntity
import atrapos.dmach.db.PatchRepository.Companion.toPatch
import com.google.common.truth.Truth.assertThat
import kotlin.math.roundToInt
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertThrows
import org.junit.Test

class PerformanceTests {
    @Test
    fun stepBatchKeepsLastValuePerParameterWithoutChangingOtherStepsOrStorageShape() {
        val initial = StepExpression().withBassNotes(5, listOf(48, 52, 55))
        val updated = initial.withChanges(
            listOf(
                StepParameterChange.Gain(0, 3, 25),
                StepParameterChange.Gain(0, 4, 45),
                StepParameterChange.DrumPitch(0, 3, -12),
                StepParameterChange.Gain(0, 3, 60),
                StepParameterChange.Notes(6, 5, listOf(50, 54, 57)),
                StepParameterChange.Notes(7, 63, listOf(60))
            )
        )
        assertThat(updated.velocity(0, 3)).isEqualTo(60)
        assertThat(updated.velocity(0, 4)).isEqualTo(45)
        assertThat(updated.drumPitchOffset(0, 3)).isEqualTo(-12)
        assertThat(updated.bassNotes(5)).containsExactly(50, 54, 57).inOrder()
        assertThat(updated.note(6, 5)).isEqualTo(50)
        assertThat(updated.note(7, 63)).isEqualTo(60)
        assertThat(updated.synthChords[63]).isEmpty()
        assertThat(updated.velocity(1, 3)).isEqualTo(initial.velocity(1, 3))
        assertThat(initial.bassNotes(5)).containsExactly(48, 52, 55).inOrder()
        assertThat(Json.decodeFromString<StepExpression>(Json.encodeToString(StepExpression.serializer(), updated)))
            .isEqualTo(updated)
    }

    @Test
    fun velocityEditsShareFrozenPitchDataAndValidateReplacements() {
        val chord = mutableListOf(48, 52)
        val initial = StepExpression(synthChords = List(Patch.STEPS) { if (it == 2) chord else emptyList() })
        val first = initial.withVelocity(7, 2, 60)
        chord[0] = 64
        val second = first.withVelocity(7, 2, -10)
        assertThat(second.synthChords).isSameInstanceAs(first.synthChords)
        assertThat(second.synthNotes(2)).containsExactly(48, 52).inOrder()
        assertThat(first.velocity(7, 2)).isEqualTo(60)
        assertThat(second.velocity(7, 2)).isEqualTo(0)
        assertThrows(IllegalArgumentException::class.java) {
            second.copy(synthChords = List(Patch.STEPS) { listOf(48, 48) })
        }
        assertThrows(IllegalArgumentException::class.java) { second.copy(notes = emptyList()) }
        val encoded = Json.encodeToString(StepExpression.serializer(), second)
        assertThat(Json.decodeFromString<StepExpression>(encoded)).isEqualTo(second)
    }

    @Test
    fun stepBatchReturningToOriginalOrClampedValuesReusesState() {
        val initial = StepExpression()
        val updated = initial.withChanges(
            listOf(
                StepParameterChange.Gain(0, 3, 25),
                StepParameterChange.Gain(0, 3, 150),
                StepParameterChange.DrumPitch(1, 3, 0)
            )
        )
        assertThat(updated).isSameInstanceAs(initial)
        assertThat(initial.withChanges(emptyList())).isSameInstanceAs(initial)
        assertThrows(IllegalArgumentException::class.java) {
            initial.withChanges(
                listOf(StepParameterChange.Gain(0, 3, 25), StepParameterChange.Notes(7, 3, listOf(97)))
            )
        }
        assertThat(initial.velocity(0, 3)).isEqualTo(100)
    }

    @Test
    fun bassTuningIsNeutralForLegacySlotsAndSurvivesNewPresetRoundTrips() {
        val tuned = BassSynth().withValue(35, 0f).withValue(36, 1f)
        for (revision in 1..3) {
            val encoded = """{"values":[${tuned.values.joinToString(",")}],"revision":$revision}"""
            val restored = Json.decodeFromString<BassSynth>(encoded)
            assertThat(restored.values.slice(35..36)).containsExactly(.5f, .5f)
        }
        val old = """{"values":[${tuned.values.joinToString(",")}],"revision":4}"""
        val legacy = Json.decodeFromString<BassSynth>(old)
        assertThat(legacy.independentBands).isFalse()
        assertThat(legacy.values).isEqualTo(tuned.values)
        val resaved = Json.encodeToString(BassSynth.serializer(), legacy)
        assertThat(Json.decodeFromString<BassSynth>(resaved)).isEqualTo(legacy)
        assertThat(tuned.independentBands).isTrue()
        val encoded = Json.encodeToString(BassSynth.serializer(), tuned)
        assertThat(Json.decodeFromString<BassSynth>(encoded)).isEqualTo(tuned)
    }

    @Test
    fun legacyBassFilterTypesMigrateWithoutSelectingOff() {
        listOf(0f to "LP24", .249f to "LP24", .25f to "LP12", .5f to "BAND", .75f to "HIGH", 1f to "HIGH")
            .forEach { (value, label) ->
                val saved = BassControls.defaults.mapIndexed { id, current -> if (id == 16) value else current }
                val encoded = """{"values":[${saved.joinToString(",")}],"revision":2}"""
                val migrated = Json.decodeFromString<BassSynth>(encoded)
                assertThat(BassControls.display(BassControls.pages[2].second.first(), migrated.values[16]))
                    .isEqualTo(label)
                assertThat(migrated.values.filterIndexed { id, _ -> id != 16 })
                    .isEqualTo(saved.filterIndexed { id, _ -> id != 16 })
            }
        val off = BassSynth().withValue(16, 0f)
        assertThat(Json.decodeFromString<BassSynth>(Json.encodeToString(BassSynth.serializer(), off)))
            .isEqualTo(off)
        assertThat(BassControls.display(BassControls.pages[2].second.first(), off.values[16])).isEqualTo("OFF")
    }

    @Test
    fun legacyRetroFiltersKeepTheirIdsAndNewFilterControlsRoundTrip() {
        val old = SynthControls.parameters.take(50).map { it.default }.toMutableList().apply { this[36] = .27f }
        val loaded = Json.decodeFromString<Synth>("""{"values":[${old.joinToString(",")}] }""")
        assertThat(loaded.values.take(50)).isEqualTo(old)
        assertThat(loaded.values.drop(50)).containsExactly(.3f, 0f, 0f, .5f, 1f / 3f).inOrder()
        val edited = loaded.withValue(SynthControls.FILTER2_TYPE, 0f)
            .withValue(SynthControls.FILTER2_DRIVE, .7f).withValue(SynthControls.FILTER2_TRACK, .5f)
            .withValue(SynthControls.FILTER1_SATURATION, .8f)
        assertThat(Json.decodeFromString<Synth>(Json.encodeToString(Synth.serializer(), edited))).isEqualTo(edited)
    }

    @Test
    fun retroSaturationDefaultsPreserveOldPatchesAndPersistEdits() {
        listOf(50, 53, 54).forEach { count ->
            val previous = SynthControls.parameters.take(count).map { it.default }
            val loaded = Json.decodeFromString<Synth>("""{"values":[${previous.joinToString(",")}] }""")
            assertThat(loaded.values.take(count)).isEqualTo(previous)
            assertThat(loaded.values[SynthControls.FILTER1_SATURATION]).isEqualTo(1f / 3f)
            val edited = loaded.withValue(SynthControls.FILTER1_SATURATION, .8f)
            assertThat(edited.values.take(54)).isEqualTo(loaded.values.take(54))
            assertThat(Json.decodeFromString<Synth>(Json.encodeToString(Synth.serializer(), edited)))
                .isEqualTo(edited)
        }
    }

    @Test
    fun retroRoutingMigratesPreviousFiltersAndSnapsWithoutChangingOtherControls() = runBlocking<Unit> {
        val previous = SynthControls.parameters.take(53).map { it.default }.toMutableList().apply {
            this[33] = .27f
            this[50] = 0f
        }
        val loaded = Json.decodeFromString<Synth>("""{"values":[${previous.joinToString(",")}] }""")
        assertThat(loaded.values.take(53)).isEqualTo(previous)
        assertThat(loaded.values[SynthControls.FILTER_ROUTING]).isEqualTo(.5f)
        listOf(0f to 0f, .24f to 0f, .25f to .5f, .74f to .5f, .75f to 1f, 1f to 1f)
            .forEach { (input, expected) ->
                val edited = loaded.withValue(SynthControls.FILTER_ROUTING, input)
                assertThat(edited.values.take(53)).isEqualTo(previous)
                assertThat(edited.values[SynthControls.FILTER_ROUTING]).isEqualTo(expected)
                val patch = defaultPatch().copy(performance = Performance(synth = edited))
                assertThat(patch.toEntity("Routing").toPatch().performance.synth).isEqualTo(edited)
            }
    }

    @Test
    fun drumPitchOffsetsPreserveLegacyDefaultsAndSurviveStorageAndPagePaste() = runBlocking<Unit> {
        val source = StepExpression.initial().copy(drumSemitones = mapOf(3 to 7)).withChanges(
            listOf(StepParameterChange.DrumPitch(0, 3, -25), StepParameterChange.DrumPitch(5, 63, 40))
        )
        assertThat(source.drumSemitone(0, 3)).isEqualTo(7)
        val pasted = source.pastePage(source, 0, 2)
        val patch = defaultPatch().copy(performance = Performance(expression = pasted))
        val loaded = patch.toEntity("Drum pitch").toPatch().performance.expression
        assertThat(loaded.drumPitchOffset(0, 3)).isEqualTo(-25)
        assertThat(loaded.drumPitchOffset(0, 35)).isEqualTo(-25)
        assertThat(loaded.drumPitchOffset(5, 63)).isEqualTo(40)
        assertThat(loaded.drumPitchOffset(1, 35)).isEqualTo(0)
        assertThat(Json.decodeFromString<StepExpression>("{}").drumPitchOffsets.all { it == 0 }).isTrue()
        assertThat(loaded.withChanges(listOf(StepParameterChange.DrumPitch(0, 3, 150))).drumPitchOffset(0, 3))
            .isEqualTo(100)
        assertThat(loaded.withChanges(listOf(StepParameterChange.DrumPitch(0, 3, -150))).drumPitchOffset(0, 3))
            .isEqualTo(-100)
    }

    @Test
    fun bassChordsSurviveStoragePagePasteAndErase() = runBlocking<Unit> {
        val chord = listOf(24, 48, 72, 96)
        val source = StepExpression.initial().withBassNotes(3, chord)
        val expression = source.pastePage(source, 0, 3)
        val patch = defaultPatch().copy(performance = defaultPatch().performance.copy(expression = expression))
        val loaded = patch.toEntity("BASS chords").toPatch().performance.expression
        assertThat(loaded.bassNotes(3)).containsExactlyElementsIn(chord).inOrder()
        assertThat(loaded.bassNotes(51)).containsExactlyElementsIn(chord).inOrder()
        assertThat(loaded.withNote(6, 51, -1).bassNotes(51)).isEmpty()
        assertThat(loaded.withNote(6, 51, 60).bassNotes(51)).containsExactly(60)
        assertThat(Json.decodeFromString<StepExpression>("{}").bassNotes(0)).isEmpty()
        assertThrows(IllegalArgumentException::class.java) { loaded.withBassNotes(3, listOf(97)) }
    }

    @Test
    fun legacyBassMigrationPreservesExistingTimbreAndLoadsNeutralNewControls() {
        val previousValues = BassControls.defaults.mapIndexed { id, value ->
            when (id) {
                16 -> .125f // Original four-type LP24 bucket.
                31, 32, 33, 43, 44, 45, 46, 47, 48, 49, 53 -> 0f
                else -> value
            }
        }
        val legacyJson =
            """{"values":""" + Json.encodeToString(ListSerializer(Float.serializer()), previousValues) + "}"
        val migrated = Json.decodeFromString<BassSynth>(legacyJson)
        for (id in (BassControls.engineIds + 64).filterNot { it == 16 }) {
            assertThat(migrated.values[id]).isEqualTo(previousValues[id])
        }
        assertThat(migrated.values[16]).isEqualTo(.3f) // Same LP24 selection in the five-type mapping.
        assertThat(migrated.values[32]).isEqualTo(.5f)
        assertThat(migrated.values[33]).isEqualTo(.5f)
        assertThat(migrated.values[49]).isEqualTo(.375f)
        assertThat(migrated.values[53]).isEqualTo(.75f)
        assertThat(Json.decodeFromString<Performance>("{}").bass).isEqualTo(BassSynth.legacy())
    }

    @Test
    fun stereoFourVoiceInitRoundTripsWithoutBeingMigratedBackToLegacy() {
        val initial = defaultPatch().performance
        assertThat(initial.bass.values[49]).isEqualTo(.875f)
        assertThat(initial.bass.values[53]).isEqualTo(.25f)
        assertThat(Json.decodeFromString<Performance>(Json.encodeToString(Performance.serializer(), initial)))
            .isEqualTo(initial)
        assertThat(BassControls.modulationParameter(64)).isEqualTo(54)
        assertThat((43..44).map(BassControls::modulationParameter)).containsExactly(55, 56).inOrder()
        assertThat(BassControls.modulationTargets.map { it.first }).containsNoneOf(57, 58, 59)
    }

    @Test
    fun recordedChordsSurvivePresetRoundTripAndPageCopy() = runBlocking {
        val chord = listOf(48, 52, 55, 59, 62, 65, 69, 72)
        val source = StepExpression.initial().withSynthNotes(3, chord).withNote(7, 4, 60)
        val expression = source.pastePage(source, 0, 3)
        val patch = defaultPatch().copy(performance = Performance(expression = expression))
        val loaded = patch.toEntity("Recorded chords").toPatch().performance.expression
        assertThat(loaded.synthNotes(3)).containsExactlyElementsIn(chord).inOrder()
        assertThat(loaded.synthNotes(51)).containsExactlyElementsIn(chord).inOrder()
        assertThat(loaded.synthNotes(52)).containsExactly(60)
        assertThat(loaded.withNote(7, 51, 64).synthNotes(51)).containsExactly(64)
        assertThat(Json.decodeFromString<StepExpression>("{}").synthNotes(0)).isEmpty()
    }

    @Test
    fun legacyPresetKeepsItsSevenVoicesAndCannotActivateUnusedTriggerBits() = runBlocking {
        val original = defaultPatch().copy(
            channels = defaultPatch().channels.take(7).toPersistentList(),
            sequence = List(Patch.STEPS * Patch.GROUPS) { 7 }.toPersistentList()
        )
        val row = original.toEntity("Legacy")
        val loaded = row.toPatch()
        assertThat(loaded.channels.take(7)).isEqualTo(original.channels)
        assertThat(loaded.channels.last().name).isEqualTo("syn")
        assertThat(loaded.sequence.take(128)).containsExactlyElementsIn(original.sequence.take(128)).inOrder()
        assertThat(loaded.sequence.drop(128)).containsExactlyElementsIn(List(64) { 1 })
        assertThat(loaded.performance.synth.notes).isEmpty()
        assertThat(loaded.performance.lfos.flatMap { it.routes }).isEmpty()
        assertThat(Json.decodeFromString(ListSerializer(Channel.serializer()), row.channels)).hasSize(7)
    }

    @Test
    fun synthChordAndIndependentLfoRoutesSurviveDatabaseRoundTrip() = runBlocking {
        val synth = Synth(notes = listOf(48, 52, 55), hold = true, octave = 1).withValue(36, .42f)
        val lfo = SharedLfo(
            sync = false,
            rate = .7f,
            wave = 3,
            routes = listOf(
                ModulationRoute(0, 0, .2f),
                ModulationRoute(7, 36, -.35f),
                ModulationRoute(7, 15, .2f)
            )
        )
        val disabledLfo = lfo.copy(enabled = false)
        val patch = defaultPatch().copy(
            performance = Performance(synth, listOf(lfo, disabledLfo, SharedLfo(), SharedLfo()))
        )
        val loaded = patch.toEntity("Synth").toPatch()
        assertThat(loaded.performance).isEqualTo(patch.performance)
        assertThat(loaded.sequence).isEqualTo(patch.sequence)
    }

    @Test
    fun legacyLfosOnlyEnableWhenTheyHaveRoutes() {
        val empty = Json.decodeFromString<SharedLfo>("{}")
        val routed = Json.decodeFromString<SharedLfo>(
            """{"routes":[{"channel":0,"parameter":0,"depth":0.25}]}"""
        )
        assertThat(empty.enabled).isFalse()
        assertThat(routed.enabled).isTrue()
        val disabled = routed.copy(enabled = false)
        assertThat(Json.decodeFromString<SharedLfo>(Json.encodeToString(SharedLfo.serializer(), disabled)))
            .isEqualTo(disabled)
    }

    @Test
    fun keyboardEdgeNotesSurviveDatabaseRoundTrip() = runBlocking<Unit> {
        val patch = defaultPatch().copy(
            performance = Performance(
                synth = Synth(notes = listOf(24, 34, 35, 84, 85, 96), hold = true, lastNote = 96),
                expression = StepExpression().withSynthNotes(0, listOf(24, 96))
                    .withNote(7, 63, 96)
            )
        )
        assertThat(patch.toEntity("Edge notes").toPatch().performance).isEqualTo(patch.performance)
        assertThrows(IllegalArgumentException::class.java) { Synth(notes = listOf(23)) }
        assertThrows(IllegalArgumentException::class.java) { Synth(notes = listOf(97)) }
        assertThrows(IllegalArgumentException::class.java) { Synth(lastNote = 97) }
        assertThrows(IllegalArgumentException::class.java) { StepExpression().withNote(7, 0, 23) }
        assertThrows(IllegalArgumentException::class.java) { StepExpression().withSynthNotes(0, listOf(97)) }
        val edited = patch.performance.expression.withChanges(listOf(StepParameterChange.Notes(7, 1, listOf(24))))
        assertThat(edited.note(7, 1)).isEqualTo(24)
        assertThat(edited.pastePage(edited, 0, 1).synthNotes(16)).containsExactly(24, 96).inOrder()
    }

    @Test
    fun invalidPerformanceDataIsRejectedBeforeItReachesTheEngine() {
        assertThrows(IllegalArgumentException::class.java) { Synth(notes = listOf(48, 48)) }
        assertThrows(IllegalArgumentException::class.java) { Synth(octave = 3) }
        assertThrows(IllegalArgumentException::class.java) { Synth().withValue(0, Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { ModulationRoute(7, 5, .5f) }
        assertThrows(IllegalArgumentException::class.java) { ModulationRoute(0, 0, Float.NaN) }
    }

    @Test
    fun unusedLfoDestinationsAreRemovedWithoutChangingValidRoutesOrSlots() {
        val valid = listOf(
            ModulationRoute(6, 56, -.35f, 2, enabled = false),
            ModulationRoute(5, 11, .4f, 4),
            ModulationRoute(7, SharedLfo.EFFECT_LAST, .2f, 6),
            ModulationRoute(0, SharedLfo.DELAY_SEND, .5f, 8)
        )
        val unused = listOf(1, 57, 58, 59, 60).map { ModulationRoute(6, it, .5f) } +
            ModulationRoute(0, 60, .5f)
        val performance = Performance(
            lfos = listOf(SharedLfo(routes = valid + unused)) + List(3) { SharedLfo() }
        )
        val loaded = Json.decodeFromString<Performance>(Json.encodeToString(Performance.serializer(), performance))
        assertThat(loaded.lfos[0].routes).containsExactlyElementsIn(valid).inOrder()
        assertThat(performance.lfos[0].withValidRoutes()).isEqualTo(loaded.lfos[0])
        assertThat(valid.all { LfoDestinations.supports(it.channel, it.parameter) }).isTrue()
        assertThat(unused.none { LfoDestinations.supports(it.channel, it.parameter) }).isTrue()
    }

    @Test
    fun expressionAndDisabledDestinationSurvivePresetRoundTrip() = runBlocking {
        val expression = StepExpression.initial().withVelocity(7, 63, 42)
            .withNote(7, 63, 60).withNote(6, 17, 24)
        val lfo = SharedLfo(routes = listOf(ModulationRoute(7, 36, -.35f, 2, enabled = false)))
        val patch = defaultPatch().copy(
            performance = Performance(
                expression = expression,
                lfos = listOf(lfo, SharedLfo(), SharedLfo(), SharedLfo())
            )
        )
        assertThat(patch.toEntity("Expression").toPatch().performance).isEqualTo(patch.performance)
        assertThat(Json.decodeFromString<StepExpression>("{}").velocity(7, 63)).isEqualTo(100)
        assertThat(defaultPatch().performance.expression.velocity(7, 63)).isEqualTo(75)
    }

    @Test
    fun twoLfoPresetsKeepEverySyncDivisionAndAppendDisabledLfos() {
        val oldBeats = listOf(16f, 8f, 4f, 2f, 1f, .5f, .25f, .125f, .0625f)
        oldBeats.forEachIndexed { division, beats ->
            val legacy = """{"lfos":[{"rate":${division / 8f},"routes":[
                |{"channel":0,"parameter":0,"depth":0.25}]},{}]}
            """.trimMargin()
            val converted = Json.decodeFromString<Performance>(legacy)
            assertThat(converted.lfos).hasSize(4)
            assertThat(SharedLfo.beats[(converted.lfos[0].rate * 10).roundToInt()]).isEqualTo(beats)
            assertThat(converted.lfos[0].routes).containsExactly(ModulationRoute(0, 0, .25f))
            assertThat(converted.lfos[0].enabled).isTrue()
            assertThat(converted.lfos.drop(2)).containsExactly(SharedLfo(), SharedLfo())
            assertThat(Json.decodeFromString<Performance>(Json.encodeToString(Performance.serializer(), converted)))
                .isEqualTo(converted)
        }
        val free = Json.decodeFromString<Performance>("""{"lfos":[{"sync":false,"rate":0.7},{}]}""")
        assertThat(free.lfos[0].rate).isEqualTo(.7f)
    }

    @Test
    fun allFourLfosAndEffectDestinationsSurvivePresetRoundTrip() = runBlocking<Unit> {
        val lfos = List(4) { index ->
            SharedLfo(routes = listOf(ModulationRoute(7, SharedLfo.EFFECT_FIRST + index, -.5f, index)))
        }
        val patch = defaultPatch().copy(performance = Performance(lfos = lfos))
        assertThat(patch.toEntity("Four LFOs").toPatch().performance).isEqualTo(patch.performance)
        assertThat(SharedLfo.divisionIndices(8)).doesNotContain(1)
        assertThat(SharedLfo.divisionIndices(64)).contains(0)
        assertThrows(IllegalArgumentException::class.java) { ModulationRoute(7, SharedLfo.EFFECT_LAST + 1, .5f) }
    }
}
