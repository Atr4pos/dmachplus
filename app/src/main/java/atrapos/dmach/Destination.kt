package atrapos.dmach

import kotlinx.serialization.Serializable

@Serializable
sealed class Destination {
    @Serializable
    data object Machine : Destination()

    @Serializable
    data class Patch(
        val initialBank: String? = null
    ) : Destination()
}
