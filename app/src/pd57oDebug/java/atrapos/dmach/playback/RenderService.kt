package atrapos.dmach.playback

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import atrapos.dmach.BuildConfig
import atrapos.dmach.R
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.simno.kortholt.Kortholt

// Only the immutable control messages cross Binder. PCM stays in the app's WAV directory.
class RenderService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running: Job? = null
    private var client: Messenger? = null
    private val inbox = Messenger(
        Handler(Looper.getMainLooper()) { message ->
            val reply = message.replyTo
            if (message.what == CANCEL) {
                if (client == reply) running?.cancel()
            } else if (message.what == RENDER) {
                val data = message.data
                client = reply
                running?.cancel()
                val response = Message.obtain()
                var started = false
                val job = scope.launch {
                    started = true
                    var output: File? = null
                    var completed = false
                    try {
                        val result = engine.withLock {
                            try {
                                render(data) { output = it }
                            } finally {
                                // Only this process uses this extraction directory. Never clear the general cache.
                                File(cacheDir, "offline-pd").deleteRecursively()
                            }
                        }
                        ensureActive()
                        response.data = Bundle().apply {
                            putLong("frames", result.frames)
                            putBoolean("echo", result.echoPending)
                        }
                        completed = true
                    } catch (_: UnsupportedExportRate) {
                        response.data = Bundle().apply { putBoolean("unsupportedRate", true) }
                    } catch (_: Exception) {
                        // A missing frame count is a failed render.
                    }
                    try {
                        reply.send(response)
                    } catch (_: RemoteException) {
                        completed = false
                    } finally {
                        // The client may have disconnected before the writer closed or received no reply.
                        if (!completed) {
                            output?.let { file ->
                                if (data.getString("quality") == ExportQuality.STEMS.name) file.deleteStemFiles()
                                file.deleteUnclaimedExport()
                            }
                        }
                    }
                }
                running = job
                // A cancellation can arrive before the IO dispatcher starts the job.
                job.invokeOnCompletion {
                    if (!started) runCatching { reply.send(response) }
                }
            }
            true
        }
    )

    override fun onBind(intent: Intent): IBinder = inbox.binder

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun render(data: Bundle, onOutput: (File) -> Unit): RemoteWave {
        val timing = if (BuildConfig.EXPORT_DIAGNOSTICS) ExportTiming() else null
        check(android.app.Application.getProcessName() == "$packageName:wav")
        val name = checkNotNull(data.getString("file"))
        val file = File(File(filesDir, "wav"), name)
        check(file.name == name && file.extension == "wav" && file.isFile && file.length() == 0L)
        onOutput(file)
        val quality = ExportQuality.valueOf(checkNotNull(data.getString("quality")))
        val stems = quality == ExportQuality.STEMS
        val patch = if (stems) "dmach-stems.pd" else "dmach.pd"
        val player = Kortholt.player(applicationContext)
        (player as? PdInitializer)?.initializePd()
        check(NativeSequencer.registerEffects() && NativeSequencer.registerPerformance())
        timing?.mark("init")
        // A service process may be reused. Each request gets a new patch and its own DSP history.
        try {
            withContext(NonCancellable) {
                check(player.openPatch(R.raw.dmach, patch, extractZip = true))
            }
            timing?.mark("open")
            kotlin.coroutines.coroutineContext.ensureActive()
            (player as PresetSink).commitPreset(
                checkNotNull(data.getStringArray("names")),
                checkNotNull(data.getIntArray("sizes")),
                checkNotNull(data.getFloatArray("values")),
                edit = false
            )
            val tails = data.getBoolean("tails")
            timing?.mark("preset")
            val frames = (player as FrameWavePlayer).renderPattern(
                file,
                data.getInt("steps"),
                data.getInt("bpm"),
                tails,
                quality
            )
            timing?.mark("dspWrite")
            kotlin.coroutines.coroutineContext.ensureActive()
            return RemoteWave(frames, tails && NativeSequencer.modalEchoPending())
        } finally {
            withContext(NonCancellable) { check(player.closePatch()) }
            timing?.mark("close")
            timing?.report("service", file)
        }
    }

    companion object {
        private const val RENDER = 1
        private const val CANCEL = 2
        private val engine = Mutex()

        internal suspend fun request(
            context: Context,
            file: File,
            batch: PresetBatch,
            steps: Int,
            bpm: Int,
            tails: Boolean,
            quality: ExportQuality
        ): RemoteWave {
            val data = Bundle().apply {
                putString("file", file.name)
                putInt("steps", steps)
                putInt("bpm", bpm)
                putBoolean("tails", tails)
                putString("quality", quality.name)
                batch.commit(object : PresetSink {
                    override fun commitPreset(
                        names: Array<String>,
                        sizes: IntArray,
                        values: FloatArray,
                        edit: Boolean
                    ) {
                        check(!edit)
                        putStringArray("names", names)
                        putIntArray("sizes", sizes)
                        putFloatArray("values", values)
                    }
                })
            }
            val connected = CompletableDeferred<Messenger>()
            val result = CompletableDeferred<RemoteWave>()
            val reply = Messenger(
                Handler(Looper.getMainLooper()) { response ->
                    val frames = response.data.getLong("frames")
                    if (response.data.getBoolean("unsupportedRate")) {
                        result.completeExceptionally(UnsupportedExportRate())
                    } else if (frames > 0) {
                        result.complete(RemoteWave(frames, response.data.getBoolean("echo")))
                    } else {
                        result.completeExceptionally(IllegalStateException("Offline render failed"))
                    }
                    true
                }
            )
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    connected.complete(Messenger(binder))
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    val error = IllegalStateException("Offline renderer disconnected")
                    connected.completeExceptionally(error)
                    result.completeExceptionally(error)
                }

                override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
                override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
            }
            val intent = Intent(context, RenderService::class.java)
            check(context.bindService(intent, connection, Context.BIND_AUTO_CREATE))
            try {
                val remote = checkNotNull(withTimeoutOrNull(15000) { connected.await() }) {
                    "Offline renderer did not connect"
                }
                remote.send(
                    Message.obtain(null, RENDER).apply {
                        replyTo = reply
                        this.data = data
                    }
                )
                try {
                    return awaitRenderProgress(result, file)
                } finally {
                    if (!result.isCompleted) {
                        // Keep the binding until the writer closes, with a bound for a stalled service.
                        withContext(NonCancellable) {
                            runCatching {
                                remote.send(Message.obtain(null, CANCEL).apply { replyTo = reply })
                                withTimeoutOrNull(5000) { result.await() }
                            }
                        }
                    }
                }
            } finally {
                context.unbindService(connection)
            }
        }
    }
}
