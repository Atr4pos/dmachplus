package atrapos.dmach.machine.ui

import android.content.Context
import android.net.Uri
import android.os.FileObserver
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import atrapos.dmach.playback.LiveTakeStatus
import atrapos.dmach.playback.PcmLayout
import atrapos.dmach.playback.readPcmLayout
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.simno.kortholt.Kortholt

private const val MISSING_TAKE = "The cached LIVE recording is no longer available."
private const val INVALID_TAKE = "The cached LIVE recording is damaged or has an unsupported format."

private enum class SaveResult { SAVED, SOURCE_UNAVAILABLE, SOURCE_INVALID, DESTINATION_FAILED }

private fun sampleRate(hz: Int) = (hz / 1000.0).toString().removeSuffix(".0") + " kHz"

private fun interruptionReason(result: Int, layout: PcmLayout?): String? = when {
    result == LiveTakeStatus.BUFFER_FULL -> "Storage couldn't keep up with the recording."
    result > 0 && layout != null ->
        "The audio sample rate changed from ${sampleRate(layout.rate)} to ${sampleRate(result)}."
    result > 0 -> "The audio sample rate changed to ${sampleRate(result)}."
    else -> null
}

private fun RandomAccessFile.validateTake(partial: Boolean): PcmLayout {
    val pcm = readPcmLayout(liveTake = true)
    // A short write may leave extra bytes after the last complete PCM block.
    require(partial || pcm.dataOffset + pcm.dataBytes == length())
    return pcm
}

