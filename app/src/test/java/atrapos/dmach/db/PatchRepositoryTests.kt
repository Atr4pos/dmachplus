package atrapos.dmach.db

import atrapos.dmach.data.Pan
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Steps
import atrapos.dmach.data.Swing
import atrapos.dmach.data.Tempo
import atrapos.dmach.db.PatchRepository.Companion.toEntity
import atrapos.dmach.db.PatchRepository.Companion.toPatch
import atrapos.dmach.patch.state.DismissAction
import atrapos.dmach.patch.state.LoadAction
import atrapos.dmach.patch.state.LoadResult
import atrapos.dmach.patch.state.PatchProcessor
import com.google.common.truth.Truth.assertThat
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class PatchRepositoryTests {

    @Test
    fun earlyUpdateAllowsActivePatchInitializationAndKeepsItsEdit() = runBlocking {
        withTimeout(5000) {
            val repository = PatchRepository(TestPatchDao())
            val update = async(start = CoroutineStart.UNDISPATCHED) {
                repository.updatePatch { it.copy(tempo = Tempo(137)) }
            }

            repository.activePatchWithSource().first()

            assertThat(update.await().tempo).isEqualTo(Tempo(137))
            assertThat(repository.unsavedPatch().tempo).isEqualTo(Tempo(137))
        }
    }

    @Test
    fun legacyTempoIsCappedForPlaybackAndBrowsingWithoutChangingStoredRow() = runBlocking {
        val patch = TestPatchDao().patch
        val entity = patch.toEntity(patch.title).copy(tempo = 1000)
        val dao = mock<PatchDao>()
        val row = PatchMetadata(entity.title, entity.bank, entity.swing, entity.tempo, entity.steps)
        whenever(dao.getPresetEntries()).thenReturn(flowOf(listOf(row)))

        assertThat(PatchRepository(dao).presetEntries().first().single().tempo).isEqualTo(420)
        assertThat(entity.toPatch().tempo).isEqualTo(Tempo(420))
        assertThat(entity.tempo).isEqualTo(1000)
        assertThat(entity.copy(tempo = 419).toPatch().tempo).isEqualTo(Tempo(419))
    }

    @Test
    fun legacyPresetSwingIsCappedWithoutChangingStoredRow() = runBlocking {
        val patch = TestPatchDao().patch
        val entity = patch.toEntity(patch.title).copy(swing = 75)

        assertThat(entity.toPatch().swing).isEqualTo(Swing(50))
        assertThat(entity.swing).isEqualTo(75)
        assertThat(entity.copy(swing = 25).toPatch().swing).isEqualTo(Swing(25))
    }

    @Test
    fun unsavedPatchWaitsUntilActivePatchHasLoaded() = runBlocking {
        val repository = PatchRepository(TestPatchDao())
        val unsavedPatch = async(start = CoroutineStart.UNDISPATCHED) {
            repository.unsavedPatch()
        }

        val activePatch = repository.activePatchWithSource().first().first

        assertThat(unsavedPatch.await()).isEqualTo(activePatch)
    }

    @Test
    fun cancelingPresetScreenAndReobservingActivePatchPreservesAllEdits() = runBlocking {
        val repository = PatchRepository(TestPatchDao())
        val saved = repository.activePatchWithSource().first().first
        val draft = editedPatch(saved)
        repository.acceptPatch(draft)

        PatchProcessor(repository)(flowOf(LoadAction, DismissAction)).toList()

        assertThat(repository.unsavedPatch()).isEqualTo(draft)
        assertThat(repository.activePatchWithSource().first().first).isEqualTo(draft)
        assertThat(repository.unsavedPatch()).isEqualTo(draft)
    }

    @Test
    fun hiddenModalPitchAndEquivalentDefaultSeedsDoNotMarkTheDraftEdited() = runBlocking {
        val initial = TestPatchDao().patch
        val effects = initial.effects.copy(modal = initial.effects.modal.copy(tune = 180, rememberedPitch = 127))
        val dao = mock<PatchDao>()
        val row = initial.copy(effects = effects).toEntity(initial.title)
        whenever(dao.getActivePatch()).thenReturn(row)
        whenever(dao.findPatch(initial.title, initial.bank)).thenReturn(row)
        whenever(dao.selectPatch(initial.title, initial.bank)).thenReturn(1)
        whenever(dao.observeActivePatchExists()).thenReturn(flowOf(true))
        val repository = PatchRepository(dao)
        val saved = repository.activePatchWithSource().first().first
        val restored = saved.effects.withParameter("MODAL", 5, .5f).withParameter("MODAL", 5, 0f)
        val lfos = saved.performance.lfos.mapIndexed { index, lfo -> lfo.copy(seed = index + 1) }
        val draft = saved.copy(effects = restored, performance = saved.performance.copy(lfos = lfos))
        repository.acceptPatch(draft)
        assertThat(repository.unsavedPatch().effects.modal.rememberedPitch).isEqualTo(180)
        assertThat(repository.selectIfClean(saved.title, saved.bank)).isNull()

        repository.acceptPatch(draft.copy(effects = restored.withParameter("MODAL", 1, 0f)))
        assertThat(repository.selectIfClean(saved.title, saved.bank)).isEqualTo(saved.bank)
        val changed = lfos.toMutableList().apply { this[0] = first().copy(seed = 2) }
        repository.acceptPatch(draft.copy(performance = draft.performance.copy(lfos = changed)))
        assertThat(repository.selectIfClean(saved.title, saved.bank)).isEqualTo(saved.bank)
    }

    @Test
    fun repeatedUnchangedDatabaseEmissionPreservesAllEdits() = runBlocking {
        val saved = TestPatchDao().patch
        val entity = saved.toEntity(saved.title)
        val dao = mock<PatchDao>()
        whenever(dao.getActivePatch()).thenReturn(entity)
        whenever(dao.observeActivePatchExists()).thenReturn(flowOf(true, true))
        val repository = PatchRepository(dao)
        val draft = editedPatch(saved)
        var firstEmission = true

        val observed = repository.activePatchWithSource().onEach {
            if (firstEmission) {
                firstEmission = false
                repository.acceptPatch(draft)
            }
        }.toList()

        assertThat(observed).containsExactly(saved to repository.draftRevision)
        assertThat(repository.unsavedPatch()).isEqualTo(draft)
    }

    @Test
    fun explicitSamePresetReloadIsEmittedButUnchangedNotificationsAreNot() = runBlocking {
        val saved = TestPatchDao().patch
        val entity = saved.toEntity(saved.title)
        val dao = mock<PatchDao>()
        lateinit var repository: PatchRepository
        whenever(dao.findPatch(saved.title, saved.bank)).thenReturn(entity)
        whenever(dao.selectPatch(saved.title, saved.bank)).thenReturn(1)
        whenever(dao.getActivePatch()).thenReturn(entity)
        whenever(dao.observeActivePatchExists()).thenReturn(
            flow {
                emit(true)
                repository.selectPatch(saved.title, saved.bank)
                emit(true)
                emit(true)
            }
        )
        repository = PatchRepository(dao)

        val observed = repository.activePatchWithSource().toList()
        assertThat(observed.map { it.first }).containsExactly(saved, saved).inOrder()
        assertThat(observed.last().second).isGreaterThan(observed.first().second)
        assertThat(observed.last().second).isEqualTo(repository.draftRevision)
    }

    @Test
    fun browserUsesMetadataWithoutDecodingPatchPayloads(): Unit = runBlocking {
        val dao = mock<PatchDao>()
        val row = PatchMetadata("Malformed payload is irrelevant", "Factory", 0, 120, 16)
        whenever(dao.getPresetEntries()).thenReturn(flowOf(listOf(row)))

        val entry = PatchRepository(dao).presetEntries().first().single()

        assertThat(entry.title).isEqualTo(row.title)
        assertThat(entry.tempo).isEqualTo(row.tempo)
        verify(dao).getPresetEntries()
    }

    @Test
    fun explicitlySelectingTheSamePresetStillLoadsItsSavedValues() = runBlocking {
        val repository = PatchRepository(TestPatchDao())
        val saved = repository.activePatchWithSource().first().first
        repository.acceptPatch(editedPatch(saved))

        repository.selectPatch(saved.title, saved.bank)

        assertThat(repository.activePatchWithSource().first().first).isEqualTo(saved)
        assertThat(repository.unsavedPatch()).isEqualTo(saved)
    }

    @Test
    fun factorySelectionResetsBaselineAndPersistsActiveIdentity() = runBlocking {
        val saved = TestPatchDao().patch
        val factory = saved.copy(title = "Factory test", bank = PatchBank.FACTORY)
        val entity = factory.toEntity(factory.title)
        var current = saved.toEntity(saved.title)
        val dao = mock<PatchDao>()
        whenever(dao.getActivePatch()).thenAnswer { current }
        whenever(dao.observeActivePatchExists()).thenReturn(flowOf(true))
        whenever(dao.findPatch(factory.title, factory.bank)).thenReturn(entity.copy(active = false))
        whenever(dao.selectPatch(factory.title, factory.bank)).thenAnswer {
            current = entity
            1
        }
        val repository = PatchRepository(dao)
        repository.activePatchWithSource().first()

        assertThat(repository.selectPatch(factory.title, factory.bank)).isEqualTo(1)
        assertThat(repository.unsavedPatch()).isEqualTo(factory)
        assertThat(repository.selectIfClean(factory.title, factory.bank)).isNull()
        val draft = factory.copy(tempo = Tempo(147))
        repository.acceptPatch(draft)
        assertThat(repository.activePatchWithSource().first().first).isEqualTo(draft)
        assertThat(repository.selectIfClean(factory.title, factory.bank)).isEqualTo(factory.bank)

        repository.selectPatch(factory.title, factory.bank)
        assertThat(repository.unsavedPatch()).isEqualTo(factory)
        assertThat(repository.selectIfClean(factory.title, factory.bank)).isNull()

        current = entity.copy(tempo = 155)
        assertThat(repository.activePatchWithSource().first().first.tempo).isEqualTo(Tempo(155))
    }

    @Test
    fun coldPresetBrowserLoadsActiveRowAndPreservesPreviousRecoverySnapshot(): Unit = runBlocking {
        val saved = TestPatchDao().patch
        val dao = mock<PatchDao>()
        whenever(dao.getActivePatch()).thenReturn(saved.toEntity(saved.title))
        whenever(dao.observeActivePatchExists()).thenReturn(flowOf(true))
        whenever(dao.findPatch("Untitled", PatchBank.USER)).thenReturn(
            editedPatch(saved).toEntity("Untitled").copy(active = false)
        )
        val repository = PatchRepository(dao)

        val result = withTimeout(5000) { PatchProcessor(repository)(flowOf(LoadAction)).first() }

        assertThat(result).isEqualTo(LoadResult(saved.title))
        assertThat(repository.unsavedPatch()).isEqualTo(saved)
        whenever(dao.findPatch(saved.title, saved.bank)).thenReturn(saved.toEntity(saved.title))
        whenever(dao.selectPatch(saved.title, saved.bank)).thenReturn(1)
        assertThat(repository.selectIfClean(saved.title, saved.bank)).isNull()
        verify(dao, never()).internalReplacePatch(any())
    }

    @Test
    fun factoryWorkingCopySnapshotsOnlyIntoUser() = runBlocking {
        val factory = TestPatchDao().patch.copy(bank = PatchBank.FACTORY)
        val dao = mock<PatchDao>()
        whenever(dao.getActivePatch()).thenReturn(factory.toEntity(factory.title))
        whenever(dao.observeActivePatchExists()).thenReturn(flowOf(true))
        val edited = factory.copy(tempo = Tempo(137))
        val expected = edited.toEntity("Untitled", PatchBank.USER).copy(id = 3, active = false, savedOrder = 17)
        whenever(dao.findPatch("Untitled", PatchBank.USER)).thenReturn(expected.copy(tempo = 138))
        whenever(dao.internalReplacePatch(any())).thenReturn(1L)
        val repository = PatchRepository(dao)
        repository.activePatchWithSource().first()

        repeat(2) { repository.snapshotWorkingPatch() }
        verify(dao, never()).internalReplacePatch(any())
        repository.updatePatch { edited }
        repository.snapshotWorkingPatch()

        val snapshot = argumentCaptor<PatchEntity>()
        verify(dao).internalReplacePatch(snapshot.capture())
        assertThat(snapshot.firstValue).isEqualTo(expected)
        whenever(dao.findPatch("Untitled", PatchBank.USER)).thenReturn(expected)
        repository.snapshotWorkingPatch()
        verify(dao).internalReplacePatch(any())
        assertThat(snapshot.firstValue.title).isEqualTo("Untitled")
        assertThat(snapshot.firstValue.bank).isEqualTo(PatchBank.USER)
        assertThat(snapshot.firstValue.savedOrder).isEqualTo(17L)
        assertThat(repository.unsavedPatch()).isEqualTo(edited)
    }

    @Test
    fun deletingAnEditedActiveFactoryPresetKeepsAUserDraft() = runBlocking {
        val factory = TestPatchDao().patch.copy(bank = PatchBank.FACTORY)
        val entity = factory.toEntity(factory.title)
        val fallback = atrapos.dmach.data.defaultPatch()
        val fallbackEntity = fallback.toEntity("init")
        var current = entity
        val dao = mock<PatchDao>()
        whenever(dao.getActivePatch()).thenAnswer { current }
        whenever(dao.observeActivePatchExists()).thenReturn(flowOf(true))
        whenever(dao.findPatch(factory.title, factory.bank)).thenReturn(entity)
        whenever(dao.findPatch("init", PatchBank.USER)).thenReturn(fallbackEntity)
        whenever(dao.deletePatchWithFallback(factory.title, factory.bank)).thenAnswer {
            current = fallbackEntity
            1
        }
        val repository = PatchRepository(dao)
        repository.activePatchWithSource().first()
        val draft = factory.copy(tempo = Tempo(147), swing = Swing(31))
        repository.acceptPatch(draft)
        assertThat(repository.deletePatch(factory.title, factory.bank)).isEqualTo(1)
        val expected = draft.copy(title = "Untitled", bank = PatchBank.USER)
        assertThat(repository.unsavedPatch()).isEqualTo(expected)
        assertThat(repository.activePatchWithSource().first().first).isEqualTo(expected)
        assertThat(repository.selectIfClean("init", PatchBank.USER)).isEqualTo(PatchBank.USER)
    }

    private fun editedPatch(saved: Patch): Patch = saved.copy(
        sequence = (0 until 32).map { (it % 7) + 1 }.toPersistentList(),
        mutedChannels = persistentSetOf(1, 5),
        channels = saved.channels.mapIndexed { index, channel ->
            channel.copy(
                pan = Pan((index + 1) / 10f),
                selectedSetting = channel.settings.lastIndex,
                settings = channel.settings.map { it.copy(x = 0.25f, y = 0.75f) }.toPersistentList()
            )
        }.toPersistentList(),
        selectedChannel = 4,
        tempo = Tempo(147),
        swing = Swing(31),
        steps = Steps(12)
    )
}
