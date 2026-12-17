package atrapos.dmach.db

import atrapos.dmach.data.BassEnvelope
import atrapos.dmach.data.BassSynth
import atrapos.dmach.data.Pan
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Position
import atrapos.dmach.data.Setting
import atrapos.dmach.data.defaultBassChannel
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.data.withBassAdEnvelope
import atrapos.dmach.data.withPan
import atrapos.dmach.data.withPosition
import atrapos.dmach.data.withSelectedSetting
import atrapos.dmach.data.withUpdatedBassPadLayout
import atrapos.dmach.db.PatchRepository.Companion.toEntity
import atrapos.dmach.db.PatchRepository.Companion.toPatch
import com.google.common.truth.Truth.assertThat
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.runBlocking
import org.junit.Test

class BassPresetTests {

    @Test
    fun newBassControlsSurviveDatabaseRoundTripWithSequenceAndOtherVoices() = runBlocking {
        val draft = defaultPatch().copy(selectedChannel = 6).let { patch ->
            patch.copy(
                performance = patch.performance.copy(
                    bass = BassSynth()
                        .withValue(15, 1f).withValue(40, .72f).withValue(64, .37f)
                )
            )
        }
        assertThat(draft.toEntity("Noise percussion").toPatch()).isEqualTo(draft.copy(title = "Noise percussion"))
    }

    @Test
    fun presetWithoutNewBassControlsLoadsInitAndPreservesMusicalData() = runBlocking {
        val draft = defaultPatch().copy(selectedChannel = 6).withPosition(Position(.3f, .72f))
        val row = draft.toEntity("Older bass").copy(performance = "{}")
        val loaded = row.toPatch()
        assertThat(loaded.performance.bass).isEqualTo(BassSynth.legacy())
        assertThat(loaded.channels).isEqualTo(draft.channels)
        assertThat(loaded.sequence).isEqualTo(draft.sequence)
        assertThat(loaded.effects).isEqualTo(draft.effects)
    }

    @Test
    fun multipleMutesSurvivePresetReloadAndIndividualUnmute() = runBlocking {
        val original = defaultPatch().copy(mutedChannels = persistentSetOf(0, 3, 6), selectedChannel = 6)
        val saved = original.toEntity("Multiple mutes")
        val loaded = saved.toPatch()
        assertThat(loaded.mutedChannels).containsExactly(0, 3, 6)
        val edited = loaded.copy(mutedChannels = loaded.mutedChannels.remove(3))
        val reloaded = edited.toEntity("Multiple mutes").toPatch()
        assertThat(reloaded.mutedChannels).containsExactly(0, 6)
        assertThat(reloaded.sequence).isEqualTo(original.sequence)
        assertThat(reloaded.channels).isEqualTo(original.channels)
        assertThat(saved.toPatch().mutedChannels).isEqualTo(persistentSetOf(0, 3, 6))
    }

    @Test
    fun initSelectsRetroWhileMissingTrackSelectionDefaultsToBassDrum() = runBlocking {
        val draft = defaultPatch()
        assertThat(draft.selectedChannel).isEqualTo(7)
        assertThat(draft.sequence).isEqualTo(Patch.EMPTY_SEQUENCE)
        assertThat(draft.channels[6].settings.first().y).isEqualTo(.79670024f)
        assertThat(draft.performance.synth.values[47]).isEqualTo(.8f)
        val row = draft.toEntity(draft.title)
        assertThat(row.toPatch().channels[6].settings.first().y).isEqualTo(.79670024f)
        assertThat(row.copy(selected = -1).toPatch().selectedChannel).isEqualTo(0)
        assertThat(row.copy(selected = 6).toPatch().selectedChannel).isEqualTo(6)
        assertThat(row.copy(selected = 3).toPatch().selectedChannel).isEqualTo(3)
    }

    @Test
    fun legacyPresetLoadsWithOriginalDrumsAndAnEmptyBassLane() = runBlocking {
        val legacy = defaultPatch().copy(
            sequence = List(32) { it % 8 }.toPersistentList(),
            channels = defaultPatch().channels.take(6).toPersistentList(),
            mutedChannels = persistentSetOf(0, 5),
            selectedChannel = 5
        )
        val row = legacy.toEntity("Legacy preset")

        val loaded = row.toPatch()

        for (group in 0..1) {
            assertThat(loaded.sequence.drop(group * 64).take(16)).isEqualTo(legacy.sequence.drop(group * 16).take(16))
            assertThat(loaded.sequence.drop(group * 64 + 16).take(48)).containsExactlyElementsIn(List(48) { 0 })
        }
        assertThat(loaded.sequence.drop(128)).containsExactlyElementsIn(List(64) { 0 })
        assertThat(loaded.channels.take(6)).isEqualTo(legacy.channels)
        assertThat(loaded.channels[6].name).isEqualTo("bas")
        assertThat(loaded.mutedChannels).isEqualTo(legacy.mutedChannels)
        assertThat(loaded.selectedChannel).isEqualTo(5)
        assertThat(loaded.tempo).isEqualTo(legacy.tempo)
        assertThat(loaded.swing).isEqualTo(legacy.swing)
        assertThat(loaded.steps).isEqualTo(legacy.steps)
        assertThat(row).isEqualTo(legacy.toEntity("Legacy preset"))
    }

