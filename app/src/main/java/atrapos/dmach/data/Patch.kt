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

    internal fun deletePage(page: Int): Patch {
        require(steps.canDeletePage(page))
        val last = (steps.value - 1) / PAGE_STEPS
        val hits = sequence.builder()
        var expression = performance.expression
        // Move whole pages, including expression on silent steps. Leave later hidden pages intact.
        for (destination in page..last) {
            val clear = destination == last
            repeat(GROUPS) { group ->
                val start = group * STEPS + destination * PAGE_STEPS
                repeat(PAGE_STEPS) { offset ->
                    val index = start + offset
                    hits[index] = if (clear) 0 else sequence[index + PAGE_STEPS]
                }
            }
            expression = if (clear) {
                expression.pastePage(StepExpression.initial(), 0, destination)
            } else {
                expression.pastePage(performance.expression, destination + 1, destination)
            }
        }
        val length = when {
            last == 0 -> steps
            page == last -> Steps(last * PAGE_STEPS)
            else -> Steps(steps.value - PAGE_STEPS)
        }
        return copy(sequence = hits.build(), steps = length, performance = performance.copy(expression = expression))
    }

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
