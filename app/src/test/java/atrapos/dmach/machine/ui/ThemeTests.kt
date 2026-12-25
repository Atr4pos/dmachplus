package atrapos.dmach.machine.ui

import android.os.Build
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import atrapos.dmach.settings.BooleanSetting
import atrapos.dmach.settings.SettingsRepository
import atrapos.dmach.settings.ThemeChoice
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.P])
class ThemeTests {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun approvedVariantsUseTheSelectedKeyStyles() {
        val choices = ThemeChoice.entries
        assertThat(choices.map { it.palette(false) }.distinct()).hasSize(9)
        assertThat(choices.map { it.palette(true) }.distinct()).hasSize(11)
        for (choice in choices) {
            val light = choice.palette(true)
            val dark = choice.palette(false)
            assertThat(light.lightMode).isTrue()
            assertThat(dark.lightMode).isFalse()
            assertThat(light.focusColors.background).isEqualTo(light.body)
            for (step in 0..15) {
                assertThat(light.stepFace(step + 16)).isEqualTo(light.stepFace(step))
                assertThat(light.stepFace(step)).isEqualTo(light.pageFace(step / 4))
                assertThat(dark.stepFace(step)).isEqualTo(dark.face)
            }
        }
        for (choice in listOf(ThemeChoice.FLINT, ThemeChoice.ORACLE, ThemeChoice.STARLIGHT)) {
            val palette = choice.palette(true)
            assertThat((0..15).map { palette.stepFace(it) }.distinct()).hasSize(4)
        }
    }

    @Test
    fun storedThemeSurvivesReopeningAndReplacesLegacyFlag(): Unit = runBlocking {
        val file = folder.root.resolve("settings.preferences_pb")
        val legacy = booleanPreferencesKey("HILLTOP")
        val key = stringPreferencesKey("THEME")
        for (pass in 0..1) {
            val job = SupervisorJob()
            try {
                val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) { file }
                val settings = SettingsRepository(store)
                val initial = settings.settings.first()
                assertThat(settings.ignoreAudioFocus.first()).isEqualTo(initial.ignoreAudioFocus)
                assertThat(settings.fourNoteSynth.first()).isEqualTo(initial.fourNoteSynth)
                settings.updateSetting(BooleanSetting.IGNORE_AUDIO_FOCUS, !initial.ignoreAudioFocus)
                settings.updateSetting(BooleanSetting.FOUR_NOTE_SYNTH, !initial.fourNoteSynth)
                assertThat(settings.ignoreAudioFocus.first()).isEqualTo(!initial.ignoreAudioFocus)
                assertThat(settings.fourNoteSynth.first()).isEqualTo(!initial.fourNoteSynth)
                suspend fun current() = settings.settings.first().let { it.theme.palette(it.lightMode) }
                if (pass == 0) {
                    assertThat(initial.lightMode).isFalse()
                    assertThat(current()).isSameInstanceAs(Afterglow)
                    settings.updateSetting(BooleanSetting.LIGHT_MODE, true)
                    assertThat(current()).isSameInstanceAs(ThemeChoice.COPPER_COVE.palette(true))
                    settings.updateSetting(BooleanSetting.LIGHT_MODE, false)
                    assertThat(current()).isSameInstanceAs(Afterglow)
                    assertThat(settings.settings.first().focusFxVisible).isTrue()
                    settings.updateSetting(BooleanSetting.FOCUS_FX_VISIBLE, false)
                    store.edit { it[legacy] = true }
                    assertThat(current()).isSameInstanceAs(Hilltop)
                    settings.updateTheme(ThemeChoice.SHORE)
                    assertThat(store.data.first()[legacy]).isNull()
                    settings.updateSetting(BooleanSetting.LIGHT_MODE, true)
                } else {
                    assertThat(initial.lightMode).isTrue()
                    assertThat(current()).isSameInstanceAs(ThemeChoice.SHORE.palette(true))
                    settings.updateSetting(BooleanSetting.LIGHT_MODE, false)
                    assertThat(current()).isSameInstanceAs(Shore)
                    assertThat(settings.settings.first().focusFxVisible).isFalse()
                    settings.updateSetting(BooleanSetting.FOCUS_FX_VISIBLE, true)
                    assertThat(settings.settings.first().focusFxVisible).isTrue()
                    assertThat(current()).isSameInstanceAs(Shore)
                    for (choice in ThemeChoice.entries) {
                        settings.updateTheme(choice)
                        val palette = current()
                        assertThat(palette).isSameInstanceAs(choice.palette(false))
                        assertThat(palette.focusColors).isSameInstanceAs(choice.palette(false).focusColors)
                        assertThat(palette.focusColors.secondary).isEqualTo(palette.selection)
                    }
                    for (choice in listOf(ThemeChoice.CALDERA, ThemeChoice.REGATTA)) {
                        settings.updateSetting(BooleanSetting.LIGHT_MODE, true)
                        settings.updateTheme(choice)
                        val original = current()
                        settings.updateSetting(BooleanSetting.LIGHT_MODE, false)
                        val dark = if (choice == ThemeChoice.CALDERA) ThemeChoice.HIGH_NOON else ThemeChoice.COPPER_COVE
                        assertThat(current()).isSameInstanceAs(dark.palette(false))
                        settings.updateSetting(BooleanSetting.LIGHT_MODE, true)
                        assertThat(current()).isSameInstanceAs(original)
                    }
                    settings.updateSetting(BooleanSetting.LIGHT_MODE, false)
                    store.edit { it[key] = "unknown" }
                    assertThat(current()).isSameInstanceAs(Afterglow)
                    settings.updateSetting(BooleanSetting.LIGHT_MODE, true)
                    assertThat(current()).isSameInstanceAs(ThemeChoice.COPPER_COVE.palette(true))
                }
            } finally {
                job.cancelAndJoin()
            }
        }
    }
}