@HiltViewModel
internal class LiveRecorder @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val player: Kortholt.Player,
    private val savedState: SavedStateHandle
) : ViewModel() {
    var recording by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var take by mutableStateOf(savedState.get<String>("finishedTake")?.let { File(context.cacheDir, it) })
        private set
    var seconds by mutableLongStateOf(savedState.get<Long>("finishedSeconds") ?: 0L)
        private set
    var partial by mutableStateOf(savedState.get<Boolean>("partialTake") ?: false)
        private set
    var interruption by mutableStateOf(savedState.get<String>("takeInterruption"))
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var saveFailed by mutableStateOf(false)
        private set

    private var observer: FileObserver? = null
    private var closed = CompletableDeferred<Unit>()
    private var sourceCheck: Job? = null

    init {
        take?.let { checkSource(it) }
    }

    private fun checkSource(file: File) {
        busy = true
        sourceCheck = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { RandomAccessFile(file, "r").use { it.validateTake(partial) } }
            }
            result.onSuccess { seconds = it.dataBytes / it.blockAlign / it.rate }
                .onFailure { error = if (it is FileNotFoundException) MISSING_TAKE else INVALID_TAKE }
            sourceCheck = null
            busy = false
        }
    }

    @Suppress("DEPRECATION")
    fun start() {
        if (take != null) return
        val file = File(context.cacheDir, "DMach-Live-${System.currentTimeMillis()}.wav")
        val completion = CompletableDeferred<Unit>()
        closed = completion
        observer = object : FileObserver(context.cacheDir.absolutePath, FileObserver.CLOSE_WRITE) {
            override fun onEvent(event: Int, path: String?) {
                if (path == file.name) completion.complete(Unit)
            }
        }.also { it.startWatching() }
        take = file
        recording = true
        val bytes = file.absolutePath.toByteArray().map { it.toInt() and 255 }.toTypedArray()
        try {
            player.sendList("dmach-live-record", *bytes)
        } catch (_: RuntimeException) {
            failStart()
            return
        }
        viewModelScope.launch {
            withTimeoutOrNull(2000) { completion.await() }
            if (closed !== completion || !recording) return@launch
            val opened = withContext(Dispatchers.IO) { file.isFile }
            if (closed !== completion || !recording) return@launch
            if (!opened) {
                stop()
                return@launch
            }
            completion.await()
            if (closed === completion && recording) stop()
        }
    }

    private fun failStart() {
        observer?.stopWatching()
        observer = null
        closed.cancel()
        recording = false
        busy = false
        error = "Could not start the LIVE recording."
    }

    var retryStop by mutableStateOf(false)
        private set

    private fun requestStop(): Boolean = try {
        player.sendBang("dmach-live-record-stop")
        true
    } catch (_: RuntimeException) {
        false
    }

    fun stop() {
        if (retryStop) {
            if (!closed.isCompleted) requestStop()
            return
        }
        if (!recording) return
        recording = false
        busy = true
        val file = requireNotNull(take)
        val completion = closed
        val closedBeforeStop = completion.isCompleted
        viewModelScope.launch {
            // One waiter owns finalization, even when a rejected request races CLOSE_WRITE.
            val finished = withTimeoutOrNull(5000) {
                for (attempt in 1..3) {
                    if (completion.isCompleted || requestStop()) break
                    if (attempt < 3) withTimeoutOrNull(250) { completion.await() }
                }
                completion.await()
                true
            } ?: false
            if (!finished) {
                // Allow a slow open through the full stop deadline. A file that
                // exists can still finish writing and must keep its observer.
                val exists = withContext(Dispatchers.IO) { file.isFile }
                if (!exists && !completion.isCompleted) {
                    failStart()
                    return@launch
                }
                error = "Still waiting for the recording to close."
                retryStop = true
                busy = false
                completion.await()
                retryStop = false
                if (closed !== completion || take != file) return@launch
                busy = true
            }
            observer?.stopWatching()
            observer = null
            val (interrupted, reason, layout) = withContext(Dispatchers.IO) {
                val writer = player as? LiveTakeStatus
                val result = writer?.liveTakeResult(file.absolutePath) ?: LiveTakeStatus.COMPLETE
                val interrupted = closedBeforeStop || result != LiveTakeStatus.COMPLETE
                val layout = runCatching {
                    RandomAccessFile(file, "r").use { it.validateTake(interrupted) }
                }.getOrNull()
                Triple(interrupted, interruptionReason(result, layout), layout)
            }
            partial = interrupted
            interruption = reason
            savedState["takeInterruption"] = interruption
            savedState["partialTake"] = partial
            savedState["finishedTake"] = file.name
            if (layout == null) {
                error = "Could not finalize the recording."
            } else {
                seconds = layout.dataBytes / layout.blockAlign / layout.rate
                savedState["finishedSeconds"] = seconds
                error = null
            }
            busy = false
        }
    }

    fun save(uri: Uri?) {
        val file = take ?: return
        if (recording || error != null || (busy && sourceCheck == null)) return
        // A picker result can arrive during restoration. Opening the source
        // below also checks availability, so never lose a returned destination.
        sourceCheck?.cancel()
        sourceCheck = null
        if (uri == null) {
            checkSource(file)
            return
        }
        busy = true
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val source = runCatching { RandomAccessFile(file, "r") }.getOrNull()
                    ?: return@withContext SaveResult.SOURCE_UNAVAILABLE
                source.use { input ->
                    val layout = runCatching { input.validateTake(partial) }.getOrNull()
                        ?: return@withContext SaveResult.SOURCE_INVALID
                    val copied = runCatching {
                        input.seek(0)
                        var remaining = layout.dataOffset + layout.dataBytes
                        val buffer = ByteArray(64 * 1024)
                        require(uri != Uri.fromFile(file))
                        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { output ->
                            while (remaining > 0) {
                                val count = minOf(remaining, buffer.size.toLong()).toInt()
                                input.readFully(buffer, 0, count)
                                output.write(buffer, 0, count)
                                remaining -= count
                            }
                        }
                    }.isSuccess
                    if (copied) SaveResult.SAVED else SaveResult.DESTINATION_FAILED
                }
            }
            busy = false
            saveFailed = result == SaveResult.DESTINATION_FAILED
            when (result) {
                SaveResult.SAVED -> discard()
                SaveResult.DESTINATION_FAILED -> Unit
                SaveResult.SOURCE_UNAVAILABLE -> error = MISSING_TAKE
                SaveResult.SOURCE_INVALID -> error = INVALID_TAKE
            }
        }
    }

    fun pickerFailed() {
        saveFailed = true
    }

    fun discard() {
        if (busy || recording || retryStop) return
        closed.cancel()
        observer?.stopWatching()
        observer = null
        savedState.remove<String>("finishedTake")
        savedState.remove<Long>("finishedSeconds")
        savedState.remove<Boolean>("partialTake")
        savedState.remove<String>("takeInterruption")
        take?.delete()
        take = null
        partial = false
        interruption = null
        seconds = 0L
        error = null
        saveFailed = false
    }

    override fun onCleared() {
        try {
            if (observer != null && !closed.isCompleted) requestStop()
        } finally {
            observer?.stopWatching()
            observer = null
        }
    }
}

