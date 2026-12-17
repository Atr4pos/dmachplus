package atrapos.dmach.data

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.toPersistentList

data class PresetKey(
    val bank: String,
    val title: String
)

data class Patch(
    val title: String,
    val sequence: PersistentList<Int>,
    val mutedChannels: PersistentSet<Int>,
    val channels: PersistentList<Channel>,
    val selectedChannel: Int,
    val tempo: Tempo,
    val swing: Swing,
    val steps: Steps,
    val bank: String = "User",
    val effects: Effects = Effects(),
    val performance: Performance = Performance()
) {
    val presetKey: PresetKey get() = PresetKey(bank, title)
    val channel: Channel = channels.getOrElse(selectedChannel) { Channel.NONE }

    companion object {
        const val STEPS = 64
        const val PAGE_STEPS = 16
        const val CHANNELS = 8
        val MASKS = intArrayOf(1, 2, 4)
        val MUTED_MASKS = MASKS.map { 7 - it }.toIntArray()
        val GROUPS = (CHANNELS + MASKS.size - 1) / MASKS.size
        val EMPTY_SEQUENCE = List(GROUPS * STEPS) { 0 }.toPersistentList()

        fun sequenceIndex(channel: Int, step: Int): Int {
            // Absolute step addresses stay independent of the editing page. Masks hold
            // triggers only; future per-voice step values must use separate storage.
            require(channel in 0 until CHANNELS && step in 0 until STEPS)
            return (channel / MASKS.size) * STEPS + step
        }

        fun sequenceMask(channel: Int): Int {
            require(channel in 0 until CHANNELS)
            return MASKS[channel % MASKS.size]
        }
    }
}

fun Patch.mutedSequence(): List<Int> {
    if (mutedChannels.isEmpty()) return sequence
    return sequence.mapIndexed { index, step ->
        val offset = (index / Patch.STEPS) * Patch.MUTED_MASKS.size
        Patch.MUTED_MASKS.foldIndexed(step) { maskIndex, maskedStep, mask ->
            if (maskIndex + offset in mutedChannels) maskedStep and mask else maskedStep
        }
    }
}

fun Patch.withPan(pan: Pan, channelIndex: Int = selectedChannel): Patch {
    val target = channels.getOrNull(channelIndex) ?: return this
    return copy(channels = channels.set(channelIndex, target.copy(pan = pan)))
}

fun Patch.withSelectedSetting(selectedSetting: Int): Patch = copy(
    channels = channels.map { ch ->
        if (ch == channel) ch.copy(selectedSetting = selectedSetting) else ch
    }.toPersistentList()
)

fun Patch.withPosition(position: Position): Patch {
    val target = channels.getOrNull(selectedChannel) ?: return this
    val index = target.selectedSetting
    val original = target.settings.getOrNull(index) ?: return this
    if (original.x == position.x && original.y == position.y) return this
    val settings = target.settings.toPersistentList().set(index, original.copy(x = position.x, y = position.y))
    return copy(channels = channels.set(selectedChannel, target.copy(settings = settings)))
}
