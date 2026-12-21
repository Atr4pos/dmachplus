package atrapos.dmach.playback

import android.content.Context
import android.os.StatFs
import atrapos.dmach.BuildConfig
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Steps
import atrapos.dmach.data.Tempo
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Logger
import kotlin.time.DurationUnit
import kotlin.time.toDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.simno.kortholt.ExperimentalWaveFile
import net.simno.kortholt.Kortholt

data class RenderSnapshot(
    val patch: Patch,
    val fourNotes: Boolean,
    val bypass: Int,
    val revision: Long = 0L
)

// Keep stage measurements off the audio thread. Service stages are nested in the client render interval.
internal class ExportTiming {
    private val start = System.nanoTime()
    private var last = start
    private val stages = StringBuilder()

    fun mark(stage: String) {
        val now = System.nanoTime()
        stages.append(" ").append(stage).append("Us=").append((now - last) / 1000)
        last = now
    }

    fun report(operation: String, file: File) {
        val total = (last - start) / 1000
        Logger.getLogger("DMachExport").info("wav4 $operation id=${file.name.hashCode()} totalUs=$total$stages")
    }
}

internal data class RemoteWave(
    val frames: Long,
    val echoPending: Boolean
)

// A connected worker can stop replying. A growing PCM file renews the deadline
// even on a slow device or a long render with tails.
internal suspend fun awaitRenderProgress(
    result: Deferred<RemoteWave>,
    file: File,
    idleMillis: Long = 60_000
): RemoteWave {
    var bytes = file.length()
    while (true) {
        withTimeoutOrNull(idleMillis) { result.await() }?.let { return it }
        val written = file.length()
        check(written > bytes) { "Offline renderer stopped making progress" }
        bytes = written
    }
}

internal interface IsolatedWavePlayer {
    suspend fun renderIsolated(
        file: File,
        batch: PresetBatch,
        steps: Int,
        bpm: Int,
        tails: Boolean,
        quality: ExportQuality
    ): RemoteWave
}

internal interface FrameWavePlayer {
    suspend fun renderPattern(file: File, totalSteps: Int, bpm: Int, tails: Boolean, quality: ExportQuality): Long
}

internal fun patternFrames(totalSteps: Int, bpm: Int, rate: Int): Long {
    require(totalSteps > 0 && bpm > 0 && rate in 8000..384000)
    return (totalSteps * 15L * rate + bpm / 2) / bpm
}

enum class ExportQuality { NORMAL, MAX, STEMS }

internal class UnsupportedExportRate : IllegalStateException("48 kHz required")

internal fun requireExportRate(quality: ExportQuality, rate: Int) {
    if (quality != ExportQuality.NORMAL && rate != 48000) throw UnsupportedExportRate()
}

internal fun File.deleteUnclaimedExport() {
    File(parentFile, "$name.limiter.f32").delete()
    delete()
}

data class RenderedWave(
    val file: File,
    val tailLimitReached: Boolean = false,
    val source: RenderSnapshot? = null
)