@Composable
internal fun LiveRecordingButton(recorder: LiveRecorder, modifier: Modifier = Modifier) {
    val face = if (recorder.recording) {
        var bright by remember { mutableStateOf(true) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(500L)
                bright = !bright
            }
        }
        if (bright) Color.Red else Color(0xff990000)
    } else {
        lerp(MaterialTheme.colorScheme.surfaceVariant, Color(0xFFD54C43), .35f)
    }
    Box(
        modifier.clip(MaterialTheme.shapes.small)
            .background(face)
            .semantics {
                contentDescription = "LIVE full mix recorder"
                stateDescription = when {
                    recorder.recording -> "Recording"
                    recorder.busy -> "Processing"
                    recorder.error != null -> "Recording error"
                    recorder.saveFailed -> "Save failed"
                    recorder.take != null -> "Awaiting save"
                    else -> "Idle"
                }
            }
            .clickable(
                role = Role.Button,
                enabled = recorder.recording || recorder.take == null,
                onClickLabel = when {
                    recorder.recording -> "Stop recording"
                    recorder.take == null -> "Start recording"
                    else -> null
                }
            ) {
                if (recorder.recording) recorder.stop() else recorder.start()
            },
        contentAlignment = Alignment.Center
    ) {
        Text("Rec", color = Color.White, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
internal fun LiveRecordingDialog(recorder: LiveRecorder) {
    val picker = rememberLauncherForActivityResult(CreateDocument("audio/wav"), recorder::save)
    val take = recorder.take ?: return
    if (recorder.recording) return
    MenuDialog(
        title = when {
            recorder.retryStop -> "Waiting for LIVE recording"
            recorder.partial -> "Recording interrupted"
            else -> "Save LIVE recording"
        },
        onDismiss = {},
        compact = true,
        dismissible = false
    ) {
        recorder.interruption?.let { Text(it) }
        Text(
            recorder.error ?: when {
                recorder.busy -> "Processing…"
                recorder.saveFailed -> "Save failed. Choose a destination to try again."
                recorder.partial && recorder.seconds == 0L -> "Recovered less than a second of audio."
                recorder.partial -> "Recovered ${recorder.seconds / 60}m ${recorder.seconds % 60}s of audio."
                else -> "${recorder.seconds / 60}m ${recorder.seconds % 60}s"
            }
        )
        if (recorder.retryStop) {
            MenuAction("Retry Stop", recorder::stop, Modifier.fillMaxWidth(), selected = true)
        } else if (!recorder.busy) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (recorder.error == null) {
                    MenuAction(if (recorder.partial) "Save partial recording…" else "Save as…", {
                        try {
                            picker.launch(take.name)
                        } catch (_: RuntimeException) {
                            recorder.pickerFailed()
                        }
                    }, Modifier.weight(1f), selected = true)
                }
                MenuAction("Discard", recorder::discard, Modifier.weight(1f))
            }
        }
    }
}
