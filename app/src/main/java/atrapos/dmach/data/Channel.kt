package atrapos.dmach.data

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
data class Channel(
    val name: String,
    val settings: List<Setting>,
    val selectedSetting: Int,
    val pan: Pan,
    // Keep the historical send fields for preset compatibility.
    val reverbSend: Float = 0f,
    val delaySend: Float = 0f,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val secondaryReverbSend: Float = 0f,
    val saturationSend: Float = 0f,
    val modalSend: Float = 0f
) {
    val plateauSend: Float get() = maxOf(reverbSend, secondaryReverbSend)

    fun withPlateauSend(value: Float): Channel =
        copy(reverbSend = value, secondaryReverbSend = 0f)

    @Transient
    val setting: Setting = settings.getOrElse(selectedSetting) { Setting.EMPTY }

    companion object {
        const val NONE_ID = -1

        val NONE: Channel = Channel("none", emptyList(), 0, Pan(0.5f))
    }
}
