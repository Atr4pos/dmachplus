package atrapos.dmach.playback

import java.io.File
import java.io.RandomAccessFile

internal interface LiveTakeStatus {
    /** Positive results are the new stream rate in Hz. Other negative values indicate writer failure. */
    fun liveTakeResult(path: String): Int

    companion object {
        const val COMPLETE = 0
        const val BUFFER_FULL = -2
    }
}

internal data class PcmLayout(
    val rate: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val blockAlign: Int,
    val dataOffset: Long,
    val dataBytes: Long
) {
    fun requireStereo24() {
        require(channels == 2 && bitsPerSample == 24 && blockAlign == 6)
        require(rate in 8000..384000)
    }
}

internal fun RandomAccessFile.readPcmLayout(streamingSizes: Boolean = false, liveTake: Boolean = false): PcmLayout {
    fun uint32(): Long = Integer.reverseBytes(readInt()).toLong() and 0xffffffffL
    fun uint16(): Int = java.lang.Short.reverseBytes(readShort()).toInt() and 0xffff
    fun tag(): String = ByteArray(4).also { readFully(it) }.toString(Charsets.US_ASCII)

    val length = length()
    require(length >= 44 && length - 8 <= 0xffffffffL) { "Invalid rendered WAV size" }
    seek(0)
    require(tag() == "RIFF") { "Expected RIFF" }
    val riffEnd = uint32() + 8
    require(tag() == "WAVE") { "Expected WAVE" }
    var rate = 0
    var channels = 0
    var bits = 0
    var align = 0
    while (filePointer + 8 <= length) {
        val chunk = tag()
        val size = uint32()
        val start = filePointer
        if (chunk == "data") {
            // Kortholt writes data last and leaves streaming length sentinels.
            val bytes = if (streamingSizes) length - start else size
            require(bytes <= length - start && align > 0 && bytes > 0 && bytes % align == 0L) {
                "Incomplete PCM data"
            }
            if (liveTake) require(start + bytes == riffEnd)
            return PcmLayout(rate, channels, bits, align, start, bytes)
        }
        require(size <= length - start) { "Truncated WAV chunk" }
        if (chunk == "fmt ") {
            require(size >= 16 && uint16() == 1) { "Expected PCM WAV" }
            channels = uint16()
            rate = uint32().toInt()
            require(rate > 0) { "Invalid PCM sample rate" }
            val byteRate = uint32()
            align = uint16()
            bits = uint16()
            if (liveTake) {
                // dmach.pd records two PCM channels with writesf~ -bytes 2.
                require(channels == 2 && bits == 16 && align == 4)
                require(rate in 8000..384000 && byteRate == rate.toLong() * align)
            }
        }
        seek(start + size + size % 2)
    }
    throw IllegalArgumentException("Missing PCM data chunk")
}

internal fun File.finalizeWaveHeader(): PcmLayout = RandomAccessFile(this, "rw").use { wave ->
    val layout = wave.readPcmLayout(streamingSizes = true)
    wave.writeWaveSizes(layout)
    layout
}

internal fun RandomAccessFile.writeWaveSizes(layout: PcmLayout) {
    seek(4)
    writeInt(Integer.reverseBytes((length() - 8).toInt()))
    seek(layout.dataOffset - 4)
    writeInt(Integer.reverseBytes(layout.dataBytes.toInt()))
}