    @Test
    fun bassPatternMutePanAndAllSoundPagesSurviveSavingAndReloading() = runBlocking {
        var draft = defaultPatch().copy(
            sequence = (List(128) { it % 8 } + List(64) { it % 2 }).toPersistentList(),
            mutedChannels = persistentSetOf(1, 6),
            selectedChannel = 6
        ).withPan(Pan(.8f))
        repeat(6) { page ->
            draft = draft.withSelectedSetting(page).withPosition(Position((page + 1) * .1f, (page + 1) * .1f))
        }
        draft = draft.copy(title = "Bass preset")

        val loaded = draft.toEntity(draft.title).toPatch()

        assertThat(loaded).isEqualTo(draft)
        assertThat(loaded.channels.take(6)).isEqualTo(defaultPatch().channels.take(6))
    }

    @Test
    fun oldFactoryLayoutConvertsOnceAndPreservesOtherMusicalFields() = runBlocking {
        val old = defaultBassChannel().copy(
            settings = listOf(
                Setting("Pitch", "Gain", 0, 9, .3f, .6f),
                Setting("Decay", "Attack", 2, 1, .7f, .5f),
                Setting("Low-pass", "Filter Q", 4, 5, .4f, .2f),
                Setting("Release", "Gate Length", 6, 7, .32f, .4f),
                Setting("Square Morph", "Saw Morph", 3, 8, .2f, .8f),
                Setting("Glide", "Sustain", 10, 11, 1f, 1f)
            ),
            pan = Pan(.7f)
        )
        val draft = defaultPatch().copy(channels = defaultPatch().channels.set(6, old))
        val row = draft.toEntity("Old factory")
        val loaded = row.toPatch()
        val bass = loaded.channels[6]
        assertThat(bass.settings[0].position).isEqualTo(Position(.3f, .6f))
        assertThat(bass.settings[2].position).isEqualTo(Position(.4f, .2f))
        assertThat(bass.settings[3].position).isEqualTo(Position(.2f, .8f))
        assertThat(bass.settings[4].x).isEqualTo(.5f)
        assertThat(bass.settings[5].x).isEqualTo(.5f)
        assertThat(BassEnvelope.adAttackMs(bass.settings[1].y)).isWithin(.001).of(kotlin.math.sqrt(41.0))
        assertThat(BassEnvelope.adDecayMs(bass.settings[1].x)).isWithin(.001).of(265.026)
        assertThat(bass.pan).isEqualTo(old.pan)
        assertThat(loaded.channels.take(6)).isEqualTo(draft.channels.take(6))
        assertThat(loaded.sequence).isEqualTo(draft.sequence)
        assertThat(row).isEqualTo(draft.toEntity("Old factory"))
        assertThat(loaded.toEntity(loaded.title).toPatch()).isEqualTo(loaded)
    }

    @Test
    fun earliestBassLayoutsStillPassThroughLegacyConversion() {
        val old = defaultBassChannel().copy(
            settings = listOf(
                Setting("Pitch", "Saw", 0, 8, .6f, .8f),
                Setting("Attack", "Decay", 1, 2, 1f, .73f),
                Setting("Filter", "Filter Q", 4, 5, .65f, .3f),
                Setting("Saturation", "Gate Length", 6, 7, .2f, .4f),
                Setting("Square Morph", "Gain", 3, 9, .25f, .45f)
            )
        )
        val bass = old.withUpdatedBassPadLayout(15).withBassAdEnvelope(15)
        assertThat(BassEnvelope.adAttackMs(bass.settings[1].y)).isWithin(.001).of(125.0)
        assertThat(bass.settings[0].position).isEqualTo(Position(.6f, .45f))
        assertThat(bass.settings[3].position).isEqualTo(Position(.25f, .6f))
        assertThat(bass.withUpdatedBassPadLayout(15).withBassAdEnvelope(15)).isEqualTo(bass)
    }
}
