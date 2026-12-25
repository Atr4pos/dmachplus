package atrapos.dmach.machine.state

import atrapos.dmach.data.Channel
import atrapos.dmach.data.FocusEffect
import atrapos.dmach.data.Pan
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Position
import atrapos.dmach.data.PresetInfo
import atrapos.dmach.data.PresetKey
import atrapos.dmach.data.Steps
import atrapos.dmach.data.Swing
import atrapos.dmach.data.Tempo
import atrapos.dmach.playback.RenderedWave
import atrapos.dmach.settings.Settings
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentSetOf

data class ArmedStep(
    val channel: Int,
    val step: Int
)

data class ViewState(
    val bypassedEffects: Int = 0,
    val effects: atrapos.dmach.data.Effects = atrapos.dmach.data.Effects(),
    val voiceSends: List<VoiceSends> = List(Patch.CHANNELS) { VoiceSends() },
    val debug: Boolean = false,
    val title: String = "",
    val bank: String = atrapos.dmach.db.PatchBank.USER,
    val isPlaying: Boolean = false,
    val showFocus: Boolean = false,
    val loadFailed: Boolean = false,
    val showConfig: Boolean = false,
    val configId: Int = 0,
    val showExport: Boolean = false,
    val startExport: Boolean = false,
    val exportFailed: Boolean = false,
    val exportRateUnsupported: Boolean = false,
    val exportGeneration: Int = 0,
    val renderedWave: RenderedWave? = null,
    val waveQuality: atrapos.dmach.playback.ExportQuality = atrapos.dmach.playback.ExportQuality.NORMAL,
    val waveRepetitions: Int = 0,
    val waveTails: Boolean = false,
    val settings: Settings = Settings(),
    val settingsReady: Boolean = false,
    val sequenceId: Int = 0,
    // Recall and history restores replace the editor, unlike individual parameter changes.
    val patchGeneration: Int = 0,
    val armedTarget: ArmedStep? = null,
    val clipboardReady: Boolean = false,
    val transportRequested: Boolean = false,
    val sequence: PersistentList<Int> = Patch.EMPTY_SEQUENCE,
    val mutedChannels: PersistentSet<Int> = persistentSetOf(),
    val selectedChannel: Int = 0,
    val selectedSetting: Int = Channel.NONE.selectedSetting,
    val settingsSize: Int = Channel.NONE.settings.size,
    val hText: String = Channel.NONE.setting.hText,
    val vText: String = Channel.NONE.setting.vText,
    val position: Position? = Channel.NONE.setting.position,
    val pan: Pan? = Channel.NONE.pan,
    val voiceSettings: List<List<atrapos.dmach.data.Setting>> = emptyList(),
    val voicePans: List<Pan> = emptyList(),
    val tempo: Tempo = Tempo(120),
    val swing: Swing = Swing(0),
    val steps: Steps = Steps(16),
    val bassGate: Float = .4f,
    val performance: atrapos.dmach.data.Performance = atrapos.dmach.data.Performance(),
    val lfoSource: Long = 0L
) {
    internal fun withPresetInfo(info: PresetInfo, source: Long): ViewState {
        if (source != lfoSource) return this
        if (title == info.title && bank == info.bank && tempo == info.tempo && swing == info.swing) return this
        return copy(title = info.title, bank = info.bank, tempo = info.tempo, swing = info.swing)
    }

    val presetKey = PresetKey(bank, title)
    val keyboardTarget: ArmedStep?
        get() = armedTarget?.takeIf { !transportRequested && it.step < steps.value }
}

data class VoiceSends(
    val reverb: Float = 0f,
    val delay: Float = 0f,
    val saturation: Float = 0f,
    val modal: Float = 0f
) {
    internal operator fun get(effect: FocusEffect): Float = when (effect) {
        FocusEffect.PLATEAU -> reverb
        FocusEffect.DELAY -> delay
        FocusEffect.SAT -> saturation
        FocusEffect.MODAL -> modal
    }
}

internal fun Channel.voiceSends() = VoiceSends(plateauSend, delaySend, saturationSend, modalSend)
