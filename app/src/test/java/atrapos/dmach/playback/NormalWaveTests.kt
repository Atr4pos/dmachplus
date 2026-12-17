package atrapos.dmach.playback

import com.google.common.truth.Truth.assertThat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NormalWaveTests {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun stereoConversionMatchesIndependentChannelFilteringAtEdgesAndCacheRefill() {
        val frames = 9000
        val source = Random(31)
        // Keep this fixture below the ceiling to check unscaled PCM and dither exactly.
        val samples = Array(2) { IntArray(frames) { source.nextInt(-2097152, 2097152) } }
        val bytes = ByteBuffer.allocate(44 + frames * 6).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(36 + frames * 6).put("WAVEfmt ".toByteArray()).putInt(16)
        bytes.putShort(1).putShort(2).putInt(48000).putInt(288000).putShort(6).putShort(24)
        bytes.put("data".toByteArray()).putInt(frames * 6)
        repeat(frames) { frame ->
            samples.forEach { channel ->
                val value = channel[frame]
                bytes.put(value.toByte()).put((value shr 8).toByte()).put((value shr 16).toByte())
            }
        }
        val input = folder.newFile().apply { writeBytes(bytes.array()) }
        val output = folder.newFile()
        runBlocking { input.writeNormalWave(output, Random(13)) }
        val converted = ByteBuffer.wrap(output.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val outputFrames = (frames * 44100L + 24000) / 48000
        val dither = Random(13)
        for (frame in 0 until outputFrames) {
            val position = frame * 48000 / 44100
            val fraction = (frame * 48000 % 44100 / 300).toDouble() / 147
            for (channel in samples.indices) {
                val up = dither.nextDouble()
                val down = dither.nextDouble()
                if (frame > 1 &&
                    position !in 1949..1957 &&
                    position !in 8140..8200 &&
                    frame < outputFrames - 2
                ) {
                    continue
                }
                val cutoff = 44100.0 / 48000 * .94
                val kernel = DoubleArray(96) { tap ->
                    val x = tap - 47 - fraction
                    val sinc = if (abs(x) < 1e-12) cutoff else sin(PI * cutoff * x) / (PI * x)
                    sinc * (.42 + .5 * cos(PI * x / 48) + .08 * cos(2 * PI * x / 48))
                }
                val sum = kernel.sum()
                var value = 0.0
                kernel.forEachIndexed { tap, weight ->
                    val index = (position.toInt() + tap - 47).coerceIn(0, frames - 1)
                    value += samples[channel][index] / 8388608.0 * (weight / sum).toFloat()
                }
                val expected = (value * 32768 + up - down).coerceIn(-32768.0, 32767.0).roundToInt()
                assertThat(converted.getShort(44 + frame.toInt() * 4 + channel * 2).toInt()).isEqualTo(expected)
            }
        }
    }

    @Test
    fun lateIntersamplePeakAttenuatesBothChannelsFromTheFirstFrame() {
        val frames = 12000
        val bytes = ByteBuffer.wrap(streamingWaveBytes(dataBytes = frames * 6)).order(ByteOrder.LITTLE_ENDIAN)
        bytes.putInt(24, 44100).putInt(28, 44100 * 6).position(44)
        repeat(frames) { frame ->
            // Four samples per cycle at 45 degrees: sample peak 0.8, reconstructed peak 1.13.
            val envelope = minOf(1.0, (frame - 9000) / 500.0, (frames - 1 - frame) / 500.0).coerceAtLeast(0.0)
            val right = (.8 * envelope * 8388608).roundToInt() * if (frame % 4 < 2) 1 else -1
            bytes.put(0).put(0).put(32) // Left reference at 0.25 throughout.
            bytes.put(right.toByte()).put((right shr 8).toByte()).put((right shr 16).toByte())
        }
        val input = folder.newFile().apply {
            writeBytes(bytes.array())
            finalizeWaveHeader()
        }
        val output = folder.newFile()
        runBlocking { input.writeNormalWave(output, Random(42)) }
        val pcm = ByteBuffer.wrap(output.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val gain = .988553 / (.8 * sqrt(2.0))
        for (frame in listOf(0, 5000, 10000, frames - 1)) {
            assertThat(pcm.getShort(44 + frame * 4) / 8192.0).isWithin(.001).of(gain)
        }
        for (frame in 10000..11000) {
            val magnitude = abs(pcm.getShort(46 + frame * 4) / 32768.0)
            assertThat(magnitude).isWithin(.001).of(.8 * gain)
        }
    }

    @Test
    fun conversionPreservesStereoPitchAndDurationAndRejectsUltrasonicAliasing() {
        val frames = 4800
        val bytes = ByteBuffer.allocate(44 + frames * 6).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(36 + frames * 6).put("WAVEfmt ".toByteArray()).putInt(16)
        bytes.putShort(1).putShort(2).putInt(48000).putInt(288000).putShort(6).putShort(24)
        bytes.put("data".toByteArray()).putInt(frames * 6)
        repeat(frames) { frame ->
            for (frequency in listOf(1000, 23000)) {
                val value = (.25 * sin(2 * PI * frequency * frame / 48000) * 8388607).roundToInt()
                bytes.put(value.toByte()).put((value shr 8).toByte()).put((value shr 16).toByte())
            }
        }
        val input = folder.newFile().apply { writeBytes(bytes.array()) }
        val output = folder.newFile()
        runBlocking { input.writeNormalWave(output) }
        val pcm = ByteBuffer.wrap(output.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertThat(output.length()).isEqualTo(44L + 4410 * 4)
        assertThat(pcm.getInt(4)).isEqualTo(output.length().toInt() - 8)
        assertThat(pcm.getShort(22).toInt()).isEqualTo(2)
        assertThat(pcm.getInt(24)).isEqualTo(44100)
        assertThat(pcm.getShort(34).toInt()).isEqualTo(16)
        assertThat(pcm.getInt(40)).isEqualTo(4410 * 4)
        var error = 0.0
        var rejected = 0.0
        for (frame in 200 until 4210) {
            val left = pcm.getShort(44 + frame * 4) / 32768.0
            val right = pcm.getShort(46 + frame * 4) / 32768.0
            val expected = .25 * sin(2 * PI * 1000 * frame / 44100)
            error += (left - expected) * (left - expected)
            rejected += right * right
        }
        assertThat(sqrt(error / 4010)).isLessThan(.0001)
        assertThat(sqrt(rejected / 4010)).isLessThan(.0001)
        assertThat(input.readBytes()).isEqualTo(bytes.array())
    }
}
