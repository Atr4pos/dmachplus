package atrapos.dmach.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class BooleanSetting(
    storageName: String
) {
    LIGHT_MODE("LIGHT_MODE"),
    FOLLOW("FOLLOW"),
    FOCUS_FX_VISIBLE("FOCUS_FX_VISIBLE"),
    FOUR_NOTE_SYNTH("FOUR_NOTE_SYNTH"),
    IGNORE_AUDIO_FOCUS("IGNORE_AUDIO_FOCUS"),
    SEQUENCE_ENABLED("SEQUENCE_ENABLED"),
    SOUND_ENABLED("SOUND_ENABLED"),
    PAN_ENABLED("PAN_ENABLED"),
    RANDOMIZE_CONFIRMED("RANDOMIZE_CONFIRMED");

    internal val key = booleanPreferencesKey(storageName)
}

class SettingsRepository(
    private val preferences: DataStore<Preferences>
) {
    private fun Preferences.ignoresFocus() =
        this[BooleanSetting.IGNORE_AUDIO_FOCUS.key] ?: Settings.DEFAULT_IGNORE_AUDIO_FOCUS

    private fun Preferences.usesFourNotes() = this[BooleanSetting.FOUR_NOTE_SYNTH.key] == true

    val ignoreAudioFocus = preferences.data.map { it.ignoresFocus() }
    val fourNoteSynth = preferences.data.map { it.usesFourNotes() }

    val settings: Flow<Settings> = preferences.data.map { data ->
        val lightMode = data[BooleanSetting.LIGHT_MODE.key] == true
        Settings(
            lightMode = lightMode,
            follow = data[BooleanSetting.FOLLOW.key] != false,
            focusFxVisible = data[BooleanSetting.FOCUS_FX_VISIBLE.key] != false,
            theme = data[THEME]?.let { ThemeChoice.fromName(it, lightMode) }
                ?: if (data[LEGACY_HILLTOP] == true) ThemeChoice.HILLTOP else ThemeChoice.defaultFor(lightMode),
            ignoreAudioFocus = data.ignoresFocus(),
            sequenceEnabled = data[BooleanSetting.SEQUENCE_ENABLED.key] != false,
            soundEnabled = data[BooleanSetting.SOUND_ENABLED.key] != false,
            panEnabled = data[BooleanSetting.PAN_ENABLED.key] == true,
            presetBankFilter = data[PRESET_BANK_FILTER] ?: "User",
            fourNoteSynth = data.usesFourNotes(),
            randomizeConfirmed = data[BooleanSetting.RANDOMIZE_CONFIRMED.key] == true
        )
    }

    suspend fun updateSetting(setting: BooleanSetting, enabled: Boolean) {
        preferences.edit { it[setting.key] = enabled }
    }

    suspend fun updateTheme(theme: ThemeChoice) {
        preferences.edit {
            it[THEME] = theme.name
            it.remove(LEGACY_HILLTOP)
        }
    }

    suspend fun updatePresetBankFilter(filter: String) {
        require(filter in setOf("Factory", "User", "All", "Retro", "Bass"))
        preferences.edit { prefs ->
            prefs[PRESET_BANK_FILTER] = filter
        }
    }

    companion object {
        private val THEME = androidx.datastore.preferences.core.stringPreferencesKey("THEME")
        private val LEGACY_HILLTOP = booleanPreferencesKey("HILLTOP")
        private val PRESET_BANK_FILTER = androidx.datastore.preferences.core.stringPreferencesKey("PRESET_BANK_FILTER")
    }
}
