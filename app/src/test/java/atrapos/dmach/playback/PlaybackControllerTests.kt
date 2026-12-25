package atrapos.dmach.playback

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.lifecycle.LifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import atrapos.dmach.data.Tempo
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import net.simno.kortholt.Kortholt
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.whenever
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.P])
class PlaybackControllerTests {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val kortholt = mock(Kortholt.Player::class.java)
    private val pureData = mock(PureData::class.java)
    private val exporter = WaveExporter(context, kortholt)
    private val audioFocus = mock(AudioFocus::class.java)

    private fun acceptingService() = mock(Context::class.java).also {
        whenever(it.startForegroundService(any())).thenReturn(ComponentName(context, PlaybackService::class.java))
    }

    @Test
    fun failedPlayDeliveryAllowsIdenticalRequestToRetry(): Unit = runBlocking {
        whenever(kortholt.startStream()).thenReturn(true)
        whenever(kortholt.stopStream()).thenReturn(true)
        org.mockito.Mockito.doThrow(IllegalStateException("missing play")).doNothing()
            .`when`(kortholt).sendBang("play")
        val controller = PlaybackController(context, kortholt, PureData(kortholt), exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        ReflectionHelpers.getField<AtomicBoolean>(controller, "patchOpen").set(true)
        controller.markPresetReady()
        controller.onCreate(owner)
        controller.onResume(owner)
        val failure = runCatching { controller.startPlayback() }.exceptionOrNull()
        assertThat(failure?.message).isEqualTo("missing play")
        assertThat(controller.consumePlaybackFailure()).isTrue()
        controller.startPlayback()
        verify(kortholt, times(2)).sendBang("play")
        controller.stopPlayback()
    }

    @Test
    fun activityRestoresLifecycleBeforeReopeningEvenWithoutMachineResume(): Unit = runBlocking {
        var paused = false
        var starts = 0
        whenever(pureData.pauseForLifecycle(any())).thenAnswer { paused = it.getArgument(0) }
        whenever(kortholt.startStream()).thenAnswer {
            assertThat(paused).isFalse()
            starts++
            true
        }
        whenever(kortholt.stopStream()).thenReturn(true)
        val controller = PlaybackController(context, kortholt, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        ReflectionHelpers.getField<AtomicBoolean>(controller, "patchOpen").set(true)
        controller.markPresetReady()
        controller.onCreate(owner)
        controller.onResume(owner)
        yield()
        controller.onPause(owner)
        assertThat(paused).isTrue()
        yield()
        controller.onResume(owner)
        yield()
        assertThat(starts).isEqualTo(2)
        controller.onPause(owner)
        controller.onResume(owner)
        assertThat(paused).isFalse()
        verify(pureData, never()).suspendSynth(false)
    }

    @Test
    fun repeatedHomeReturnsKeepTheOriginalPlayRequest(): Unit = runBlocking {
        val services = mock(Context::class.java)
        whenever(services.startForegroundService(any())).thenReturn(ComponentName(context, PlaybackService::class.java))
        val returns = mutableListOf<Boolean>()
        val player = object : Kortholt.Player by kortholt, StreamErrorSource {
            override suspend fun startStream(foregroundReturn: Boolean, errors: suspend (Int) -> Unit): Boolean {
                returns.add(foregroundReturn)
                return true
            }
        }
        whenever(kortholt.stopStream()).thenReturn(true)
        val controller = PlaybackController(services, player, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        ReflectionHelpers.getField<AtomicBoolean>(controller, "patchOpen").set(true)
        controller.markPresetReady()
        controller.onCreate(owner)
        controller.onResume(owner)
        yield()
        controller.startPlayback()

        repeat(3) {
            controller.onPause(owner)
            yield()
            controller.onResume(owner)
            yield()
            // Return before the queued pause can shut down the stream.
            controller.onPause(owner)
            controller.onResume(owner)
            yield()
        }

        assertThat(returns).containsExactly(false, true, true, true).inOrder()
        verify(kortholt, times(3)).stopStream()
        verify(services, times(4)).startForegroundService(any())
        verify(pureData).startPlayback()
        verify(pureData, never()).stopPlayback()
        verify(audioFocus, never()).abandonAudioFocus()
        assertThat(controller.consumePlaybackFailure()).isFalse()
    }

    @Test
    fun disconnectedStreamCannotRestartAfterReplacementOrPause(): Unit = runBlocking {
        whenever(kortholt.stopStream()).thenReturn(true)
        val callbacks = mutableListOf<suspend (Int) -> Unit>()
        val player = object : Kortholt.Player by kortholt, StreamErrorSource {
            override suspend fun startStream(foregroundReturn: Boolean, errors: suspend (Int) -> Unit): Boolean {
                assertThat(foregroundReturn).isFalse()
                callbacks.add(errors)
                return true
            }
        }
        val controller = PlaybackController(context, player, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        ReflectionHelpers.getField<AtomicBoolean>(controller, "patchOpen").set(true)
        controller.markPresetReady()
        controller.onCreate(owner)
        controller.onResume(owner)
        yield()
        callbacks.single()(1)
        yield()
        assertThat(callbacks).hasSize(2)
        callbacks.first()(1)
        yield()
        verify(kortholt).stopStream()
        controller.onPause(owner)
        yield()
        callbacks.last()(1)
        yield()
        assertThat(callbacks).hasSize(2)
        verify(kortholt, times(2)).stopStream()
    }

    @Test
    fun failedDisconnectRestartRetriesAfterCleanup(): Unit = runBlocking {
        whenever(kortholt.stopStream()).thenReturn(true)
        val callbacks = mutableListOf<suspend (Int) -> Unit>()
        val player = object : Kortholt.Player by kortholt, StreamErrorSource {
            override suspend fun startStream(foregroundReturn: Boolean, errors: suspend (Int) -> Unit): Boolean {
                callbacks.add(errors)
                return callbacks.size != 2
            }
        }
        val controller = PlaybackController(context, player, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        ReflectionHelpers.getField<AtomicBoolean>(controller, "patchOpen").set(true)
        controller.markPresetReady()
        controller.onCreate(owner)
        controller.onResume(owner)
        yield()
        callbacks.single()(1)
        yield()
        assertThat(callbacks).hasSize(3)
        callbacks[1](1)
        yield()
        verify(kortholt, times(2)).stopStream()
    }

    @Test
    fun failedStartRetriesOnceThenWaitsForExplicitRetry(): Unit = runBlocking {
        whenever(kortholt.startStream()).thenReturn(false, false, true)
        whenever(kortholt.stopStream()).thenReturn(true)
        val controller = PlaybackController(context, kortholt, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        ReflectionHelpers.getField<AtomicBoolean>(controller, "patchOpen").set(true)
        controller.markPresetReady()
        controller.onCreate(owner)
        controller.onResume(owner)
        yield()
        verify(kortholt, times(2)).startStream()
        verify(kortholt, times(2)).stopStream()
        assertThat(controller.audioStartFailed.value).isTrue()
        controller.resumeAudio()
        verify(kortholt, times(2)).startStream()
        controller.retryAudio()
        verify(kortholt, times(3)).startStream()
        assertThat(controller.audioStartFailed.value).isFalse()
    }

    @Test
    fun uncertainStreamOwnershipBlocksRetryAndPatchReleaseUntilStopped(): Unit = runBlocking {
        whenever(kortholt.startStream()).thenReturn(false)
        whenever(kortholt.stopStream()).thenReturn(false, false, true)
        whenever(kortholt.closePatch()).thenReturn(true)
        val controller = PlaybackController(context, kortholt, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        val patch = ReflectionHelpers.getField<AtomicBoolean>(controller, "patchOpen")
        patch.set(true)
        controller.markPresetReady()
        controller.onCreate(owner)
        controller.onResume(owner)
        yield()
        assertThat(controller.audioStartFailed.value).isTrue()
        verify(kortholt).startStream()
        controller.onDestroy(owner)
        yield()
        verify(kortholt, never()).closePatch()
        assertThat(patch.get()).isTrue()

        val replacement = mock(LifecycleOwner::class.java)
        controller.onCreate(replacement)
        controller.onDestroy(replacement)
        yield()
        verify(kortholt, times(3)).stopStream()
        verify(kortholt).closePatch()
        assertThat(patch.get()).isFalse()
    }

    @Test
    fun serviceFailureStillAttemptsPdStopAndDistinguishesRejection(): Unit = runBlocking {
        val services = mock(Context::class.java)
        val failure = IllegalStateException("service")
        whenever(services.stopService(any())).thenThrow(failure)
        val controller = PlaybackController(services, kortholt, pureData, exporter, audioFocus, this)
        ReflectionHelpers.setField(controller, "serviceRequested", true)
        assertThat(runCatching { controller.stopPlayback() }.exceptionOrNull()).isSameInstanceAs(failure)
        org.mockito.Mockito.doThrow(IllegalStateException("Pd")).`when`(pureData).stopPlayback()
        val rejection = runCatching { controller.stopPlayback() }.exceptionOrNull()
        assertThat(rejection).isInstanceOf(PlaybackController.StopRejected::class.java)
        verify(pureData, times(2)).stopPlayback()
    }

    @Test
    fun teardownContinuesPastServiceAndPdFailuresAndRetainsFailedPatchClose(): Unit = runBlocking {
        val serviceContext = acceptingService()
        whenever(serviceContext.stopService(any())).thenThrow(IllegalStateException("service"))
        org.mockito.Mockito.doThrow(IllegalStateException("Pd")).`when`(pureData).stopPlayback()
        whenever(kortholt.startStream()).thenReturn(true)
        whenever(kortholt.stopStream()).thenReturn(true)
        whenever(kortholt.closePatch()).thenReturn(false)
        val controller = PlaybackController(serviceContext, kortholt, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        val patch = ReflectionHelpers.getField<AtomicBoolean>(controller, "patchOpen")
        patch.set(true)
        controller.markPresetReady()
        controller.onCreate(owner)
        controller.onResume(owner)
        controller.startPlayback()
        controller.onDestroy(owner)
        yield()
        verify(pureData).stopPlayback()
        verify(pureData).suspendSynth(true)
        verify(kortholt).stopStream()
        verify(kortholt).closePatch()
        assertThat(patch.get()).isTrue()
    }

    @Test
    fun failedPresetReleasesWaitingResumeAndAllowsAnotherLoad(): Unit = runBlocking {
        val controller = PlaybackController(context, kortholt, pureData, exporter, audioFocus, this)
        val finished = CompletableDeferred<Throwable?>()
        launch(start = CoroutineStart.UNDISPATCHED) {
            finished.complete(runCatching { controller.resumeAudio() }.exceptionOrNull())
        }
        assertThat(finished.isCompleted).isFalse()
        controller.markPresetFailed()
        assertThat(withTimeout(5000) { finished.await() }).isInstanceOf(IllegalStateException::class.java)
        ReflectionHelpers.getField<AtomicBoolean>(controller, "patchOpen").set(true)
        controller.markPresetReady()
        withTimeout(5000) { controller.resumeAudio() }
    }

    @Test
    fun adoptedStreamRecoversNewPlayAndTerminalFailureRetiresOnlyThatRequest(): Unit = runBlocking {
        whenever(kortholt.stopStream()).thenReturn(true)
        val callbacks = mutableListOf<suspend (Int) -> Unit>()
        val player = object : Kortholt.Player by kortholt, StreamErrorSource {
            override suspend fun startStream(foregroundReturn: Boolean, errors: suspend (Int) -> Unit): Boolean {
                callbacks.add(errors)
                return true
            }
        }
        val services = acceptingService()
        val controller = PlaybackController(services, player, pureData, exporter, audioFocus, this)
        val original = mock(LifecycleOwner::class.java)
        val replacement = mock(LifecycleOwner::class.java)
        ReflectionHelpers.getField<AtomicBoolean>(controller, "patchOpen").set(true)
        controller.markPresetReady()
        controller.onCreate(original)
        controller.onResume(original)
        controller.startPlayback()
        controller.onPause(original)
        controller.onDestroy(original)
        controller.onCreate(replacement)
        controller.onResume(replacement)
        yield()
        verify(pureData).stopPlayback()
        controller.startPlayback()
        callbacks.single()(1)
        assertThat(callbacks).hasSize(2)
        assertThat(controller.playbackFailures.value).isNull()
        verify(pureData, times(2)).startPlayback()
        callbacks.last()(-1) // unexpected EOF on the error socket
        val failed = checkNotNull(controller.playbackFailures.value)
        assertThat(controller.audioStartFailed.value).isTrue()
        verify(pureData, times(2)).stopPlayback()
        verify(services, times(2)).stopService(any())
        controller.retryAudio()
        controller.startPlayback()
        callbacks.first()(0)
        assertThat(controller.consumePlaybackFailure(failed)).isFalse()
        verify(pureData, times(3)).startPlayback()
        verify(pureData, times(2)).stopPlayback()
    }

    @Test
    fun resumeWaitsForPresetWithoutBlockingStopPlayback() = runBlocking {
        val controller = PlaybackController(context, kortholt, pureData, exporter, audioFocus, this)
        val resume = launch(start = CoroutineStart.UNDISPATCHED) { controller.resumeAudio() }
        try {
            assertThat(resume.isActive).isTrue()
            withTimeout(5000) { controller.stopPlayback() }
            verify(pureData).stopPlayback()
            verifyNoInteractions(kortholt)
        } finally {
            resume.cancelAndJoin()
        }
    }

    @Test
    fun cutWaitsForOfflineRendererAndDoesNotStartAnInactiveStream() = runBlocking {
        val controller = PlaybackController(context, kortholt, pureData, exporter, audioFocus, this)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val render = launch {
            exporter.withIdleRenderer {
                entered.complete(Unit)
                release.await()
            }
        }
        withTimeout(5000) { entered.await() }
        val cut = launch(start = CoroutineStart.UNDISPATCHED) { controller.cutEffects() }
        try {
            verifyNoInteractions(pureData, kortholt)
        } finally {
            release.complete(Unit)
        }
        withTimeout(5000) { joinAll(render, cut) }
        verify(pureData).cutEffects()
        verifyNoInteractions(kortholt)
    }

    @Test
    fun unchangedPlaybackInfoSkipsOnlySuccessfulServiceRequests(): Unit = runBlocking {
        val services = mock(Context::class.java)
        val accepted = ComponentName(context, PlaybackService::class.java)
        val failure = IllegalStateException("Refresh failed")
        whenever(services.startForegroundService(any())).thenReturn(accepted).thenThrow(failure).thenReturn(accepted)
        val controller = PlaybackController(services, kortholt, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        controller.onCreate(owner)
        controller.onResume(owner)
        controller.updateInfo("First", Tempo(120))
        controller.startPlayback()
        controller.updateInfo("First", Tempo(120))
        verify(services).startForegroundService(any())
        controller.updateInfo("First", Tempo(121))
        val pending = coroutineContext.job.children.toList()
        withTimeout(5000) { pending.joinAll() }
        verify(services, times(3)).startForegroundService(any())
        assertThat(controller.notificationFailed.value).isFalse()
        controller.updateInfo("First", Tempo(121))
        controller.updateInfo("First", Tempo(121))
        controller.updateInfo("Second", Tempo(121))
        verify(services, times(4)).startForegroundService(any())
        controller.stopPlayback()
        controller.startPlayback()
        verify(services, times(5)).startForegroundService(any())
    }

    @Test
    fun persistentRefreshFailureKeepsPlaybackAndAllowsMetadataOnlyRetry(): Unit = runBlocking {
        val services = mock(Context::class.java)
        val accepted = ComponentName(context, PlaybackService::class.java)
        whenever(services.startForegroundService(any()))
            .thenReturn(accepted)
            .thenThrow(IllegalStateException("Refresh failed"))
            .thenReturn(null)
            .thenReturn(accepted)
        val controller = PlaybackController(services, kortholt, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        controller.onCreate(owner)
        controller.onResume(owner)
        controller.updateInfo("First", Tempo(123))
        controller.startPlayback()
        controller.updateInfo("Renamed", Tempo(137))
        controller.updateInfo("Renamed", Tempo(137))
        val pending = coroutineContext.job.children.toList()
        withTimeout(5000) { pending.joinAll() }
        assertThat(controller.notificationFailed.value).isTrue()
        assertThat(controller.consumePlaybackFailure()).isFalse()
        controller.retryNotification()
        controller.retryNotification()
        assertThat(controller.notificationFailed.value).isFalse()
        verify(services, never()).stopService(any())
        val submissions = argumentCaptor<Intent>()
        verify(services, times(4)).startForegroundService(submissions.capture())
        assertThat(submissions.lastValue.getStringExtra("TITLE")).isEqualTo("Renamed")
        assertThat(submissions.lastValue.getStringExtra("TEMPO")).isEqualTo("137 BPM")
        controller.stopPlayback()
    }

    @Test
    fun revertingMetadataCancelsRetryAndRetainsLastSuccessfulSubmission(): Unit = runBlocking {
        val services = mock(Context::class.java)
        val accepted = ComponentName(context, PlaybackService::class.java)
        whenever(services.startForegroundService(any())).thenReturn(accepted).thenReturn(null).thenReturn(accepted)
        val controller = PlaybackController(services, kortholt, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        controller.onCreate(owner)
        controller.onResume(owner)
        controller.updateInfo("First", Tempo(123))
        controller.startPlayback()
        controller.updateInfo("Renamed", Tempo(137))
        controller.updateInfo("First", Tempo(123))
        val pending = coroutineContext.job.children.toList()
        withTimeout(5000) { pending.joinAll() }
        verify(services, times(2)).startForegroundService(any())
        assertThat(controller.notificationFailed.value).isFalse()
        controller.stopPlayback()
    }

    @Test
    fun cancellationDuringStreamOpenPreventsLateBang(): Unit = runBlocking {
        val target = PlayTarget()
        val controller = PlaybackController(acceptingService(), kortholt, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        controller.onCreate(owner)
        controller.onResume(owner)
        controller.startPlayback(target)
        assertThat(target.waiting).isTrue()
        whenever(kortholt.startStream()).thenAnswer {
            target.cancelled = true
            true
        }
        ReflectionHelpers.getField<AtomicBoolean>(controller, "patchOpen").set(true)
        controller.markPresetReady()
        controller.resumeAudio()
        controller.stopPlayback()
        verify(pureData, never()).startPlayback()
        assertThat(controller.deferredStarts.value).isNull()
    }

    @Test
    fun deferredPlayReportsOnlyAfterBang(): Unit = runBlocking {
        whenever(kortholt.startStream()).thenReturn(true)
        val controller = PlaybackController(acceptingService(), kortholt, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        controller.onCreate(owner)
        controller.onResume(owner)
        val target = PlayTarget()
        controller.startPlayback(target)
        assertThat(target.waiting).isTrue()
        verify(pureData, never()).startPlayback()
        ReflectionHelpers.getField<AtomicBoolean>(controller, "patchOpen").set(true)
        controller.markPresetReady()
        controller.resumeAudio()
        controller.resumeAudio()
        verify(pureData).startPlayback()
        assertThat(controller.deferredStarts.value).isSameInstanceAs(target)
        assertThat(target.waiting).isFalse()
    }

    @Test
    fun rejectedServiceDoesNotStartPdAndNextPlayCanRetry(): Unit = runBlocking {
        val services = mock(Context::class.java)
        whenever(services.startForegroundService(any()))
            .thenReturn(null)
            .thenReturn(ComponentName(context, PlaybackService::class.java))
        val controller = PlaybackController(services, kortholt, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        controller.onCreate(owner)
        controller.onResume(owner)
        val rejected = PlayTarget()
        val failure = runCatching { controller.startPlayback(rejected) }.exceptionOrNull()
        assertThat(failure?.message).isEqualTo("Playback service unavailable")
        assertThat(rejected.serviceRejected).isTrue()
        assertThat(controller.consumePlaybackFailure()).isTrue()
        assertThat(controller.notificationFailed.value).isFalse()
        whenever(kortholt.startStream()).thenReturn(true)
        ReflectionHelpers.getField<AtomicBoolean>(controller, "patchOpen").set(true)
        controller.markPresetReady()
        controller.resumeAudio()
        verify(pureData, never()).startPlayback()
        controller.startPlayback()
        verify(pureData).startPlayback()
        verify(services, times(2)).startForegroundService(any())
    }

    @Test
    fun failedServiceStartupCanBeRetried(): Unit = runBlocking {
        val serviceContext = mock(Context::class.java)
        val failure = IllegalStateException("Service unavailable")
        whenever(serviceContext.startForegroundService(any())).thenThrow(failure)
        val controller = PlaybackController(serviceContext, kortholt, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        controller.onCreate(owner)
        controller.onResume(owner)

        repeat(2) {
            val result = runCatching { controller.startPlayback() }
            assertThat(result.exceptionOrNull()).isSameInstanceAs(failure)
        }

        verify(serviceContext, times(2)).startForegroundService(any())
        verify(serviceContext, times(2)).stopService(any())
        verifyNoInteractions(pureData, kortholt)
    }

    @Test
    fun failedPanicRestartStopsTheTransportAndServiceBeforeRetry(): Unit = runBlocking {
        val serviceContext = acceptingService()
        val controller = PlaybackController(serviceContext, kortholt, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        whenever(kortholt.startStream()).thenReturn(true, false, false, true)
        whenever(kortholt.stopStream()).thenReturn(true)
        ReflectionHelpers.getField<AtomicBoolean>(controller, "patchOpen").set(true)
        controller.markPresetReady()
        controller.onCreate(owner)
        controller.onResume(owner)
        yield()
        controller.startPlayback()

        val failure = runCatching { controller.panic() }.exceptionOrNull()
        assertThat(failure).isInstanceOf(PlaybackController.PanicRestartException::class.java)
        verify(pureData).stopPlayback()
        verify(serviceContext).stopService(any())

        controller.retryAudio()
        controller.startPlayback()
        verify(kortholt, times(4)).startStream()
        verify(serviceContext, times(2)).startForegroundService(any())
        verify(pureData, times(2)).startPlayback()
    }

    @Test
    fun replacementCannotResumePlayWhileFinalTeardownIsWaiting(): Unit = runBlocking {
        val serviceContext = acceptingService()
        val controller = PlaybackController(serviceContext, kortholt, pureData, exporter, audioFocus, this)
        val oldOwner = mock(LifecycleOwner::class.java)
        val newOwner = mock(LifecycleOwner::class.java)
        whenever(kortholt.startStream()).thenReturn(true)
        whenever(kortholt.stopStream()).thenReturn(true)
        ReflectionHelpers.getField<AtomicBoolean>(controller, "patchOpen").set(true)
        controller.markPresetReady()
        controller.onCreate(oldOwner)
        controller.onResume(oldOwner)
        controller.startPlayback()
        controller.onPause(oldOwner)
        yield()

        exporter.withIdleRenderer {
            controller.onDestroy(oldOwner)
            yield()
            controller.onCreate(newOwner)
            controller.onResume(newOwner)
            yield()
            verify(pureData).stopPlayback()
            verify(serviceContext, times(1)).startForegroundService(any())
            controller.startPlayback()
        }
        yield()
        verify(pureData, times(2)).startPlayback()
        verify(serviceContext, times(2)).startForegroundService(any())
    }

    @Test
    fun stopThenPauseReleasesServiceWhilePlayIsWaitingForThePreset() = runBlocking {
        val serviceContext = acceptingService()
        val controller = PlaybackController(serviceContext, kortholt, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        controller.onCreate(owner)
        controller.onResume(owner)
        val pendingPlay = launch(start = CoroutineStart.UNDISPATCHED) { controller.startPlayback() }
        try {
            verify(serviceContext).startForegroundService(any())
            controller.stopPlayback()
            verify(serviceContext).stopService(any())
            controller.onPause(owner)
            yield()
            verify(serviceContext, times(1)).stopService(any())
            verifyNoInteractions(kortholt)
        } finally {
            pendingPlay.cancelAndJoin()
        }
    }

    @Test
    fun destructionReleasesFocusBeforeWaitingForTheRenderer() = runBlocking {
        val controller = PlaybackController(context, kortholt, pureData, exporter, audioFocus, this)
        val owner = mock(LifecycleOwner::class.java)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        controller.onCreate(owner)
        launch {
            exporter.withIdleRenderer {
                entered.complete(Unit)
                release.await()
            }
        }

        withTimeout(5000) { entered.await() }
        try {
            controller.onDestroy(owner)
            verify(audioFocus).abandonAudioFocus()
            yield()
            verifyNoInteractions(pureData, kortholt)
        } finally {
            release.complete(Unit)
        }
        val pending = coroutineContext.job.children.toList()
        withTimeout(5000) { pending.joinAll() }

        verify(pureData).stopPlayback()
        verify(pureData).suspendSynth(true)
    }

    @Test
    fun rotationAndLateDestructionPreserveFocus(): Unit = runBlocking {
        val controller = PlaybackController(context, kortholt, pureData, exporter, audioFocus, this)
        val oldOwner = mock(ComponentActivity::class.java)
        val newOwner = mock(LifecycleOwner::class.java)
        whenever(oldOwner.isChangingConfigurations).thenReturn(true)
        controller.onCreate(oldOwner)
        controller.onDestroy(oldOwner)
        verifyNoInteractions(audioFocus)

        controller.onCreate(newOwner)
        whenever(oldOwner.isChangingConfigurations).thenReturn(false)
        controller.onDestroy(oldOwner)
        verifyNoInteractions(audioFocus)
    }

    @Test
    fun replacementActivityPreventsQueuedTeardownFromTouchingNativeAudio() = runBlocking {
        val controller = PlaybackController(context, kortholt, pureData, exporter, audioFocus, this)
        val oldOwner = mock(LifecycleOwner::class.java)
        val newOwner = mock(LifecycleOwner::class.java)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        controller.onCreate(oldOwner)
        launch {
            exporter.withIdleRenderer {
                entered.complete(Unit)
                release.await()
            }
        }

        withTimeout(5000) { entered.await() }
        try {
            controller.onDestroy(oldOwner)
            yield()
            controller.onCreate(newOwner)
        } finally {
            release.complete(Unit)
        }
        val pending = coroutineContext.job.children.toList()
        withTimeout(5000) { pending.joinAll() }

        verify(audioFocus, times(1)).abandonAudioFocus()
        verifyNoInteractions(pureData, kortholt)
    }
}
