package atrapos.dmach.machine.state

import atrapos.dmach.data.Channel
import atrapos.dmach.data.Pan
import atrapos.dmach.data.Position
import atrapos.dmach.data.Setting
import atrapos.dmach.data.Steps
import atrapos.dmach.data.Swing
import atrapos.dmach.data.Tempo
import atrapos.dmach.playback.RenderedWave
import atrapos.dmach.settings.Settings
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet

sealed class Result

data class EffectBypassResult(
    val mask: Int
) : Result()

data class LoadFailedResult(
    val error: Throwable
) : Result()

data class ErrorResult(
    val error: Throwable
) : Result()

data class DebugResult(
    val debug: Boolean
) : Result()

data class LoadResult(
    val voiceSettings: List<List<atrapos.dmach.data.Setting>> = emptyList(),
    val voicePans: List<Pan> = emptyList(),
    val bypassedEffects: Int = 0,
    val effects: atrapos.dmach.data.Effects = atrapos.dmach.data.Effects(),
    val voiceSends: List<VoiceSends> = List(atrapos.dmach.data.Patch.CHANNELS) { VoiceSends() },
    val title: String,
    val bank: String = atrapos.dmach.db.PatchBank.USER,
    val sequenceId: Int,
    val sequence: PersistentList<Int>,
    val mutedChannels: PersistentSet<Int>,
    val selectedChannel: Int,
    val selectedSetting: Int,
    val settingsSize: Int,
    val hText: String,
    val vText: String,
    val position: Position,
    val pan: Pan,
    val tempo: Tempo,
    val swing: Swing,
    val steps: Steps,
    val bassGate: Float = .4f,
    val performance: atrapos.dmach.data.Performance = atrapos.dmach.data.Performance(),
    val lfoSource: Long = 0L
) : Result()

data class ResumeResult(
    val position: Position,
    val pan: Pan,
    val bassGate: Float = .4f
) : Result()

data class PlaybackResult(
    val isPlaying: Boolean,
    val transportRequested: Boolean = isPlaying
) : Result()

data class SettingsResult(
    val settings: Settings
) : Result()

data object ChangeSettingsResult : Result()

data class FocusResult(
    val show: Boolean,
    val selection: SelectChannelResult
) : Result()

data class ConfigResult(
    val configId: Int
) : Result()

data object ExportResult : Result()

data object ExportStartedResult : Result()

data class ExportFileResult(
    val renderedWave: RenderedWave?,
    val quality: atrapos.dmach.playback.ExportQuality = atrapos.dmach.playback.ExportQuality.NORMAL,
    val repetitions: Int = 0,
    val tails: Boolean = false,
    val cancelled: Boolean = false,
    val unsupportedRate: Boolean = false
) : Result()

data object DismissResult : Result()

data class ChangeSequenceResult(
    // Page pastes have no local grid snapshot. Allocate their generation in reducer order.
    val sequenceId: Int?,
    val sequence: PersistentList<Int>
) : Result()

data class ChannelTapResult(
    val selection: SelectChannelResult,
    val mutedChannels: PersistentSet<Int>
) : Result()

data class SelectChannelResult(
    val selectedChannel: Int,
    val selectedSetting: Int,
    val settingsSize: Int,
    val hText: String,
    val vText: String,
    val position: Position,
    val pan: Pan,
    val bassGate: Float = .4f
) : Result()

data class SelectSettingResult(
    val selectedSetting: Int,
    val hText: String,
    val vText: String,
    val position: Position,
    val bassGate: Float = .4f
) : Result()

data class VoiceSettingsResult(
    val channels: PersistentList<Channel>
) : Result() {
    val settings: List<List<Setting>> = object : AbstractList<List<Setting>>() {
        override val size: Int get() = channels.size
        override fun get(index: Int): List<Setting> = channels[index].settings
    }
}

data object ChangePositionResult : Result()

data class RandomizePanResult(
    val pans: List<Pan>
) : Result()

data class ChangePanResult(
    val channel: Int,
    val pan: Pan
) : Result()

data class ChangeTempoResult(
    val tempo: Tempo
) : Result()

data class ChangeSwingResult(
    val swing: Swing
) : Result()

data class DeletePageResult(
    val sequenceId: Int,
    val sequence: PersistentList<Int>,
    val steps: Steps,
    val performance: atrapos.dmach.data.Performance
) : Result()

data class ChangeStepsResult(
    val steps: Steps,
    val sequenceId: Int,
    val performance: atrapos.dmach.data.Performance? = null
) : Result()

data class ChangePatchResult(
    val voiceSettings: List<List<atrapos.dmach.data.Setting>> = emptyList(),
    val voicePans: List<Pan> = emptyList(),
    val effects: atrapos.dmach.data.Effects = atrapos.dmach.data.Effects(),
    val voiceSends: List<VoiceSends> = List(atrapos.dmach.data.Patch.CHANNELS) { VoiceSends() },
    val sequenceId: Int,
    val sequence: PersistentList<Int>,
    val pan: Pan,
    val position: Position,
    val bassGate: Float = .4f,
    val performance: atrapos.dmach.data.Performance = atrapos.dmach.data.Performance(),
    val lfoSource: Long? = null,
    val steps: Steps? = null,
    val tempo: Tempo? = null,
    val swing: Swing? = null
) : Result()

data class EffectsResult(
    val effects: atrapos.dmach.data.Effects,
    val channel: Int,
    val send: VoiceSends?
) : Result()

data class LfoResult(
    val source: Long,
    val lfos: List<atrapos.dmach.data.SharedLfo>
) : Result()

data class PerformanceResult(
    val performance: atrapos.dmach.data.Performance
) : Result()

data object DisarmStepResult : Result()

data class ArmStepResult(
    val armedTarget: ArmedStep?,
    val clipboardReady: Boolean
) : Result()
