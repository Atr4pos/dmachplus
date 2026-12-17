package atrapos.dmach.settings

data class Settings(
    val ignoreAudioFocus: Boolean = DEFAULT_IGNORE_AUDIO_FOCUS,
    val sequenceEnabled: Boolean = false,
    val soundEnabled: Boolean = false,
    val panEnabled: Boolean = false,
    val presetBankFilter: String = "User",
    val fourNoteSynth: Boolean = false,
    val randomizeConfirmed: Boolean = false
) {
    val isAnyEnabled: Boolean = sequenceEnabled || soundEnabled || panEnabled

    companion object {
        internal const val DEFAULT_IGNORE_AUDIO_FOCUS = true
    }
}
