package atrapos.dmach.playback

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal fun streamingWaveBytes(extraChunk: Boolean = false, dataBytes: Int = 60): ByteArray {
    val extra = if (extraChunk) 12 else 0
    val bytes = ByteBuffer.allocate(44 + extra + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
    bytes.put("RIFF".toByteArray()).putInt(Int.MAX_VALUE).put("WAVEfmt ".toByteArray()).putInt(16)
    bytes.putShort(1).putShort(2).putInt(48000).putInt(288000).putShort(6).putShort(24)
    if (extraChunk) bytes.put("JUNK".toByteArray()).putInt(3).put(byteArrayOf(1, 2, 3, 0))
    bytes.put("data".toByteArray()).putInt(Int.MAX_VALUE)
    if (dataBytes == 60) bytes.put(ByteArray(dataBytes) { it.toByte() })
    return bytes.array()
}

class WaveHeaderTests {
    @get:Rule
    val folder = TemporaryFolder()

    private fun wave(extraChunk: Boolean = false): File = folder.newFile().apply {
        writeBytes(streamingWaveBytes(extraChunk))
    }

    @Test
    fun streamingSizesAreFinalizedWithoutChangingFormatOrAudio() {
        for (extra in listOf(false, true)) {
            val file = wave(extra)
            val expected = file.readBytes()
            val header = ByteBuffer.wrap(expected).order(ByteOrder.LITTLE_ENDIAN)
            header.putInt(4, expected.size - 8)
            header.putInt(if (extra) 52 else 40, 60)

            file.finalizeWaveHeader()

            assertThat(file.readBytes()).isEqualTo(expected)
            file.finalizeWaveHeader()
            assertThat(file.readBytes()).isEqualTo(expected)
        }
    }

    @Test
    fun maxFormatValidationUsesTheFormatChunkAfterPaddedMetadata() {
        val file = wave()
        val pcm = file.readBytes()
        val metadata = byteArrayOf(74, 85, 78, 75, 1, 0, 0, 0, 42, 0)
        file.writeBytes(pcm.copyOfRange(0, 12) + metadata + pcm.copyOfRange(12, pcm.size))
        val layout = file.finalizeWaveHeader()
        layout.requireStereo24()
        assertThat(layout.rate).isEqualTo(48000)
        assertThat(layout.dataOffset).isEqualTo(54L)
        assertThat(layout.dataBytes).isEqualTo(60L)
    }

    @Test
    fun finalizedTailMatchesStandaloneForPaddedSilentExactAndCappedFiles() = runBlocking {
        val rate = 48000
        for (seconds in 2..4) {
            val file = folder.newFile().apply { writeBytes(streamingWaveBytes(true, rate * 6 * seconds)) }
            val layout = file.finalizeWaveHeader()
            val before = file.readBytes()
            val reference = folder.newFile().apply { writeBytes(before) }
            val capped = file.trimWaveTailFrames(rate.toLong(), 0.0, layout)
            assertThat(capped).isEqualTo(seconds < 3)
            assertThat(reference.trimWaveTail(1000)).isEqualTo(capped)
            assertThat(file.readBytes()).isEqualTo(reference.readBytes())
            if (seconds <= 3) assertThat(file.readBytes()).isEqualTo(before)
            assertThat(layout.dataBytes).isEqualTo(rate * 6L * seconds)
        }
    }

    @Test
    fun paddedStreamingFileSurvivesMaxValidationTailTrimmingAndNormalConversion() = runBlocking {
        val file = folder.newFile().apply { writeBytes(streamingWaveBytes(true, 48000 * 6 * 4)) }
        val initial = file.finalizeWaveHeader()
        initial.requireStereo24()
        assertThat(initial.dataOffset).isEqualTo(56L)
        assertThat(initial.dataBytes).isEqualTo(48000L * 6 * 4)

        file.trimWaveTail(1000, finalizedLayout = initial)
        val trimmed = RandomAccessFile(file, "r").use { it.readPcmLayout() }
        assertThat(trimmed.dataOffset).isEqualTo(initial.dataOffset)
        assertThat(trimmed.dataBytes).isEqualTo(48000L * 6 * 3)

        val normal = folder.newFile()
        file.writeNormalWave(normal)
        val converted = RandomAccessFile(normal, "r").use { it.readPcmLayout() }
        assertThat(converted.bitsPerSample).isEqualTo(16)
        assertThat(converted.rate).isEqualTo(44100)
        assertThat(converted.dataBytes).isEqualTo(44100L * 4 * 3)
    }

    @Test
    fun cancelledNormalConversionLeavesDestinationEmpty() = runBlocking {
        val file = wave().also { it.finalizeWaveHeader() }
        val output = folder.newFile()
        launch {
            cancel()
            file.writeNormalWave(output)
        }.join()
        assertThat(output.length()).isEqualTo(0L)
    }

    @Test
    fun partialFrameIsRejectedBeforeEitherHeaderFieldChanges() {
        val file = wave()
        file.appendBytes(byteArrayOf(1))
        val before = file.readBytes()

        val result = runCatching { file.finalizeWaveHeader() }

        assertThat(result.isFailure).isTrue()
        assertThat(file.readBytes()).isEqualTo(before)
    }

    @Test
    fun truncatedHeaderIsRejectedWithoutMutation() {
        val file = folder.newFile().apply { writeBytes("RIFF".toByteArray()) }

        assertThat(runCatching { file.finalizeWaveHeader() }.isFailure).isTrue()
        assertThat(file.readBytes()).isEqualTo("RIFF".toByteArray())
    }
}
