package atrapos.dmach.machine.state

import atrapos.dmach.data.DrumAxes
import atrapos.dmach.data.FocusEffect
import atrapos.dmach.data.LivePadAssignment
import atrapos.dmach.data.Pan
import atrapos.dmach.data.Position
import atrapos.dmach.data.PresetKey
import atrapos.dmach.data.SharedLfo
import atrapos.dmach.data.Steps
import atrapos.dmach.data.Swing
import atrapos.dmach.data.Tempo
import atrapos.dmach.playback.PlayTarget
import atrapos.dmach.settings.BooleanSetting
import atrapos.dmach.settings.Settings
import atrapos.dmach.settings.ThemeChoice
import atrapos.dmach.util.StartupDiagnostics
import kotlinx.collections.immutable.PersistentList

sealed class Action

// MachineScreen pairs each gesture with the revision that supplied the displayed controls.
sealed class DraftAction : Action()
data class DraftEdit(
    val source: Long,
    val action: DraftAction,
    val gesture: Long? = null
) : Action()

data class RestoreEditAction(
    val redo: Boolean
) : DraftAction()

data class DebugAction(
    val debug: Boolean
) : Action()

data object LoadAction : Action()

data object RetryLoadAction : Action()

data object RetryAudioAction : Action()

internal data object RetryNotificationAction : Action()

data object RetryFocusAction : Action()

internal class FailedPlaybackAction(
    val request: Any
) : Action()

data object ResumeAction : Action()

data object PlaybackAction : Action()

internal class TransportAction(
    val target: PlayTarget?,
    override val attempt: StartupDiagnostics.PlayAttempt?
) : Action(),
    StartupDiagnostics.Traced

internal class PlaybackStartedAction(
    val target: PlayTarget
) : Action()

data object SettingsAction : Action()

sealed class SettingsEdit : Action()

data class ChangeThemeAction(
    val theme: ThemeChoice
) : SettingsEdit()

data class ChangeSettingsAction(
    val setting: BooleanSetting,
    val enabled: Boolean
) : SettingsEdit()

data object ConfigAction : Action()

data class FocusAction(
    val show: Boolean,
    val channel: Int? = null
) : Action()

data object ExportAction : Action()

data class ExportFileAction(
    val title: String,
    val tempo: Tempo,
    val steps: Steps,
    val quality: atrapos.dmach.playback.ExportQuality = atrapos.dmach.playback.ExportQuality.NORMAL,
    val repetitions: Int = 0,
    val tails: Boolean = false,
    val expected: atrapos.dmach.playback.RenderSnapshot? = null
) : Action()

data object DismissAction : Action()

sealed class ChangeSequenceAction(
    val sequence: PersistentList<Int>
) : DraftAction() {
    init {
        require(sequence.size == atrapos.dmach.data.Patch.GROUPS * atrapos.dmach.data.Patch.STEPS)
    }

    class Paint(
        val sequenceId: Int,
        sequence: PersistentList<Int>,
        val cell: Pair<Int, Int>
    ) : ChangeSequenceAction(sequence) {
        init {
            require(cell.first in sequence.indices && cell.second in atrapos.dmach.data.Patch.MASKS)
            require(sequence[cell.first] in 0..7)
            require(channel < atrapos.dmach.data.Patch.CHANNELS)
        }

        val channel: Int
            get() = cell.first / atrapos.dmach.data.Patch.STEPS * atrapos.dmach.data.Patch.MASKS.size +
                cell.second.countTrailingZeroBits()

        val step: Int get() = cell.first % atrapos.dmach.data.Patch.STEPS
    }

    class Paste(
        sequence: PersistentList<Int>,
        val expression: atrapos.dmach.data.StepExpression,
        val sourcePage: Int,
        val destinationPage: Int
    ) : ChangeSequenceAction(sequence) {
        init {
            require(sequence.all { it in 0..7 })
            require(sourcePage in 0..3 && destinationPage in 0..3)
        }
    }
}

data class ToggleLiveStepAction(
    val presetKey: PresetKey,
    val channel: Int,
    val step: Int
) : DraftAction() {
    init {
        require(channel in 0 until atrapos.dmach.data.Patch.CHANNELS)
        require(step in 0 until atrapos.dmach.data.Patch.STEPS)
    }
}

data class ArmStepAction(
    val channel: Int,
    val step: Int,
    val copyStep: Boolean = false
) : DraftAction()

data object DisarmStepAction : DraftAction()

// Empty notes erase. In chord mode the notes are newly pressed keys only.
data class KeyboardStepAction(
    val target: ArmedStep,
    val notes: List<Int>,
    val chord: Boolean = false
) : DraftAction()

// Null releases the live BASS gate without changing the saved controls.
data object ReleaseBassPadAction : Action()

data class BassParameterAction(
    val parameter: Int,
    val value: Float
) : DraftAction()

// Up to four stable finger slots. A null entry releases only that finger.
data class BassTouchesAction(
    val positions: List<Position?>
) : DraftAction()

