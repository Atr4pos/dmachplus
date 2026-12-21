package atrapos.dmach.playback

import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Scan native 24-bit stereo before Normal conversion/dither. Keep two seconds
// below -60 dBFS RMS in BOTH channels, checking non-overlapping 10 ms windows.
// Warn separately if the render ends before the next possible long Echo.
internal suspend fun File.trimWaveTail(
    patternMilliseconds: Long,
    echoSeconds: Double = 0.0,
    finalizedLayout: PcmLayout? = null
): Boolean = trimWaveTailFrom(echoSeconds, finalizedLayout) { rate, frames ->
    require(patternMilliseconds in 0..(frames * 1000 / rate))
    (patternMilliseconds * rate + 999) / 1000
}

internal suspend fun File.trimWaveTailFrames(
    patternFrames: Long,
    echoSeconds: Double,
    finalizedLayout: PcmLayout? = null
): Boolean = trimWaveTailFrom(echoSeconds, finalizedLayout) { _, _ -> patternFrames }

private suspend fun File.trimWaveTailFrom(
    echoSeconds: Double,
    finalizedLayout: PcmLayout?,
    cutoff: (Int, Long) -> Long
): Boolean {
    return RandomAccessFile(this, "rw").use { wave ->
        val layout = finalizedLayout ?: wave.readPcmLayout()
        if (finalizedLayout != null) check(wave.length() == layout.dataOffset + layout.dataBytes)
        layout.requireStereo24()
        val rate = layout.rate
        val dataOffset = layout.dataOffset
        val frames = layout.dataBytes / 6
        val startFrame = cutoff(rate, frames)
        require(startFrame in 0..frames)
        // Group reads while keeping 10 ms boundaries anchored to the pattern.
        val groupSize = 8
        val buffer = ByteArray(((rate * groupSize + 99) / 100) * 6)
        fun sample(index: Int): Double {
            val value = (buffer[index].toInt() and 255) or
                ((buffer[index + 1].toInt() and 255) shl 8) or
                (buffer[index + 2].toInt() shl 16)
            return value / 8388608.0
        }
        fun boundary(window: Long) = startFrame + window * rate / 100
        var window = ((frames - startFrame) * 100 + rate - 1) / rate
        var end = frames
        var lastAudibleEnd = startFrame
        val context = currentCoroutineContext()
        scan@ while (window > 0) {
            val first = maxOf(0L, window - groupSize)
            val start = boundary(first)
            context.ensureActive()
            wave.seek(dataOffset + start * 6)
            wave.readFully(buffer, 0, (end - start).toInt() * 6)
            while (window > first) {
                context.ensureActive()
                val frame = boundary(--window)
                val blockFrames = (end - frame).toInt()
                var leftPower = 0.0
                var rightPower = 0.0
                for (offset in (frame - start).toInt() * 6 until (end - start).toInt() * 6 step 6) {
                    val left = sample(offset)
                    val right = sample(offset + 3)
                    leftPower += left * left
                    rightPower += right * right
                }
                if (leftPower / blockFrames > 1e-6 || rightPower / blockFrames > 1e-6) {
                    lastAudibleEnd = end
                    break@scan
                }
                end = frame
            }
        }
        // Clocked resonator repeats can be separated by more than two seconds.
        // Confirm silence after the last audible window in the rendered tail.
        val requiredFrames = lastAudibleEnd + 2L * rate
        if (requiredFrames < frames) {
            val keptBytes = requiredFrames * 6
            wave.setLength(dataOffset + keptBytes)
            wave.writeWaveSizes(layout.copy(dataBytes = keptBytes))
        } else if (finalizedLayout == null) {
            // Standalone callers still need the original streaming-size validation and repair.
            wave.writeWaveSizes(wave.readPcmLayout(streamingSizes = true))
        }
        val quietFrames = frames - lastAudibleEnd
        requiredFrames > frames || (echoSeconds > 2.0 && quietFrames <= echoSeconds * rate)
    }
}
