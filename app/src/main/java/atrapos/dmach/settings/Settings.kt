package atrapos.dmach.settings

enum class ThemeChoice {
    FLINT,
    HIGH_NOON,
    ORACLE,
    HILLTOP,
    SHORE,
    AFTERGLOW,
    METEOR,
    STARLIGHT,
    COPPER_COVE,
    CALDERA,
    REGATTA;

    companion object {
        fun defaultFor(lightMode: Boolean): ThemeChoice = if (lightMode) COPPER_COVE else AFTERGLOW

        fun fromName(name: String, lightMode: Boolean): ThemeChoice =
            entries.firstOrNull { it.name == name } ?: defaultFor(lightMode)
    }
}

data class Settings(
    val ignoreAudioFocus: Boolean = DEFAULT_IGNORE_AUDIO_FOCUS,
    val sequenceEnabled: Boolean = false,
    val soundEnabled: Boolean = false,
    val panEnabled: Boolean = false,
    val presetBankFilter: String = "User",
    val fourNoteSynth: Boolean = false,
    val randomizeConfirmed: Boolean = false,
    val follow: Boolean = true,
    val focusFxVisible: Boolean = true,
    val lightMode: Boolean = false,
    val theme: ThemeChoice = ThemeChoice.defaultFor(lightMode)
) {
    val isAnyEnabled: Boolean = sequenceEnabled || soundEnabled || panEnabled

    companion object {
        internal const val DEFAULT_IGNORE_AUDIO_FOCUS = true
    }
}
