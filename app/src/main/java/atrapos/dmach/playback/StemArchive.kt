package atrapos.dmach.playback

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.CompressionMethod

// Ordered as dac~ pairs 3–20 in the offline patch. The master stays on 1–2.
private val tracks = listOf(
    "01 Kick", "02 Snare", "03 Clap", "04 Tom", "05 Cowbell", "06 HiHat",
    "07 Bass", "08 Poly", "09 Effects"
)

private const val HEADER_BYTES = 58

internal fun File.stemFile(index: Int) = File(parentFile, "$name.stem$index")

internal fun File.deleteStemFiles() {
    tracks.indices.forEach { stemFile(it).delete() }
    delete()
}

private fun floatHeader(frames: Long): ByteArray {
    val bytes = frames * 8
    require(frames > 0 && bytes + HEADER_BYTES - 8 <= 0xffffffffL)
    val header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray()).putInt((bytes + HEADER_BYTES - 8).toInt())
    header.put("WAVEfmt ".toByteArray()).putInt(18)
    header.putShort(3).putShort(2).putInt(48000).putInt(48000 * 8)
    header.putShort(8).putShort(32).putShort(0)
    header.put("fact".toByteArray()).putInt(4).putInt(frames.toInt())
    header.put("data".toByteArray()).putInt(bytes.toInt())
    return header.array()
}

internal suspend fun File.writeStemArchive(destination: File, frames: Long, renderedFrames: Long) {
    require(frames <= renderedFrames)
    val header = floatHeader(frames)
    // All tracks share the master's endpoint. Keep quiet instruments and do not
    // normalize individual files. STORE lets the writer compute CRCs as it copies.
    check(destination.length() == 0L && destination.delete())
    ZipFile(destination).use { zip ->
        zip.bufferSize = 64 * 1024
        suspend fun add(source: File, label: String) {
            val parameters = ZipParameters().apply {
                compressionMethod = CompressionMethod.STORE
                fileNameInZip = "$label.wav"
                isWriteExtendedLocalFileHeader = false
            }
            suspendCancellableCoroutine<Unit> { continuation ->
                continuation.invokeOnCancellation { zip.progressMonitor.isCancelAllTasks = true }
                continuation.resumeWith(runCatching { zip.addFile(source, parameters) })
            }
            currentCoroutineContext().ensureActive()
        }
        tracks.forEachIndexed { index, label ->
            currentCoroutineContext().ensureActive()
            val source = stemFile(index)
            check(source.length() == HEADER_BYTES + renderedFrames * 8) { "Incomplete stem $label" }
            RandomAccessFile(source, "rw").use { wave ->
                wave.setLength(HEADER_BYTES + frames * 8)
                wave.write(header)
            }
            add(source, label)
            check(source.delete())
        }
        currentCoroutineContext().ensureActive()
        add(this, "10 Master")
        check(zip.fileHeaders.size == tracks.size + 1)
    }
    currentCoroutineContext().ensureActive()
}
