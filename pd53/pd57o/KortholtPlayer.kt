// Modified by the DMach+ project from Kortholt (Apache-2.0). See THIRD_PARTY_NOTICES.md.
package net.simno.kortholt

import android.content.Context
import android.media.AudioManager
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import androidx.annotation.RawRes
import androidx.core.content.getSystemService
import atrapos.dmach.BuildConfig
import atrapos.dmach.playback.AxisSink
import atrapos.dmach.playback.ExportQuality
import atrapos.dmach.playback.FrameWavePlayer
import atrapos.dmach.playback.IsolatedWavePlayer
import atrapos.dmach.playback.LiveTakeStatus
import atrapos.dmach.playback.PdInitializer
import atrapos.dmach.playback.PresetBatch
import atrapos.dmach.playback.PresetSink
import atrapos.dmach.playback.RemoteWave
import atrapos.dmach.playback.RenderService
import atrapos.dmach.playback.StreamErrorSource
import atrapos.dmach.playback.patternFrames
import atrapos.dmach.playback.requireExportRate
import atrapos.dmach.util.StartupDiagnostics
import com.getkeepsafe.relinker.ReLinker
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BooleanSupplier
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.lingala.zip4j.ZipFile
import org.puredata.core.PdBase

internal class KortholtPlayer(
    private val context: Context,
    private val dispatcher: CoroutineDispatcher
) : Kortholt.Player,
    PdInitializer,
    StreamErrorSource,
    FrameWavePlayer,
    LiveTakeStatus,
    PresetSink,
    AxisSink,
    IsolatedWavePlayer {

    override fun liveTakeResult(path: String): Int = nativeTakeResult(path)

    private external fun nativeTakeResult(path: String): Int

    private val pdBase = PdBase()
    private val patchHandle = AtomicLong(NOT_SET)
    private val kortholtHandle = AtomicLong(NOT_SET)
    private val errorReader = AtomicReference<ParcelFileDescriptor?>()

    // The patch outlives a disconnected stream, including its queued master audio.
    private var livePatchRate = 0

    @Volatile
    private var initialized = false

    // Let the controller own the retry. Construction during dependency injection
    // is too early to surface a failure to the preset screen.
    @Synchronized
    override fun initializePd() {
        if (initialized) return
        try {
            ReLinker.loadLibrary(context, "pd", VERSION)
            ReLinker.loadLibrary(context, "pdnative", VERSION)
            ReLinker.loadLibrary(context, "kortholt", VERSION)
            pdBase.initialize()
            initialized = true
        } catch (failure: OutOfMemoryError) {
            throw IllegalStateException("Insufficient memory for Pd", failure)
        } catch (failure: UnsatisfiedLinkError) {
            throw IllegalStateException("Could not load audio engine", failure)
        }
    }

    override suspend fun openPatch(
        @RawRes patchRes: Int,
        patchName: String,
        extractZip: Boolean
    ) = withContext(dispatcher) {
        runCatching {
            check(initialized && patchHandle.get() == NOT_SET)
            pdBase.addToSearchPath(context.applicationInfo.nativeLibraryDir)
            context.resources.openRawResource(patchRes).use { input ->
                val dir = if (android.app.Application.getProcessName().endsWith(":wav")) {
                    File(context.cacheDir, "offline-pd")
                } else {
                    context.cacheDir
                }
                val patchFile = File(dir, patchName)
                if (extractZip) {
                    dir.mkdirs()
                    val zip = File.createTempFile("temp", ".zip", dir)
                    try {
                        StartupDiagnostics.timed("patch.zip.copy") {
                            zip.outputStream().use { output -> input.copyTo(output) }
                        }
                        StartupDiagnostics.timed("patch.zip.extract") {
                            ZipFile(zip).use { archive ->
                                check(archive.getFileHeader(patchName) != null)
                                archive.extractAll(dir.absolutePath)
                            }
                        }
                    } finally {
                        zip.delete()
                    }
                } else {
                    patchFile.outputStream().use { output -> input.copyTo(output) }
                }
                try {
                    check(patchFile.isFile)
                    if (BuildConfig.BUILD_TYPE == "limiterDebug" &&
                        android.app.Application.getProcessName().endsWith(":wav")
                    ) {
                        // Only the private offline copy gets extra libpd outputs. Keep dac~ at index 0.
                        val patch = patchFile.readText()
                        val stereo = "dac~ 1 2;"
                        val taps = listOf(
                            "140 0", "140 1", // detector input
                            "70 0", // linked gain
                            "73 0", "74 0", // limited audio
                            "168 0", "175 0", // delayed trim and monitor gain
                            "58 0", "59 0" // master Sat input
                        )
                        check(stereo in patch)
                        val channels = (1..taps.size + 2).joinToString(" ")
                        patchFile.writeText(
                            patch.replaceFirst(stereo, "dac~ $channels;") + "\n" +
                                taps.mapIndexed { i, tap -> "#X connect $tap 0 ${i + 2};" }.joinToString("\n") + "\n"
                        )
                    }
                    val handle = StartupDiagnostics.timed("patch.pd.open") {
                        pdBase.openFile(patchFile.name, dir.absolutePath)
                    }
                    if (handle != 0L && handle != NOT_SET) patchHandle.set(handle)
                    drainDiagnostics()
                    check(handle != 0L && handle != NOT_SET)
                } finally {
                    patchFile.delete()
                }
            }
        }.isSuccess
    }

    override suspend fun closePatch() = withContext(dispatcher) {
        runCatching {
            releaseStream()
            patchHandle.get().takeIf { it != NOT_SET }?.let {
                pdBase.closeFile(it)
                patchHandle.set(NOT_SET)
                livePatchRate = 0
            }
        }.isSuccess
    }

    override suspend fun startStream() = startStream(false) {}

    override suspend fun startStream(
        foregroundReturn: Boolean,
        errors: suspend (Int) -> Unit
    ) = withContext(dispatcher) {
        runCatching {
            releaseStream()
            setDefaultStreamValues()
            create(errors, foregroundReturn = foregroundReturn)
        }.isSuccess
    }

    private fun create(
        errors: (suspend (Int) -> Unit)?,
        stems: Boolean = false,
        foregroundReturn: Boolean = false
    ): Long {
        check(initialized && kortholtHandle.get() == NOT_SET)
        val handle = nativeCreateKortholt(errors != null)
        check(handle != NOT_SET && handle != 0L)
        // Retain ownership even if opening fails part way through starting the stream.
        kortholtHandle.set(handle)
        if (errors == null) {
            check(nativeOpenKortholt(handle, null, -1, stems, 0, false))
        } else {
            val (reader, writer) = ParcelFileDescriptor.createSocketPair()
            errorReader.set(reader)
            writer.use {
                check(nativeOpenKortholt(handle, getExclusiveCores(), it.fd, stems, livePatchRate, foregroundReturn))
                livePatchRate = nativeStreamRate(handle)
            }
            // One blocking read per live stream. Release closes the reader, even
            // when Oboe retains its detached error callback past stream close.
            CoroutineScope(Dispatchers.IO).launch {
                val code = runCatching { ParcelFileDescriptor.AutoCloseInputStream(reader).use { it.read() } }
                    .getOrDefault(-1)
                if (errorReader.compareAndSet(reader, null)) errors(code)
            }
        }
        return handle
    }

    private fun releaseStream() {
        val handle = kortholtHandle.get()
        if (handle == NOT_SET) return
        errorReader.getAndSet(null)?.close()
        check(nativeDeleteKortholt(handle)) { "Audio stream has not closed" }
        kortholtHandle.set(NOT_SET)
        drainDiagnostics()
    }

    private fun drainDiagnostics() {
        if (!BuildConfig.DEBUG) return
        val counts = nativeDebugDiagnostics()
        if (counts != 0) Log.d("DMachPd", "messages=${counts and 0xffff} errorMarkers=${counts ushr 16}")
    }

    private external fun nativeDebugDiagnostics(): Int

    override suspend fun stopStream() = withContext(dispatcher) {
        runCatching { releaseStream() }.isSuccess
    }

    override fun commitPreset(names: Array<String>, sizes: IntArray, values: FloatArray, edit: Boolean) {
        check(nativeCommitPreset(names, sizes, values, edit)) { "Could not apply Pd message batch" }
    }

    private external fun nativeCommitPreset(
        names: Array<String>,
        sizes: IntArray,
        values: FloatArray,
        edit: Boolean
    ): Boolean

    override fun sendBang(receiver: String) {
        if (!initialized || patchHandle.get() == NOT_SET) return
        if (BuildConfig.DEBUG && receiver == "play") {
            nativeMarkPlay()
            if (StartupDiagnostics.enabled) StartupDiagnostics.markedPlay()
        }
        check(pdBase.sendBang(receiver) == 0) { "Pd bang failed for $receiver" }
    }

    override fun timing(phase: Int, page: Int): String =
        if (BuildConfig.DEBUG && initialized) nativeTiming(phase, page) else ""

    override fun callbackBenchmark(begin: Boolean): String? =
        if (BuildConfig.DEBUG && initialized) nativeCallbackBenchmark(begin) else null

    private external fun nativeCallbackBenchmark(begin: Boolean): String
    private external fun nativeTiming(phase: Int, page: Int): String
    private external fun nativeMarkPlay()

    override fun sendFloat(receiver: String, x: Float) {
        if (!initialized || patchHandle.get() == NOT_SET) return
        // Retry synchronously so an older value cannot overtake the next edit.
        if (pdBase.sendFloat(receiver, x) != 0 && initialized && patchHandle.get() != NOT_SET) {
            check(pdBase.sendFloat(receiver, x) == 0) { "Pd float failed for $receiver" }
        }
    }

    private external fun nativeSendAxis(channel: Int, parameter: Int, value: Float): Int

    override fun sendAxis(channel: Int, parameter: Int, value: Float) {
        if (!initialized || patchHandle.get() == NOT_SET) return
        val status = synchronized(PdBase::class.java) { nativeSendAxis(channel, parameter, value) }
        check(status == 0) { "Pd axis failed for $channel/$parameter" }
    }

    override fun sendList(receiver: String, vararg args: Any) {
        if (!initialized || patchHandle.get() == NOT_SET) return
        // Only Java uses staged lists. Native DSP startup uses its own atom.
        val status = synchronized(PdBase::class.java) { pdBase.sendList(receiver, *args) }
        check(status == 0) { "Pd list failed for $receiver" }
    }

    override suspend fun renderIsolated(
        file: File,
        batch: PresetBatch,
        steps: Int,
        bpm: Int,
        tails: Boolean,
        quality: ExportQuality
    ): RemoteWave = RenderService.request(context, file, batch, steps, bpm, tails, quality)

    override suspend fun renderPattern(
        file: File,
        totalSteps: Int,
        bpm: Int,
        tails: Boolean,
        quality: ExportQuality
    ): Long = render(
        file,
        if (tails) "dmach-export-play" else "play",
        "stop",
        totalSteps.takeIf { tails },
        quality == ExportQuality.STEMS
    ) { rate ->
        requireExportRate(quality, rate)
        patternFrames(totalSteps, bpm, rate)
    }

    @ExperimentalWaveFile
    override suspend fun saveWaveFile(
        outputFile: File,
        duration: Duration,
        startBang: String,
        stopBang: String
    ): Int {
        render(outputFile, startBang, stopBang) { rate ->
            val frames = (duration.toDouble(DurationUnit.SECONDS) * rate).roundToLong()
            require(frames in 1..((Int.MAX_VALUE - 44L) / 6))
            frames
        }
        return outputFile.length().toInt()
    }

    private suspend fun render(
        file: File,
        start: String,
        stop: String,
        tailSteps: Int? = null,
        stems: Boolean = false,
        length: (Int) -> Long
    ): Long = withContext(dispatcher) {
        check(kortholtHandle.get() == NOT_SET)
        setDefaultStreamValues()
        try {
            val offline = create(null, stems)
            val rate = nativeStreamRate(offline)
            check(rate in 8000..384000)
            val pattern = length(rate)
            val frames = pattern + if (tailSteps != null) 60L * rate else 0L
            require(frames in 1..((0xffffffffL - 36) / 6))
            if (tailSteps != null) {
                check(pdBase.sendFloat("dmach-export-steps", tailSteps.toFloat()) == 0) {
                    "Export step receiver unavailable"
                }
            }
            val job = coroutineContext.job
            val complete = nativeSaveWaveFile(offline, file.absolutePath, frames, start, stop) { !job.isActive }
            job.ensureActive()
            check(complete && file.length() == 44L + frames * 6) { "Incomplete WAV render" }
            pattern
        } finally {
            releaseStream()
        }
    }

    private fun setDefaultStreamValues() {
        runCatching {
            context.getSystemService<AudioManager>()?.let { am ->
                val sampleRate = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toInt()
                val framesPerBurst = am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toInt()
                if (sampleRate != null && framesPerBurst != null) {
                    nativeSetDefaultStreamValues(sampleRate, framesPerBurst)
                }
            }
        }
    }

    private fun getExclusiveCores() = runCatching { Process.getExclusiveCores() }.getOrDefault(intArrayOf())

    private external fun nativeCreateKortholt(live: Boolean): Long
    private external fun nativeOpenKortholt(
        handle: Long,
        cpuIds: IntArray?,
        errorFd: Int,
        stems: Boolean,
        patchRate: Int,
        foregroundReturn: Boolean
    ): Boolean
    private external fun nativeDeleteKortholt(kortholtHandle: Long): Boolean
    private external fun nativeSetDefaultStreamValues(sampleRate: Int, framesPerBurst: Int)
    private external fun nativeStreamRate(kortholtHandle: Long): Int
    private external fun nativeSaveWaveFile(
        kortholtHandle: Long,
        fileName: String,
        frames: Long,
        startBang: String,
        stopBang: String,
        cancellation: BooleanSupplier
    ): Boolean

    companion object {
        private const val NOT_SET = -1L

        // The native create signature differs from the original Kortholt build.
        private const val VERSION = "3.4.0-pd57o-patch-rate"
    }
}
