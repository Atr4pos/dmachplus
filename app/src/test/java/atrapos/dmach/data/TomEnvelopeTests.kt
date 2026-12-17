package atrapos.dmach.data

import atrapos.dmach.db.PatchRepository.Companion.toEntity
import atrapos.dmach.db.PatchRepository.Companion.toPatch
import com.google.common.truth.Truth.assertThat
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.runBlocking
import org.junit.Test

class TomEnvelopeTests {

    @Test
    fun legacyTomReceivesNeutralEnvelopeWithoutChangingOtherPresetValues() = runBlocking {
        val original = defaultPatch()
        val tom = original.channels[3].copy(
            settings = original.channels[3].settings.take(1).map { it.copy(x = .2f, y = .8f) },
            pan = Pan(.7f)
        )
        val legacy = original.copy(channels = original.channels.set(3, tom))
        val entity = legacy.toEntity(legacy.title)

        val loaded = entity.toPatch()

        assertThat(loaded).isEqualTo(
            legacy.copy(channels = legacy.channels.set(3, tom.withTomEnvelope()))
        )
        assertThat(loaded.channels[3].settings[1]).isEqualTo(defaultTomEnvelope())
        assertThat(loaded.channels[3].settings[2]).isEqualTo(defaultTomBlend())
        assertThat(legacy.channels[3].settings).hasSize(1)
    }

    @Test
    fun editedEnvelopeSurvivesSavingAndRepeatedLoading() = runBlocking {
        val original = defaultPatch()
        val tom = original.channels[3].copy(
            selectedSetting = 1,
            settings = original.channels[3].settings.mapIndexed { index, setting ->
                if (index == 1) setting.copy(x = .9f, y = .8f) else setting
            }
        )
        val edited = original.copy(
            channels = original.channels.mapIndexed { index, channel ->
                if (index == 3) tom else channel
            }.toPersistentList()
        )

        val loaded = edited.toEntity(edited.title).toPatch()

        assertThat(loaded).isEqualTo(edited)
        assertThat(loaded.toEntity(loaded.title).toPatch()).isEqualTo(edited)
    }
}
