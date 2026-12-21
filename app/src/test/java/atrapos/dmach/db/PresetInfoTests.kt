package atrapos.dmach.db

import atrapos.dmach.data.PresetInfo
import atrapos.dmach.data.Swing
import atrapos.dmach.data.Tempo
import atrapos.dmach.db.PatchRepository.Companion.toEntity
import atrapos.dmach.machine.state.ViewState
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class PresetInfoTests {

    @Test
    fun toolbarReusesMatchingStateAndIgnoresEarlierDrafts() {
        val state = ViewState(title = "A", lfoSource = 2L)
        val info = PresetInfo(state.title, state.tempo, state.swing, state.bank)
        assertThat(state.withPresetInfo(info, 2L)).isSameInstanceAs(state)
        val edits = listOf(
            info.copy(title = "B"),
            info.copy(bank = "Factory"),
            info.copy(tempo = Tempo(137)),
            info.copy(swing = Swing(31))
        )
        for (edit in edits) {
            assertThat(state.withPresetInfo(edit, 1L)).isSameInstanceAs(state)
            val updated = state.withPresetInfo(edit, 2L)
            assertThat(updated).isNotSameInstanceAs(state)
            assertThat(PresetInfo(updated.title, updated.tempo, updated.swing, updated.bank)).isEqualTo(edit)
        }
    }

    @Test
    fun workingNameTempoAndSwingChangesReachTheSummary() = runBlocking {
        val repository = PatchRepository(TestPatchDao())
        val saved = repository.activePatchWithSource().first().first
        var draft = saved
        var changes = 0

        val observed = repository.presetInfoWithSource().onEach {
            draft = when (changes++) {
                0 -> draft.copy(tempo = Tempo(147))
                1 -> draft.copy(swing = Swing(31))
                2 -> draft.copy(title = "Updated name")
                else -> draft.copy(bank = PatchBank.FACTORY)
            }
            repository.acceptPatch(draft)
        }.take(5).toList()

        assertThat(observed.map { it.second }.toSet()).containsExactly(repository.draftRevision)
        assertThat(observed.map { it.first }).containsExactly(
            PresetInfo(saved.title, saved.tempo, saved.swing),
            PresetInfo(saved.title, Tempo(147), saved.swing),
            PresetInfo(saved.title, Tempo(147), Swing(31)),
            PresetInfo("Updated name", Tempo(147), Swing(31)),
            PresetInfo("Updated name", Tempo(147), Swing(31), PatchBank.FACTORY)
        ).inOrder()
    }

    @Test
    fun collectingTheSummaryAgainReturnsCurrentValuesWithoutChangingTheDraft() = runBlocking {
        val repository = PatchRepository(TestPatchDao())
        val saved = repository.activePatchWithSource().first().first
        val draft = saved.copy(title = "Edited", tempo = Tempo(165), swing = Swing(22))
        repository.acceptPatch(draft)

        repeat(2) {
            assertThat(repository.presetInfoWithSource().first())
                .isEqualTo(PresetInfo("Edited", Tempo(165), Swing(22)) to repository.draftRevision)
        }
        assertThat(repository.unsavedPatch()).isEqualTo(draft)
    }

    @Test
    fun loadingAnotherSavedPresetUpdatesAllThreeValuesTogether() = runBlocking {
        val first = TestPatchDao().patch
        val second = first.copy(title = "Another preset", tempo = Tempo(92), swing = Swing(18))
        val dao = mock<PatchDao>()
        whenever(dao.observeActivePatchExists()).thenReturn(
            flow {
                for (patch in listOf(first, second)) {
                    val entity = patch.toEntity(patch.title)
                    // Model the current database row as each invalidation arrives.
                    whenever(dao.getActivePatch()).thenReturn(entity)
                    emit(true)
                }
            }
        )
        val repository = PatchRepository(dao)
        val observed = mutableListOf<PresetInfo>()

        repository.activePatchWithSource().onEach { (_, source) ->
            val (info, revision) = repository.presetInfoWithSource().first()
            assertThat(revision).isEqualTo(source)
            observed += info
        }.toList()

        assertThat(observed).containsExactly(
            PresetInfo(first.title, first.tempo, first.swing),
            PresetInfo(second.title, second.tempo, second.swing)
        ).inOrder()
    }
}
