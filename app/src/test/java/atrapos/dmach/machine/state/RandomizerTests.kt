package atrapos.dmach.machine.state

import atrapos.dmach.data.BassControls
import atrapos.dmach.data.BassPitch
import atrapos.dmach.data.BassSynth
import atrapos.dmach.data.Patch
import atrapos.dmach.data.defaultPatch
import com.google.common.truth.Truth.assertThat
import kotlin.math.sqrt
import kotlin.random.Random
import kotlinx.collections.immutable.toPersistentList
import org.junit.Test

class RandomizerTests {

    private class FixedDraw(
        private val draw: Float
    ) : Randomizer {
        override fun nextSequence() = Randomizer.DEFAULT.nextSequence()
        override fun nextFloat() = draw
        override fun nextInt() = 0
    }

    @Test
    fun activeStepsUseSeededMasksAndPreserveHiddenCellsAndFollowingDraw() {
        val generated = List(Patch.GROUPS * Patch.STEPS) { if (it < 2 * Patch.STEPS) it % 8 else it % 4 }
            .toPersistentList()
        val previous = generated.map { it xor 3 }.toPersistentList()
        for (steps in listOf(1, 16, 17, 63, 64)) {
            val draws = Random(44)
            val reference = Random(44)
            val generator = object : Randomizer {
                override fun nextSequence() = generated
                override fun nextFloat() = draws.nextFloat()
                override fun nextInt() = draws.nextInt()
            }
            val expected = generated.mapIndexed { index, value ->
                when {
                    index % Patch.STEPS >= steps -> previous[index]
                    steps <= Patch.PAGE_STEPS -> value
                    else -> Patch.MASKS.fold(0) { result, mask ->
                        if (value and mask != 0 && reference.nextFloat() < sqrt(16f / steps)) result or mask else result
                    }
                }
            }
            val actual = generator.nextSequence(steps, previous)
            assertThat(actual).isEqualTo(expected)
            assertThat(draws.nextInt()).isEqualTo(reference.nextInt())

            val production = Randomizer.DEFAULT.nextSequence(steps, previous)
            for (index in previous.indices) {
                if (index % Patch.STEPS >= steps) assertThat(production[index]).isEqualTo(previous[index])
            }
        }
    }

    @Test
    fun bassRandomChangesTimbreAndPreservesArticulationAcrossAllModes() {
        val original = BassSynth().withValue(28, .75f).withValue(29, .37f)
            .withValue(30, .75f).withValue(64, .63f)
        for (mode in SoundMode.entries) {
            val sound = FixedDraw(.6f).nextBassSound(original, mode)
            assertThat(sound).isNotEqualTo(original)
            for (id in listOf(28, 29, 30, 64)) {
                assertThat(sound.values[id]).isEqualTo(original.values[id])
            }
        }
    }

    @Test
    fun bassRandomEndpointDrawsStayNormalizedAndSelectValidDiscreteCenters() {
        val choices = BassControls.pages.flatMap { it.second }.filter { it.choices.isNotEmpty() && it.id !in 28..30 }
        for (mode in SoundMode.entries) {
            for (draw in listOf(0f, .5f, 1f)) {
                val sound = FixedDraw(draw).nextBassSound(BassSynth(), mode)
                assertThat(sound.values.all { it.isFinite() && it in 0f..1f }).isTrue()
                for (control in choices) {
                    val center = sound.values[control.id] * control.choices.size
                    assertThat(center - center.toInt()).isWithin(.00001f).of(.5f)
                }
            }
        }
    }

    @Test
    fun everyCurrentControlRemainsFiniteAndNormalizedIncludingEndpointDraws() {
        val defaults = defaultPatch()
        for (step in 0..100) {
            val random = FixedDraw(step / 100f)
            for (channel in defaults.channels) {
                for (setting in channel.settings) {
                    val actual = random.nextSetting(channel.name, setting, channel.settings)
                    val xLimit = if (channel.name == "bas" && setting.hIndex == 0) 1.5f else 1f
                    val yLimit = if (channel.name == "bas" && setting.vIndex == 0) 1.5f else 1f
                    assertThat(actual.x.isFinite() && actual.x in 0f..xLimit).isTrue()
                    assertThat(actual.y.isFinite() && actual.y in 0f..yLimit).isTrue()
                    assertThat(actual.copy(x = setting.x, y = setting.y)).isEqualTo(setting)
                }
            }
        }
    }

    @Test
    fun gainStaysWithinRegularRange() {
        defaultPatch().channels.filter { it.settings.isNotEmpty() }.forEach { channel ->
            val gainPad = channel.settings.first()
            for (step in 0..100) {
                val actual = FixedDraw(step / 100f).nextSetting(channel.name, gainPad, channel.settings)
                assertThat(actual.y in 0.15f..0.75f).isTrue()
            }
        }
    }

    @Test
    fun panIsBoundedAndFavorsCenter() {
        assertThat(FixedDraw(0f).nextPan()).isEqualTo(0.25f)
        assertThat(FixedDraw(0.5f).nextPan()).isEqualTo(0.5f)
        assertThat(FixedDraw(1f).nextPan()).isEqualTo(0.75f)
        val values = (0..1000).map { FixedDraw(it / 1000f).nextPan() }
        assertThat(values.count { it in 0.375f..0.625f }).isGreaterThan(700)
    }

    @Test
    fun bassDrawsReachEveryNoteWithinRegularPadRange() {
        val bass = defaultPatch().channels.first { it.name == "bas" }
        val notes = (0..1000).map { step ->
            val pitch = FixedDraw(step / 1000f).nextSetting(bass.name, bass.settings.first(), bass.settings).x
            val note = BassPitch.index(BassPitch.toPadPosition(pitch))
            assertThat(BassPitch.toPadPosition(pitch) in 0.15f..0.75f).isTrue()
            assertThat(BassPitch.enginePosition(pitch)).isWithin(0.000001f).of(pitch)
            note
        }
        assertThat(notes.toSet()).containsExactlyElementsIn(11..54)
        assertThat(notes.count { it == 12 }).isGreaterThan(notes.count { it == 54 })
    }

    @Test
    fun repeatedDrawsUseDefaultsRatherThanCurrentValuesOrPadOrder() {
        val channel = defaultPatch().channels.first()
        val original = channel.settings.first()
        val random = FixedDraw(0.6f)
        val expected = random.nextSetting(channel.name, original, channel.settings)
        val edited = original.copy(x = 1f, y = 0f, hText = "Renamed", vText = "Renamed")
        val actual = random.nextSetting(channel.name, edited, channel.settings.reversed())
        assertThat(actual.x).isEqualTo(expected.x)
        assertThat(actual.y).isEqualTo(expected.y)
        assertThat(random.nextSetting(channel.name, actual, channel.settings)).isEqualTo(actual)
    }
}
