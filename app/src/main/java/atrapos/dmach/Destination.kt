package atrapos.dmach

import atrapos.dmach.settings.ThemeChoice
import kotlinx.serialization.Serializable

@Serializable
sealed class Destination {
    @Serializable
    data object Machine : Destination()

    @Serializable
    data class Patch(
        val initialBank: String? = null,
        val theme: String = ThemeChoice.STARLIGHT.name,
        val lightMode: Boolean = false
    ) : Destination()
}
