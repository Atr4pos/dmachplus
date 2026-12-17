package atrapos.dmach.patch

import atrapos.dmach.data.InstrumentPreset
import atrapos.dmach.data.defaultPatch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Browser metadata without manufacturing a whole Patch for an instrument sound. */
data class PresetEntry(
    val title: String,
    val bank: String,
    val swing: Int? = null,
    val tempo: Int? = null,
    val steps: Int? = null,
    val lfoCount: Int? = null,
    val reverbPercent: Int? = null,
    val delayPercent: Int? = null,
    val changedParameters: Int? = null,
    val unreadable: Boolean = false,
    val modalPercent: Int? = null,
    val saturationPercent: Int? = null
) {
    companion object {
        private val initialPerformance by lazy { defaultPatch().performance }

        fun fromInstrument(preset: InstrumentPreset): PresetEntry {
            val values = preset.validatedControls
            val initial = if (preset.bank == InstrumentPreset.RETRO) {
                initialPerformance.synth.values
            } else {
                initialPerformance.bass.values
            }
            return PresetEntry(
                title = preset.title,
                bank = preset.bank,
                lfoCount = preset.lfos.size,
                reverbPercent = (preset.plateauSend * 100).roundToInt(),
                delayPercent = (preset.delaySend * 100).roundToInt(),
                modalPercent = (preset.modalSend * 100).roundToInt(),
                saturationPercent = (preset.saturationSend * 100).roundToInt(),
                changedParameters = values.indices.count { abs(values[it] - initial[it]) > .00001f }
            )
        }
    }
}
