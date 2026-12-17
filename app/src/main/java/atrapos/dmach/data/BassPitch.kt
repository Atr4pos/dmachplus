package atrapos.dmach.data

import kotlin.math.roundToInt

object BassPitch {
    const val LOWEST_MIDI_NOTE = 24 // C1
    const val SEMITONES = 72
    const val D4_INDEX = 72
    const val NOTE_COUNT = SEMITONES + 1 // Six octaves: C1 through C7.
    private const val STORED_SEMITONES = 48f // Existing preset/engine pitch encoding.
    const val MAX_STORED_POSITION = SEMITONES / STORED_SEMITONES

    fun index(position: Float): Int =
        playableIndex((position.coerceIn(0f, 1f) * D4_INDEX).roundToInt())

    fun position(position: Float): Float = index(position).toFloat() / D4_INDEX

    fun toPadPosition(storedPosition: Float): Float =
        playableIndex(
            (storedPosition.coerceIn(0f, MAX_STORED_POSITION) * STORED_SEMITONES).roundToInt()
        ).toFloat() / D4_INDEX

    fun toStoredPosition(padPosition: Float): Float = index(padPosition) / STORED_SEMITONES

    fun enginePosition(storedPosition: Float): Float = toStoredPosition(toPadPosition(storedPosition))

    private fun playableIndex(note: Int): Int = note.coerceIn(0, SEMITONES)

    class PadGeometry(
        width: Float,
        private val firstNote: Int = 0
    ) {
        val semitoneWidth = width.coerceAtLeast(0f) / 38

        fun noteAt(x: Float): Int = if (semitoneWidth <= 0) {
            firstNote
        } else {
            (firstNote + (x.coerceAtLeast(0f) / semitoneWidth).toInt()).coerceIn(firstNote, firstNote + 37)
        }

        fun xFor(note: Int): Float = (note - firstNote + .5f) * semitoneWidth

        fun boundaryX(lowerNote: Int): Float = (lowerNote - firstNote + 1) * semitoneWidth
    }

    fun noteName(index: Int): String {
        val midi = LOWEST_MIDI_NOTE + index.coerceIn(0, D4_INDEX)
        val names = listOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
        return names[midi % 12] + (midi / 12 - 1)
    }
}
