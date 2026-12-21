package atrapos.dmach.playback

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private fun interface StereoFrameSink {
    fun accept(left: Double, right: Double)
}

// Inspect the 44.1 kHz signal before clipping or dither. Sample peaks alone
// miss peaks between frames, especially on material close to Nyquist.
private class NormalPeak : StereoFrameSink {
    private val left = DoubleArray(64)
    private val right = DoubleArray(64)
    private var start = 0
    private var peak = 0.0

    override fun accept(left: Double, right: Double) {
        peak = maxOf(peak, abs(left), abs(right))
        // Mirror the ring so the 32-tap window stays contiguous across wrap.
        this.left[start] = left
        this.left[start + 32] = left
        this.right[start] = right
        this.right[start + 32] = right
        start = (start + 1) % 32
        for (weights in phases) {
            var l = 0.0
            var r = 0.0
            for (tap in weights.indices) {
                l += this.left[start + tap] * weights[tap]
                r += this.right[start + tap] * weights[tap]
            }
            peak = maxOf(peak, abs(l), abs(r))
        }
    }

    fun finish(): Double {
        repeat(16) { accept(0.0, 0.0) }
        return if (peak > target) target / peak else 1.0
    }

    private companion object {
        val target = 10.0.pow(-0.1 / 20)

        // Seven fractional phases plus the original sample give an 8x estimate.
        val phases = Array(7) { phase ->
            val weights = DoubleArray(32) { tap ->
                val x = PI * (tap - 15 - (phase + 1) / 8.0)
                sin(x) / x * (.42 + .5 * cos(x / 16) + .08 * cos(x / 8))
            }
            val sum = weights.sum()
            DoubleArray(weights.size) { weights[it] / sum }
        }
    }
}

// Offline only: bounded input/output buffers and a 96-tap, Blackman-windowed sinc.
// Filter before reducing sample rate; apply TPDF dither once at 16-bit quantization.
internal suspend fun File.writeNormalWave(destination: File, random: Random = Random.Default) {
    RandomAccessFile(this, "r").use { input ->
        val layout = input.readPcmLayout()
        layout.requireStereo24()
        val rate = layout.rate
        val dataOffset = layout.dataOffset
        val frames = layout.dataBytes / 6
        val outputRate = 44100
        val outputFrames = (frames * outputRate + rate / 2) / rate
        val outputBytes = outputFrames * 4
        require(outputBytes in 1..(0xffffffffL - 36))
        val radius = 48
        fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
        val divisor = gcd(rate, outputRate)
        val phases = outputRate / divisor
        val stride = rate / outputRate
        val phaseStep = (rate % outputRate) / divisor
        val cutoff = min(1.0, outputRate.toDouble() / rate) * .94
        val context = currentCoroutineContext()
        val kernels = Array(phases) { phase ->
            if (phase % 256 == 0) context.ensureActive()
            val fraction = phase.toDouble() / phases
            val weights = DoubleArray(radius * 2) { tap ->
                val distance = tap - radius + 1 - fraction
                val sinc = if (abs(distance) < 1e-12) cutoff else sin(PI * cutoff * distance) / (PI * distance)
                val window = .42 + .5 * cos(PI * distance / radius) + .08 * cos(2 * PI * distance / radius)
                sinc * window
            }
            val sum = weights.sum()
            FloatArray(weights.size) { (weights[it] / sum).toFloat() }
        }
        // Each output uses 96 consecutive stereo frames. Decode them once per
        // refill, including repeated edge samples, and share both channels across taps.
        val capacity = 2048
        val packed = ByteArray(capacity * 6)
        val decoded = DoubleArray(capacity * 2)
        var cacheStart = Long.MIN_VALUE
        var cacheEnd = Long.MIN_VALUE
        fun sample(offset: Int): Double {
            val value = (packed[offset].toInt() and 255) or
                ((packed[offset + 1].toInt() and 255) shl 8) or (packed[offset + 2].toInt() shl 16)
            return value / 8388608.0
        }
        fun refill(first: Long) {
            cacheStart = first
            cacheEnd = minOf(first + capacity, frames + radius)
            val start = maxOf(0L, first)
            val end = minOf(cacheEnd, frames)
            input.seek(dataOffset + start * 6)
            input.readFully(packed, 0, (end - start).toInt() * 6)
            for (i in 0 until (cacheEnd - first).toInt()) {
                val offset = ((first + i).coerceIn(start, end - 1) - start).toInt() * 6
                decoded[i * 2] = sample(offset)
                decoded[i * 2 + 1] = sample(offset + 3)
            }
        }
        fun resample(sink: StereoFrameSink) {
            var position = 0L
            var phase = 0
            for (frame in 0 until outputFrames) {
                if (frame % 1024 == 0L) context.ensureActive()
                val weights = kernels[phase]
                val first = position - radius + 1
                if (first < cacheStart || first + weights.size > cacheEnd) refill(first)
                var offset = (first - cacheStart).toInt() * 2
                var left = 0.0
                var right = 0.0
                for (tap in weights.indices) {
                    left += decoded[offset++] * weights[tap]
                    right += decoded[offset++] * weights[tap]
                }
                sink.accept(left, right)
                position += stride
                phase += phaseStep
                if (phase >= phases) {
                    phase -= phases
                    position++
                }
            }
        }

        // Replay the same filter with one file-wide gain and bounded memory.
        val meter = NormalPeak()
        resample(meter)
        val gain = meter.finish()
        context.ensureActive()
        destination.outputStream().buffered().use { output ->
            fun write16(value: Int) {
                output.write(value and 255)
                output.write((value ushr 8) and 255)
            }
            fun write32(value: Long) {
                write16(value.toInt())
                write16((value ushr 16).toInt())
            }
            output.write("RIFF".toByteArray(Charsets.US_ASCII))
            write32(36 + outputBytes)
            output.write("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            write32(16)
            write16(1)
            write16(2)
            write32(outputRate.toLong())
            write32(outputRate * 4L)
            write16(4)
            write16(16)
            output.write("data".toByteArray(Charsets.US_ASCII))
            write32(outputBytes)
            fun writeSample(value: Double) {
                val quantized = (value * gain * 32768 + random.nextDouble() - random.nextDouble())
                    .coerceIn(-32768.0, 32767.0).roundToInt()
                write16(quantized)
            }
            resample { left, right ->
                writeSample(left)
                writeSample(right)
            }
        }
    }
}
