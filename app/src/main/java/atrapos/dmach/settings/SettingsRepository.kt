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
    val settings: Flow<Settings> = preferences.data.map { data ->
        Settings(
            ignoreAudioFocus = data[BooleanSetting.IGNORE_AUDIO_FOCUS.key] ?: Settings.DEFAULT_IGNORE_AUDIO_FOCUS,
            sequenceEnabled = data[BooleanSetting.SEQUENCE_ENABLED.key] != false,
            soundEnabled = data[BooleanSetting.SOUND_ENABLED.key] != false,
            panEnabled = data[BooleanSetting.PAN_ENABLED.key] == true,
            presetBankFilter = data[PRESET_BANK_FILTER] ?: "User",
            fourNoteSynth = data[BooleanSetting.FOUR_NOTE_SYNTH.key] == true,
            randomizeConfirmed = data[BooleanSetting.RANDOMIZE_CONFIRMED.key] == true
        )
    }

    suspend fun updateSetting(setting: BooleanSetting, enabled: Boolean) {
        preferences.edit { it[setting.key] = enabled }
    }

    suspend fun updatePresetBankFilter(filter: String) {
        require(filter in setOf("Factory", "User", "All", "Retro", "Bass"))
        preferences.edit { prefs ->
            prefs[PRESET_BANK_FILTER] = filter
        }
    }

    companion object {
        private val PRESET_BANK_FILTER = androidx.datastore.preferences.core.stringPreferencesKey("PRESET_BANK_FILTER")
    }
}
