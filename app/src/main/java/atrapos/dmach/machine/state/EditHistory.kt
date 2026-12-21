package atrapos.dmach.machine.state

import atrapos.dmach.data.Patch
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class EditKind { CONTROL, STEP, NOTE, RECORDING, RESET, RANDOMIZE }

data class EditAvailability(
    val source: Long,
    val kind: EditKind,
    val redo: Boolean
)

// Accessed under MachineProcessor's draft mutex. Only the menu state leaves the processor.
internal class EditHistory {
    private val availability = MutableStateFlow<EditAvailability?>(null)
    val status = availability.asStateFlow()
    private var before: Patch? = null
    private var after: Patch? = null
    private var gesture: Long? = null
    private var lastCell = -1
    var singleCell = -1
        private set
    private var painting = false
    private var auditioned = false

    fun audition() {
        auditioned = true
    }

    private fun Action.stepCell(): Int = when (this) {
        is ChangeSequenceAction.Paint -> channel * Patch.STEPS + step
        is PasteStepAction -> channel * Patch.STEPS + step
        is StepGainDragAction -> channel * Patch.STEPS + step
        is StepVelocityAction -> channel * Patch.STEPS + step
        is StepNoteAction -> channel * Patch.STEPS + step
        else -> -1
    }

    fun select(source: Long) {
        if (availability.value?.source == source) return
        before = null
        after = null
        gesture = null
        availability.value = null
    }

    fun record(source: Long, touch: Long?, action: Action, old: Patch, new: Patch) {
        if (old === new || old == new) return
        val kind = when (action) {
            is LiveNotesAction, is DrumHitAction -> EditKind.RECORDING
            is KeyboardStepAction, is StepNoteAction -> EditKind.NOTE
            is BassTouchesAction, is SynthNotesAction -> {
                if (old.performance.expression == new.performance.expression && old.sequence == new.sequence) return
                EditKind.NOTE
            }
            is ChangeSequenceAction, is StepVelocityAction, is StepGainDragAction,
            is ToggleLiveStepAction, is PasteStepAction, is DeletePageAction -> EditKind.STEP
            is ChangePatchAction.Reset -> EditKind.RESET
            is ChangePatchAction.Randomize -> EditKind.RANDOMIZE
            is ChannelTapAction -> return
            is DraftAction -> EditKind.CONTROL
            else -> return
        }
        val current = availability.value
        val active = current?.source == source && !current.redo
        val sameEdit = active && current?.kind == kind
        val cell = action.stepCell()
        val paint = action is ChangeSequenceAction.Paint
        // A hold can create, paste and change axes on one cell. Painting can cross cells.
        val sameTarget = when {
            paint && painting -> true
            cell >= 0 -> cell == lastCell
            else -> lastCell < 0 && sameEdit
        }
        val continuing = active && touch != null && touch == gesture && sameTarget
        if (!continuing) {
            before = old
            auditioned = false
        }
        // Painting can affect several cells. Keep the full diff for uncertain gestures.
        singleCell = when {
            paint || cell < 0 -> -1
            !continuing || singleCell == cell -> cell
            else -> -1
        }
        gesture = touch
        lastCell = cell
        painting = paint
        after = new
        if (continuing && before == new) {
            availability.value = null
        } else if (!sameEdit) {
            availability.value = EditAvailability(source, kind, redo = false)
        }
    }

    fun restore(source: Long, redo: Boolean, current: Patch): Patch? {
        val edit = availability.value ?: return null
        if (edit.source != source || edit.redo != redo) return null
        val target = checkNotNull(if (redo) after else before)
        val other = checkNotNull(if (redo) before else after)
        // Navigation, mute, keyboard audition and save-as metadata are not musical edits.
        val performance = target.performance
        val synth = current.performance.synth
        val fallback = if (edit.kind == EditKind.RESET && !auditioned) performance.synth.lastNote else synth.lastNote
        return current.copy(
            sequence = target.sequence,
            steps = target.steps,
            tempo = target.tempo,
            swing = target.swing,
            effects = target.effects,
            performance = performance.copy(
                synth = synth.copy(values = performance.synth.values, lastNote = fallback)
            ),
            channels = target.channels.mapIndexed { index, channel ->
                val live = current.channels[index]
                val settings = if (channel.settings == other.channels[index].settings) {
                    live.settings
                } else {
                    channel.settings
                }
                channel.copy(selectedSetting = live.selectedSetting, settings = settings)
            }.toPersistentList()
        )
    }

    fun applied() {
        gesture = null
        val edit = checkNotNull(availability.value)
        availability.value = edit.copy(redo = !edit.redo)
    }
}