@OptIn(ExperimentalWaveFile::class)
class WaveExporter(
    private val context: Context,
    private val kortholt: Kortholt.Player,
    private val modalEchoWindowSeconds: (Int) -> Double = { 0.0 },
    private val snapshot: (suspend () -> RenderSnapshot)? = null,
    private val availableBytes: (File) -> Long = { StatFs(it.absolutePath).availableBytes },
    private val hiddenEchoPending: () -> Boolean = { false }
) {
    private val isExporting = AtomicBoolean(false)
    private val renderMutex = Mutex()

    internal suspend fun isCurrent(expected: RenderSnapshot): Boolean = snapshot?.invoke() == expected

    fun isExporting(): Boolean = isExporting.get()

    // Native patch open/close must wait for rendering and its cleanup.
    internal suspend fun <T> withIdleRenderer(action: suspend () -> T): T = renderMutex.withLock { action() }

    suspend fun saveWaveFile(
        title: String,
        tempo: Tempo,
        steps: Steps,
        quality: ExportQuality = ExportQuality.NORMAL,
        repetitions: Int = 0,
        tails: Boolean = false,
        expected: RenderSnapshot? = null,
        beforeRender: suspend () -> Unit
    ): RenderedWave? = withIdleRenderer {
        require(repetitions == 0 || repetitions == 2 || repetitions == 4 || repetitions == 8)
        // withContext can discard a completed result on the return to a cancelled caller.
        var produced: RenderedWave? = null
        try {
            withContext(Dispatchers.IO) {
                produced = renderWaveFile(title, tempo, steps, quality, repetitions, tails, expected, beforeRender)
            }
            currentCoroutineContext().ensureActive()
            produced
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) { produced?.file?.deleteUnclaimedExport() }
            throw cancelled
        }
    }

    private suspend fun renderWaveFile(
        title: String,
        tempo: Tempo,
        steps: Steps,
        quality: ExportQuality,
        repetitions: Int,
        tails: Boolean,
        expected: RenderSnapshot?,
        beforeRender: suspend () -> Unit
    ): RenderedWave? {
        check(isExporting.compareAndSet(false, true)) { "Export already in progress" }
        val timing = if (BuildConfig.EXPORT_DIAGNOSTICS) ExportTiming() else null
        var rendered: File? = null
        var converted: File? = null
        var limiterTrace: File? = null
        var exportModeRequested = false
        var failure: Exception? = null
        fun cleanup(action: () -> Unit) {
            try {
                action()
            } catch (error: Exception) {
                val original = failure
                if (original == null) {
                    failure = error
                } else if (original !== error) {
                    original.addSuppressed(error)
                }
            }
        }
        var result: RenderedWave? = null
        try {
            // Reserve the renderer before taking the controller's stream mutex.
            // A resume already in flight finishes before beforeRender stops it;
            // subsequent resumes see isExporting and cannot restart the stream.
            check(expected == null || isCurrent(expected))
            beforeRender()
            timing?.mark("stop")
            val isolated = kortholt as? IsolatedWavePlayer
            val stems = quality == ExportQuality.STEMS
            check(!stems || isolated != null)
            if (isolated == null) {
                exportModeRequested = true
                kortholt.sendList("dmach-performance", 15, 1)
            }
            val dir = File(context.filesDir, "wav")
            check(dir.isDirectory || dir.mkdirs())
            // Share recipients may read asynchronously after the chooser/dialog closes.
            // Keep immutable exports for seven days, then prune on the next export.
            val cutoff = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
            dir.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
            val name = title.replace(Regex("[^\\p{L}\\p{N} _.-]"), "_").take(80).ifBlank { "DMACH" }
            val prefix = "${name}_${tempo.value}_BPM_${quality.name.lowercase()}_"
            val outputFile = File.createTempFile(if (stems) "mix_" else prefix, ".wav", dir)
            rendered = outputFile
            if (BuildConfig.BUILD_TYPE == "limiterDebug") {
                limiterTrace = File(dir, "${outputFile.name}.limiter.f32")
            }
            if (BuildConfig.EXPORT_DIAGNOSTICS) {
                Logger.getLogger("DMachExport").info("export.wav file=${outputFile.name}")
            }

            // Zero retains the original automatic export length.
            val loops = if (repetitions == 0) {
                if (steps.value <= 32) 2 else 1
            } else {
                repetitions
            }
            val totalSteps = loops * steps.value
            if (stems) {
                val frames = patternFrames(totalSteps, tempo.value, 48000) + if (tails) 60L * 48000 else 0L
                // 78 bytes/frame plus one float pair during STORE. Each input is
                // removed once copied, so no second complete set is needed.
                // Count only space available now, without reclaiming other apps' caches.
                check(availableBytes(dir) >= frames * 86L + 1024 * 1024)
            }
            val millisecondsPerBeat = 60000.0 / tempo.value
            val duration = (totalSteps * millisecondsPerBeat / 4).toDuration(DurationUnit.MILLISECONDS)
            var renderEcho: Double? = null
            var renderPending: Boolean? = null
            val renderedPatternFrames = if (isolated != null) {
                val state = checkNotNull(snapshot).invoke()
                check(expected == null || state == expected)
                check(state.patch.tempo == tempo && state.patch.steps == steps && state.patch.title == title)
                val batch = PresetBatch(kortholt)
                val controls = PureData(batch)
                controls.recallPreset(state.patch, state.fourNotes, focus = true)
                controls.setEffectBypass(state.bypass)
                batch.sendList("dmach-performance", 15, 1)
                batch.sendBang("dmach-fx")
                timing?.mark("prepare")
                val remote = isolated.renderIsolated(outputFile, batch, totalSteps, tempo.value, tails, quality)
                if (tails) {
                    renderEcho = controls.modalEchoWindowSeconds(tempo.value)
                    renderPending = controls.modalReturnModulated() && remote.echoPending
                }
                remote.frames
            } else {
                if (tails) kortholt.sendFloat("dmach-export-steps", totalSteps.toFloat())
                kortholt.sendBang("dmach-fx")
                kortholt.saveWaveFile(
                    outputFile = outputFile,
                    duration = if (tails) duration + 60.toDuration(DurationUnit.SECONDS) else duration,
                    startBang = if (tails) "dmach-export-play" else "play",
                    stopBang = "stop"
                )
                null
            }
            timing?.mark("render")
            val layout = outputFile.finalizeWaveHeader()
            if (renderedPatternFrames != null) {
                layout.requireStereo24()
                val expected = renderedPatternFrames + if (tails) 60L * layout.rate else 0L
                check(layout.dataBytes == expected * layout.blockAlign) { "Unexpected WAV frame count" }
            }
            if (quality != ExportQuality.NORMAL) {
                layout.requireStereo24()
                requireExportRate(quality, layout.rate)
            }
            // Return modulation can hide active feedback throughout the final quiet interval.
            // Always run the PCM scan and trim, independently of the warning.
            val tailLimitReached = if (tails) {
                val hiddenEcho = renderPending ?: hiddenEchoPending()
                val echo = renderEcho ?: modalEchoWindowSeconds(tempo.value)
                val limited = if (renderedPatternFrames != null) {
                    outputFile.trimWaveTailFrames(renderedPatternFrames, echo, layout)
                } else {
                    outputFile.trimWaveTail(duration.inWholeMilliseconds, echo, layout)
                }
                limited || hiddenEcho
            } else {
                false
            }
            limiterTrace?.let { trace ->
                // Trim the same suffix as the stereo master, before any Normal resampling.
                val frameBytes = 11L * Float.SIZE_BYTES
                check(trace.length() == layout.dataBytes / layout.blockAlign * frameBytes)
                val keptFrames = (outputFile.length() - layout.dataOffset) / layout.blockAlign
                RandomAccessFile(trace, "rw").use { it.setLength(keptFrames * frameBytes) }
            }
            timing?.mark("finalize")
            val file = if (stems) {
                File.createTempFile(prefix, ".zip", dir).also {
                    converted = it
                    val frames = (outputFile.length() - layout.dataOffset) / layout.blockAlign
                    outputFile.writeStemArchive(it, frames, layout.dataBytes / layout.blockAlign)
                }
            } else if (quality == ExportQuality.NORMAL) {
                File.createTempFile(prefix, ".wav", dir).also {
                    converted = it
                    outputFile.writeNormalWave(it)
                    check(outputFile.delete())
                    rendered = null
                }
            } else {
                outputFile
            }
            timing?.mark(if (stems) "zip" else "convert")
            if (file != outputFile) {
                limiterTrace?.let { trace ->
                    val target = File(dir, "${file.name}.limiter.f32")
                    check(trace.renameTo(target))
                    limiterTrace = target
                }
            }
            check(expected == null || isCurrent(expected))
            currentCoroutineContext().ensureActive()
            result = RenderedWave(file, tailLimitReached, expected)
            timing?.mark("validate")
            timing?.report(
                "export quality=$quality bpm=${tempo.value} steps=$totalSteps tails=$tails " +
                    "renderId=${outputFile.name.hashCode()}",
                file
            )
        } catch (cancelled: CancellationException) {
            failure = cancelled
            throw cancelled
        } catch (error: Exception) {
            failure = error
        } finally {
            if (exportModeRequested) {
                if (tails) {
                    cleanup { kortholt.sendBang("dmach-export-cancel") }
                    cleanup { kortholt.sendBang("stop") }
                }
                cleanup { kortholt.sendList("dmach-performance", 15, 0) }
                // The WAV is closed; clear offline-rendered effect tails before
                // releasing live audio to resume.
                cleanup { kortholt.sendBang("dmach-fx") }
            }
            if (quality == ExportQuality.STEMS) {
                cleanup {
                    if (result != null && failure == null) rendered?.delete() else rendered?.deleteStemFiles()
                }
            }
            if (result == null || failure != null) {
                cleanup { limiterTrace?.delete() }
                cleanup { rendered?.delete() }
                cleanup { converted?.delete() }
            }
            isExporting.set(false)
        }
        val error = failure
        if (error is CancellationException || error is UnsupportedExportRate) throw error
        return if (error == null) result else null
    }
}
