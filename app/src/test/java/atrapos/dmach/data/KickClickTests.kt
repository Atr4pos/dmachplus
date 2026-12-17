package atrapos.dmach.data

import atrapos.dmach.db.PatchRepository.Companion.toEntity
import atrapos.dmach.db.PatchRepository.Companion.toPatch
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test

class KickClickTests {

    @Test
    fun legacyKickLoadsWithoutAddingRemovedControls() = runBlocking {
        val original = defaultPatch()
        val kick = original.channels[0].copy(
            settings = original.channels[0].settings.take(4).map { it.copy(x = .2f, y = .8f) },
            selectedSetting = 3,
            pan = Pan(.7f)
        )
        val legacy = original.copy(channels = original.channels.set(0, kick))
        val entity = legacy.toEntity(legacy.title)

        val loaded = entity.toPatch()

        val expectedKick = kick.copy(settings = kick.settings + defaultKickAttackPhase())
        assertThat(loaded).isEqualTo(legacy.copy(channels = legacy.channels.set(0, expectedKick)))
        assertThat(loaded.channels[0].settings).hasSize(5)
        assertThat(loaded.channels[0].settings.last().x).isEqualTo(.5f)
        assertThat(loaded.channels[0].settings.last().y).isEqualTo(.25f)
        assertThat(kick.settings).hasSize(4)
    }

    @Test
    fun removedClickIsDiscardedAndSelectedPageIsClampedOnLoad() = runBlocking {
        val original = defaultPatch()
        val kick = original.channels[0].copy(
            selectedSetting = 5,
            settings = original.channels[0].settings.map {
                if (it.hIndex == 10) it.copy(x = .8f, y = .6f) else it
            } + Setting("Click Length", "Click Tone", 8, 9, .9f, .2f)
        )
        val edited = original.copy(channels = original.channels.set(0, kick))

        val loaded = edited.toEntity(edited.title).toPatch()

        val expectedKick = kick.copy(settings = kick.settings.take(5), selectedSetting = 4)
        val expected = original.copy(channels = original.channels.set(0, expectedKick))
        assertThat(loaded).isEqualTo(expected)
        assertThat(loaded.toEntity(loaded.title).toPatch()).isEqualTo(expected)
        assertThat(loaded.channels[0].settings).hasSize(5)
    }
}
