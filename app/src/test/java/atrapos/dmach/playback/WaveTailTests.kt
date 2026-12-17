package atrapos.dmach.playback

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WaveTailTests {
    @get:Rule
    val folder = TemporaryFolder()

    private fun wave(seconds: Int, rate: Int = 48000, sample: (Int, Int) -> Int): File {
        val frames = seconds * rate
        val bytes = ByteBuffer.allocate(44 + frames * 6).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(bytes.capacity() - 8).put("WAVEfmt ".toByteArray()).putInt(16)
        bytes.putShort(1).putShort(2).putInt(rate).putInt(rate * 6).putShort(6).putShort(24)
        bytes.put("data".toByteArray()).putInt(frames * 6)
        repeat(frames) { frame ->
            repeat(2) { channel ->
                val value = sample(frame, channel)
                bytes.put(value.toByte()).put((value shr 8).toByte()).put((value shr 16).toByte())
            }
        }
        return folder.newFile().apply { writeBytes(bytes.array()) }
    }

    @Test
    fun fractionalLoopAndTailUseTheSameFrame(): Unit = runBlocking {
        val frames = patternFrames(32, 123, 48000)
        assertThat(frames).isEqualTo(187317L)
        assertThat(patternFrames(32, 123, 44100)).isEqualTo(172098L)
        assertThat(patternFrames(512, 1, 48000) * 6).isEqualTo(2211840000L)
        val file = wave(7) { _, _ -> 0 }
        assertThat(file.trimWaveTailFrames(frames, 0.0)).isFalse()
        assertThat(file.length()).isEqualTo(44L + (frames + 96000) * 6)
    }

    @Test
    fun fractionalWindowsStayAnchoredAtPatternAcrossReverseReads() = runBlocking {
        val rate = 22050
        val pattern = 121L
        val start = pattern + 113 * rate / 100
        val end = pattern + 114 * rate / 100
        val file = wave(6, rate) { frame, channel ->
            if (channel == 1 && frame.toLong() in start until end) 8389 else 8388
        }
        assertThat(file.trimWaveTailFrames(pattern, 0.0)).isFalse()
        assertThat(file.length()).isEqualTo(44L + (end + 2 * rate) * 6)
    }

    @Test
    fun partialFinalWindowCountsEvenOneLateFrame() = runBlocking {
        val rate = 48000
        val file = wave(4, rate) { frame, _ -> if (frame == 4 * rate - 1) 9000 else 0 }
        assertThat(file.trimWaveTailFrames(rate - 1L, 0.0)).isTrue()
        assertThat(file.length()).isEqualTo(44L + 4 * rate * 6)
    }

    @Test
    fun waitsForBothChannelsAndTwoContinuousQuietSeconds() = runBlocking {
        val file = wave(7) { frame, channel ->
            when {
                frame < 48000 -> 838860
                // Delayed return after one quiet second, in the right channel only.
                frame in 96000 until 144000 && channel == 1 -> -838860
                else -> 0
            }
        }
        val original = file.readBytes()

        file.trimWaveTail(1000)

        val bytes = file.readBytes()
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertThat(bytes.size).isEqualTo(44 + 5 * 48000 * 6)
        assertThat(header.getInt(4)).isEqualTo(bytes.size - 8)
        assertThat(header.getInt(40)).isEqualTo(bytes.size - 44)
        assertThat(bytes.copyOfRange(44, bytes.size)).isEqualTo(original.copyOfRange(44, bytes.size))
    }

    @Test
    fun keepsClockedModalRepeatAfterLongSilentGap() = runBlocking {
        val rate = 48000
        val file = wave(9, rate) { frame, _ ->
            if (frame in 5 * rate until 5 * rate + rate / 100) 838860 else 0
        }

        file.trimWaveTail(1000)

        assertThat(file.length()).isEqualTo(44L + (7L * rate + rate / 100) * 6)
    }

    @Test
    fun quietPatternIsKeptAndLowLevelTailQualifies() = runBlocking {
        // About -78.5 dBFS, nonzero; silence inside the pattern must not stop export.
        for (rate in listOf(48000, 44100, 22050)) {
            val file = wave(7, rate) { _, _ -> 1000 }
            file.trimWaveTail(3000)
            assertThat(file.length()).isEqualTo(44L + 5L * rate * 6)
        }
    }

    @Test
    fun warnsOnlyWhenTheLastAudibleWindowLeavesLessThanTwoQuietSeconds() = runBlocking {
        val rate = 48000
        for (extraFrames in listOf(0, rate / 100)) {
            val file = wave(5, rate) { frame, channel ->
                if (channel == 1 && frame in 2 * rate until 3 * rate + extraFrames) 838860 else 0
            }
            assertThat(file.trimWaveTail(1000)).isEqualTo(extraFrames > 0)
        }
    }

    @Test
    fun longEchoWarnsAcrossFourQuietSecondsWithoutExtendingTheTrim() = runBlocking {
        val rate = 48000
        val file = wave(9, rate) { frame, _ -> if (frame in 4 * rate until 5 * rate) 838860 else 0 }
        assertThat(file.trimWaveTail(1000, echoSeconds = 8.0)).isTrue()
        assertThat(file.length()).isEqualTo(44L + 7L * rate * 6)
    }

    @Test
    fun sustainedTailRetainsTheEntireAvailableWindow() = runBlocking {
        val file = wave(4) { _, _ -> 838860 }
        val before = file.readBytes()

        assertThat(file.trimWaveTail(1000)).isTrue()

        assertThat(file.readBytes()).isEqualTo(before)
    }
}
