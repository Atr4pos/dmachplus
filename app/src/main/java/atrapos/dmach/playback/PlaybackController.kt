package atrapos.dmach.playback

import android.app.Activity
import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import atrapos.dmach.BuildConfig
import atrapos.dmach.R
import atrapos.dmach.data.FocusEffect
import atrapos.dmach.data.Tempo
import atrapos.dmach.util.StartupDiagnostics
import atrapos.dmach.util.logError
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.simno.kortholt.Kortholt

internal interface PdInitializer {
    fun initializePd()
}

internal interface StreamErrorSource {
    suspend fun startStream(foregroundReturn: Boolean, errors: suspend (Int) -> Unit): Boolean
    fun timing(phase: Int, page: Int): String = "AAudio timing unavailable"
    fun callbackBenchmark(begin: Boolean): String? = null
}

// A Stop tap can arrive while the stream mutex is busy opening audio.
internal class PlayTarget(
    val attempt: StartupDiagnostics.PlayAttempt? = null
) {
    @Volatile
    var cancelled = false

    @Volatile
    var waiting = false

    @Volatile
    var serviceRejected = false
}

class PlaybackController(
    private val context: Context,
    private val kortholt: Kortholt.Player,
    private val pureData: PureData,
    private val waveExporter: WaveExporter,
    private val audioFocus: AudioFocus,
    private val teardownScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) : DefaultLifecycleObserver {

    // Final destruction retires the session immediately, even if an offline
    // render delays teardown. Configuration changes retain the same session.
    @Volatile
    private var session = Any()

    private class PlayRequest(
        val session: Any,
        val target: PlayTarget
    ) {
        val attempt get() = target.attempt
    }

    private val deferredStart = MutableStateFlow<PlayTarget?>(null)
    internal val deferredStarts = deferredStart.asStateFlow()

    // Transport, service and stream transitions are serialized by streamMutex.
    private var playRequest: PlayRequest? = null
    private var playSent = false
    private var serviceRequested = false
    private data class NotificationInfo(
        val title: String,
        val tempo: String
    )
    private var desiredInfo: NotificationInfo? = null
    private var submittedInfo: NotificationInfo? = null
    private var refreshJob: Job? = null
    private val refreshFailed = MutableStateFlow(false)
    internal val notificationFailed = refreshFailed.asStateFlow()

    @Volatile
    private var foreground = false
    private val patchOpen = AtomicBoolean(false)
    private enum class PresetStatus { LOADING, READY, FAILED }
    private val presetStatus = MutableStateFlow(PresetStatus.LOADING)
    private val failedPlay = MutableStateFlow<Any?>(null)
    internal val playbackFailures = failedPlay.asStateFlow()
    private val streamMutex = Mutex()
    private val activityOwner = AtomicReference<LifecycleOwner?>(null)
    private var streamRunning = false
    private var pausedStreamSession: Any? = null
    private var streamToken: Any? = null
    private var streamReleasePending = false
    private var finalReleasePending = false
    private val startFailed = MutableStateFlow(false)
    val audioStartFailed = startFailed.asStateFlow()

    internal fun consumePlaybackFailure(expected: Any? = null): Boolean {
        val failed = failedPlay.value ?: return false
        return (expected == null || failed === expected) && failedPlay.compareAndSet(failed, null)
    }

    internal fun audioTiming(phase: Int = -1, page: Int = -1): String =
        (kortholt as? StreamErrorSource)?.timing(phase, page) ?: "AAudio timing unavailable"

    internal fun callbackBenchmark(begin: Boolean): String? =
        (kortholt as? StreamErrorSource)?.callbackBenchmark(begin)

    @Volatile
    var bypassedEffects = 0
        private set

    suspend fun openPatch() = waveExporter.withIdleRenderer {
        StartupDiagnostics.event("patch.open.begin rendererLock.acquired")
        streamMutex.withLock {
            StartupDiagnostics.event("patch.streamLock.acquired")
            if (finalReleasePending) releaseResources()
            if (!patchOpen.get()) {
                presetStatus.value = PresetStatus.LOADING
                (kortholt as? PdInitializer)?.initializePd()
                StartupDiagnostics.event("patch.registerEffects.begin")
                check(NativeSequencer.registerEffects()) { "Could not register audio effects" }
                StartupDiagnostics.event("patch.registerPerformance.begin")
                check(NativeSequencer.registerPerformance()) { "Could not register synth and modulation" }
                StartupDiagnostics.event("patch.extractOpen.begin")
                withContext(NonCancellable) {
                    try {
                        check(kortholt.openPatch(R.raw.dmach, "dmach.pd", extractZip = true)) {
                            "Could not open the audio patch"
                        }
                        patchOpen.set(true)
                        if (bypassedEffects != 0) pureData.setEffectBypass(bypassedEffects)
                        StartupDiagnostics.event("patch.extractOpen.end")
                        pureData.invalidateSequence()
                    } catch (failure: Exception) {
                        // A failed open can still own a patch if extraction cleanup failed.
                        finalReleasePending = true
                        patchOpen.set(true)
                        try {
                            releaseResources()
                        } catch (cleanup: Exception) {
                            failure.addSuppressed(cleanup)
                        }
                        throw failure
                    }
                }
            }
        }
    }

    suspend fun resumeAudio() {
        StartupDiagnostics.once("audio.resume.waitPresetReady")
        check(presetStatus.first { it != PresetStatus.LOADING } == PresetStatus.READY) {
            "Audio preset unavailable"
        }
        StartupDiagnostics.once("audio.resume.presetReady")
        streamMutex.withLock { resumeReadyAudio() }
    }

    suspend fun retryAudio() {
        streamMutex.withLock {
            if (startFailed.value) resumeReadyAudio(retry = true)
        }
    }

    // Caller holds streamMutex. Never let a replacement owner resume the old Pd transport.
    private fun discardExpiredRequest() {
        val request = playRequest ?: return
        if (request.session === session) return
        request.attempt?.log("session.expired")
        playRequest = null
        val sent = playSent
        playSent = false
        try {
            if (sent) pureData.stopPlayback()
        } finally {
            stopService()
        }
    }

    private suspend fun resumeReadyAudio(retry: Boolean = false) {
        val attempt = playRequest?.attempt
        attempt?.log(
            "ready foreground=$foreground patch=${patchOpen.get()} preset=${presetStatus.value} " +
                "stream=$streamRunning failed=${startFailed.value} sent=$playSent"
        )
        if (!foreground || waveExporter.isExporting()) return
        // Full load, Compose and Activity resume can all wait for the same startup.
        if (startFailed.value && !retry) return
        discardExpiredRequest()
        if (!patchOpen.get() || presetStatus.value != PresetStatus.READY) return
        try {
            val request = playRequest
            if (request != null && request.session === session && !request.target.cancelled && !serviceRequested) {
                startService()
            }
            if (!streamRunning) startStream()
            // Recheck the target after a potentially blocking stream open.
            if (request == null || request.session !== session || request.target.cancelled) return
            if (foreground && !playSent) {
                StartupDiagnostics.traceBang(attempt) { pureData.startPlayback() }
                playSent = true
                if (request.target.waiting) {
                    request.target.waiting = false
                    deferredStart.value = request.target
                }
                attempt?.log("bang.return")
            }
        } catch (error: Exception) {
            rollbackPlayback(error)
            throw error
        }
    }

    suspend fun markPresetReady() = streamMutex.withLock {
        check(patchOpen.get()) { "Audio patch is closed" }
        presetStatus.value = PresetStatus.READY
        StartupDiagnostics.event("preset.ready")
    }

    suspend fun markPresetFailed() = streamMutex.withLock {
        presetStatus.value = PresetStatus.FAILED
        rollbackPlayback(IllegalStateException("Audio preset failed"))
    }

    internal class StreamStartException(
        cause: Exception
    ) : IllegalStateException("Could not start audio", cause)

    // Caller holds streamMutex. A failed open may have a live native callback.
    private suspend fun startStream() = withContext(NonCancellable) {
        try {
            if (streamReleasePending) stopStream()
            val source = kortholt as? StreamErrorSource
            repeat(2) { attempt ->
                StartupDiagnostics.event("audio.startStream.begin")
                val token = Any()
                val owner = session
                streamReleasePending = true
                try {
                    val opened = if (source == null) {
                        kortholt.startStream()
                    } else {
                        source.startStream(pausedStreamSession === owner) { disconnected ->
                            onStreamError(token, disconnected == 1)
                        }
                    }
                    check(opened) { "Could not start the audio stream" }
                    streamToken = token
                    pausedStreamSession = null
                    streamRunning = true
                    streamReleasePending = false
                    startFailed.value = false
                    StartupDiagnostics.event("audio.startStream.end")
                    return@withContext
                } catch (error: Exception) {
                    try {
                        stopStream()
                    } catch (cleanup: Exception) {
                        error.addSuppressed(cleanup)
                        throw error
                    }
                    if (error is CancellationException || attempt == 1 || owner !== session || !foreground) throw error
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            startFailed.value = true
            throw StreamStartException(error)
        }
    }

    // The current stream belongs to the current session, even when a replacement
    // Activity adopted it before queued teardown. Expire transport separately.
    private suspend fun onStreamError(token: Any, disconnected: Boolean) {
        streamMutex.withLock {
            if (streamToken !== token) return@withLock
            try {
                discardExpiredRequest()
                stopStream()
                if (!foreground || waveExporter.isExporting()) return@withLock
                check(disconnected) { "Audio stream failed" }
                resumeReadyAudio()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                startFailed.value = true
                rollbackPlayback(error)
                logError("PlaybackController", "Audio stream recovery failed", error)
            }
        }
    }

    suspend fun stopAudioForExport() = streamMutex.withLock {
        check(patchOpen.get()) { "Audio patch is closed" }
        stopStream()
        if (BuildConfig.EXPORT_DIAGNOSTICS) {
            val modalBypassed = bypassedEffects and FocusEffect.MODAL.bypassBit != 0
            val controls = pureData.exportControlSummary()
            Logger.getLogger("DMachExport").info("export.controls modalBypassed=$modalBypassed $controls")
        }
    }

    // Caller holds streamMutex.
    private suspend fun stopStream() {
        if (streamRunning || streamReleasePending) {
            streamToken = null
            streamRunning = false
            streamReleasePending = true
            withContext(NonCancellable) {
                check(kortholt.stopStream()) { "Could not close the audio stream" }
                streamReleasePending = false
            }
        }
    }

    internal suspend fun startPlayback(target: PlayTarget = PlayTarget()) {
        val request = PlayRequest(session, target)
        val attempt = target.attempt
        attempt?.log("stream.wait")
        try {
            streamMutex.withLock {
                if (request.session !== session) {
                    attempt?.log("session.expired")
                    return
                }
                discardExpiredRequest()
                if (target.cancelled) return
                if (playRequest != null) {
                    attempt?.log("existing request=${playRequest?.attempt?.id}")
                    return
                }
                check(!startFailed.value) { "Audio restart required" }
                check(presetStatus.value != PresetStatus.FAILED) { "Audio preset unavailable" }
                failedPlay.value = null
                playRequest = request
                if (foreground) startService()
                // Preset loading calls resumeAudio after marking the preset ready.
                // A pending Play must leave Stop free to cancel it during startup.
                resumeReadyAudio()
                target.waiting = !playSent
            }
        } catch (error: Exception) {
            withContext(NonCancellable) {
                streamMutex.withLock {
                    if (playRequest === request) rollbackPlayback(error)
                }
            }
            throw error
        }
    }

    private suspend fun rollbackPlayback(error: Exception) {
        playRequest?.attempt?.log("rollback ${error.javaClass.simpleName}")
        val sent = playSent
        playRequest?.takeIf { it.session === session }?.let { failedPlay.value = it }
        playRequest = null
        playSent = false
        withContext(NonCancellable) {
            try {
                if (sent) pureData.stopPlayback()
            } catch (cleanupError: Exception) {
                error.addSuppressed(cleanupError)
            }
            try {
                if (streamRunning) stopStream()
            } catch (cleanupError: Exception) {
                error.addSuppressed(cleanupError)
            }
            try {
                stopService()
            } catch (cleanupError: Exception) {
                error.addSuppressed(cleanupError)
            }
        }
    }

    internal class StopRejected(
        cause: Exception
    ) : IllegalStateException("Could not stop playback", cause)

    suspend fun stopPlayback() {
        val cleanupFailure = streamMutex.withLock {
            playRequest?.attempt?.log("stop sent=$playSent")
            playRequest = null
            playSent = false
            try {
                stopService()
                null
            } catch (error: Exception) {
                error
            }
        }
        waveExporter.withIdleRenderer {
            streamMutex.withLock {
                // Keep DSP running so note releases and effect tails can finish.
                if (playRequest == null) {
                    try {
                        pureData.stopPlayback()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        throw StopRejected(error).also { failure -> cleanupFailure?.let(failure::addSuppressed) }
                    }
                }
            }
        }
        cleanupFailure?.let { throw it }
    }

    internal class PanicRestartException(
        cause: Exception
    ) : IllegalStateException("Audio restart failed", cause)

    suspend fun panic() = waveExporter.withIdleRenderer {
        streamMutex.withLock {
            val resume = streamRunning
            stopStream()
            try {
                kortholt.sendBang("dmach-fx")
            } finally {
                if (resume) {
                    try {
                        startStream()
                    } catch (error: Exception) {
                        rollbackPlayback(error)
                        if (error is CancellationException) throw error
                        throw PanicRestartException(error)
                    }
                }
            }
        }
    }

    suspend fun cutEffects() = waveExporter.withIdleRenderer {
        streamMutex.withLock {
            pureData.cutEffects()
        }
    }

    suspend fun setEffectBypass(effect: FocusEffect, bypass: Boolean): Int = waveExporter.withIdleRenderer {
        streamMutex.withLock {
            val mask = if (bypass) bypassedEffects or effect.bypassBit else bypassedEffects and effect.bypassBit.inv()
            if (patchOpen.get()) {
                try {
                    pureData.setEffectBypass(mask)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IllegalStateException) {
                    pureData.setEffectBypass(mask)
                }
            }
            bypassedEffects = mask
            mask
        }
    }

    suspend fun updateInfo(title: String, tempo: Tempo) = streamMutex.withLock {
        val info = NotificationInfo(title, "${tempo.value} BPM")
        if (info != desiredInfo) {
            clearRefresh()
            desiredInfo = info
        }
        refreshIfNeeded()
    }

    internal suspend fun retryNotification() = streamMutex.withLock {
        if (refreshFailed.value && canRefresh()) refreshFailed.value = !submitRefresh()
    }

    private fun canRefresh() = foreground && serviceRequested && playRequest?.session === session

    // Refreshes are independent of starting the service and applying the audio batch.
    private fun refreshIfNeeded() {
        if (!canRefresh() || desiredInfo == submittedInfo || refreshJob != null || refreshFailed.value) return
        if (submitRefresh()) return
        refreshJob = teardownScope.launch {
            delay(250L)
            streamMutex.withLock {
                if (refreshJob !== coroutineContext[Job]) return@withLock
                refreshJob = null
                if (canRefresh()) refreshFailed.value = !submitRefresh()
            }
        }
    }

    private fun submitRefresh(): Boolean = try {
        submitInfo()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private fun clearRefresh() {
        refreshJob?.cancel()
        refreshJob = null
        refreshFailed.value = false
    }

    override fun onPause(owner: LifecycleOwner) {
        if (activityOwner.get() !== owner) return
        val pausedSession = session
        foreground = false
        setLifecyclePaused(true)
        lifecycleAudioChange {
            streamMutex.withLock {
                if (!foreground) {
                    try {
                        stopService()
                    } finally {
                        // Only an actual lifecycle close needs extra headroom on return.
                        if (streamRunning) pausedStreamSession = pausedSession
                        stopStream()
                    }
                }
            }
        }
    }

    override fun onCreate(owner: LifecycleOwner) {
        foreground = false
        activityOwner.set(owner)
    }

    private fun setLifecyclePaused(paused: Boolean) {
        if (!patchOpen.get()) return
        try {
            pureData.pauseForLifecycle(paused)
        } catch (error: RuntimeException) {
            logError("PlaybackController", "Could not update audio lifecycle", error)
        }
    }

    override fun onResume(owner: LifecycleOwner) {
        if (activityOwner.get() !== owner) return
        // Restore programmed notes before any startup path can reopen the stream.
        setLifecyclePaused(false)
        foreground = true
        lifecycleAudioChange {
            streamMutex.withLock {
                resumeReadyAudio()
                refreshIfNeeded()
            }
        }
    }

    private fun lifecycleAudioChange(action: suspend () -> Unit) {
        teardownScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                logError("PlaybackController", "Audio lifecycle transition failed", error)
            }
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        if (activityOwner.get() !== owner) return
        foreground = false
        if (owner is Activity && owner.isChangingConfigurations) {
            activityOwner.compareAndSet(owner, null)
            return
        }
        session = Any()
        // Lifecycle callbacks run on the main thread. Release this owner's focus
        // before a replacement can request it while native teardown is queued.
        try {
            audioFocus.abandonAudioFocus()
        } catch (error: RuntimeException) {
            logError("PlaybackController", "Could not release audio focus", error)
        }
        // Do not block the main thread waiting for an offline render. This scope
        // belongs to the singleton controller and survives Activity destruction.
        teardownScope.launch {
            try {
                waveExporter.withIdleRenderer {
                    streamMutex.withLock {
                        // A replacement Activity may have taken ownership while
                        // this teardown was waiting for the renderer.
                        if (activityOwner.get() !== owner) return@withLock
                        try {
                            releaseResources()
                        } finally {
                            activityOwner.compareAndSet(owner, null)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                logError("PlaybackController", "Audio teardown failed", error)
            }
        }
    }

    // Caller holds the renderer and stream locks. Never close a patch while
    // a callback can access it. Retain unresolved ownership for the next open.
    private suspend fun releaseResources() = withContext(NonCancellable) {
        pausedStreamSession = null
        playRequest?.attempt?.log("session.release")
        playRequest = null
        playSent = false
        presetStatus.value = PresetStatus.LOADING
        failedPlay.value = null
        startFailed.value = false
        var failure: Exception? = null
        suspend fun attempt(action: suspend () -> Unit) {
            try {
                action()
            } catch (error: Exception) {
                failure?.addSuppressed(error) ?: run { failure = error }
            }
        }
        attempt { stopService() }
        attempt { pureData.stopPlayback() }
        attempt { pureData.suspendSynth(true) }
        attempt { stopStream() }
        if (!streamReleasePending && patchOpen.get()) {
            attempt {
                check(kortholt.closePatch()) { "Could not close audio patch" }
                patchOpen.set(false)
            }
        }
        finalReleasePending = serviceRequested || streamReleasePending || patchOpen.get()
        failure?.let { throw it }
        Unit
    }

    private fun startService() {
        serviceRequested = true
        submittedInfo = null
        playRequest?.attempt?.log("service.begin")
        try {
            val accepted = submitInfo()
            playRequest?.attempt?.log("service accepted=$accepted")
            check(accepted) { "Playback service unavailable" }
        } catch (error: Exception) {
            playRequest?.target?.serviceRejected = true
            throw error
        }
    }

    private fun submitInfo(): Boolean {
        val info = desiredInfo
        val intent = PlaybackService.intent(context, info?.title, info?.tempo)
        if (context.startForegroundService(intent) == null) return false
        submittedInfo = info
        return true
    }

    private fun stopService() {
        if (serviceRequested) {
            clearRefresh()
            submittedInfo = null
            context.stopService(PlaybackService.intent(context))
            serviceRequested = false
        }
    }
}