data class VoiceSoundAction(
    val channel: Int,
    val randomize: Boolean
) : DraftAction()

data class AssignDrumPadAction(
    val channel: Int,
    val axes: DrumAxes?
) : DraftAction()

data class MoveDrumPadAction(
    val channel: Int,
    val axes: DrumAxes,
    val position: Position
) : DraftAction()

data class DrumParameterAction(
    val channel: Int,
    val parameter: Int,
    val value: Float
) : DraftAction()

data class BassGainAction(
    val value: Float
) : DraftAction()

data class CopyStepAction(
    val channel: Int,
    val step: Int
) : DraftAction()

data class PasteStepAction(
    val channel: Int,
    val step: Int
) : DraftAction()

data class StepGainDragAction(
    val channel: Int,
    val step: Int,
    val delta: Float,
    val first: Boolean
) : DraftAction()

data class StepVelocityAction(
    val channel: Int,
    val step: Int,
    val velocity: Int,
    val livePreset: PresetKey? = null
) : DraftAction()

data class StepNoteAction(
    val channel: Int,
    val step: Int,
    val delta: Int
) : DraftAction()

data class SelectChannelAction(
    val channel: Int,
    val onlyIfUnselected: Boolean = false
) : Action()

data class ChannelTapAction(
    val channel: Int,
    val tappedAtMs: Long
) : DraftAction()

data class SelectSettingAction(
    val setting: Int
) : Action()

data class ChangePanAction(
    val pan: Pan,
    val channel: Int? = null
) : DraftAction()

data class ChangeTempoAction(
    val tempo: Tempo
) : DraftAction()

internal data object FinishTempoAction : DraftAction()

data class ChangeSwingAction(
    val swing: Swing
) : DraftAction()

enum class DrumHitGesture(
    val command: Int
) {
    TAP(0),
    PRESS(0),
    HOLD(1),
    COLLECT(2),
    PAUSE_FILL(3),
    RELEASE(3)
}

data class LiveNotesAction(
    val channel: Int,
    val notes: List<Int>,
    val recording: Boolean = false,
    val overdub: Boolean = false,
    val attack: Boolean = false,
    // Recording uses this control's notes. Audition includes the other held control.
    val soundingNotes: List<Int> = notes
) : DraftAction()

data class LiveDrumAction(
    val channel: Int,
    val semitone: Int
) : Action()

data class DrumHitAction(
    val channel: Int,
    val presetKey: PresetKey,
    val gesture: DrumHitGesture,
    val semitone: Int = 0
) : DraftAction()

data class TrackVolumeAction(
    val channel: Int,
    val volume: Float
) : DraftAction()

data class RatchetRateAction(
    val presetKey: PresetKey,
    val channel: Int,
    val rate: Int
) : DraftAction()

enum class LiveArm { RATCHET, RANDOM }

data class LiveArmAction(
    val presetKey: PresetKey,
    val channel: Int,
    val control: LiveArm,
    val armed: Boolean
) : DraftAction()

data class TrackLengthAction(
    val channel: Int,
    val length: Int?
) : DraftAction()

data class AssignLivePadAction(
    val presetKey: PresetKey,
    val channel: Int,
    val pad: Int,
    val horizontal: Boolean,
    val destination: Int,
    val displayed: LivePadAssignment,
    val stored: LivePadAssignment?
) : DraftAction()

data class DeletePageAction(
    val page: Int,
    val expectedSteps: Steps
) : DraftAction()

data class ChangeStepsAction(
    val steps: Steps
) : DraftAction()

sealed class ChangePatchAction(
    open val settings: Settings
) : DraftAction() {
    val randomizesOnlySequence: Boolean
        get() = this is Randomize && !settings.panEnabled && !settings.soundEnabled

    val randomizesOnlyPan: Boolean
        get() = this is Randomize && settings.panEnabled && !settings.sequenceEnabled && !settings.soundEnabled

    data class Reset(
        override val settings: Settings
    ) : ChangePatchAction(settings)

    data class Randomize(
        override val settings: Settings
    ) : ChangePatchAction(settings)
}

data class ChangeEffectsAction(
    val effect: FocusEffect,
    val parameter: Int,
    val value: Float,
    val channel: Int
) : DraftAction()

data object PanicAction : Action()

data object CutEffectsAction : Action()

data class SetEffectBypassAction(
    val effect: FocusEffect,
    val bypass: Boolean
) : Action()

data class SynthParameterAction(
    val parameter: Int,
    val value: Float
) : DraftAction()
data class SynthNotesAction(
    val notes: List<Int>,
    val held: Boolean
) : DraftAction()
data class SynthKeyboardAction(
    val hold: Boolean,
    val octave: Int
) : Action()
data class ChangeLfoAction(
    val index: Int,
    val edit: (SharedLfo) -> SharedLfo,
    val source: Long
) : DraftAction()

data class BassPerformanceAction(
    val hold: Boolean,
    val sustain: Boolean
) : Action()
