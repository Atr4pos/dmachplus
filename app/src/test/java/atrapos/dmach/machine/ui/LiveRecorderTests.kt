package atrapos.dmach.machine.ui

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Build
import android.os.FileObserver
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import atrapos.dmach.playback.LiveTakeStatus
import atrapos.dmach.playback.streamingWaveBytes
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.simno.kortholt.Kortholt
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.P])
class LiveRecorderTests {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun liveWave(frames: Int = 16, rate: Int = 48000): ByteArray {
        val bytes = streamingWaveBytes(dataBytes = frames * 4)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(4, bytes.size - 8)
            putInt(24, rate)
            putInt(28, rate * 4)
            putShort(32, 4)
            putShort(34, 16)
            putInt(40, frames * 4)
        }
        return bytes
    }

    @Test
    fun missingFileAfterStopReleasesTheCloseWaiter() {
        val recorder = LiveRecorder(context, mock(), SavedStateHandle())
        recorder.start()
        recorder.stop()
        shadowOf(Looper.getMainLooper()).idleFor(6, TimeUnit.SECONDS)
        awaitSave(recorder)
        assertThat(recorder.error).isEqualTo("Could not start the LIVE recording.")
        assertThat(ReflectionHelpers.getField<FileObserver?>(recorder, "observer")).isNull()
        recorder.discard()
        assertThat(recorder.take).isNull()
    }

    @Test
    fun refusedStopRetriesThenKeepsOneWaiterUntilManualRecovery() {
        var requests = 0
        val player = object : Kortholt.Player by mock<Kortholt.Player>() {
            override fun sendBang(receiver: String) {
                requests++
                check(requests > 3)
            }
        }
        val recorder = LiveRecorder(context, player, SavedStateHandle())
        recorder.start()
        val file = checkNotNull(recorder.take)
        val observer = ReflectionHelpers.getField<FileObserver>(recorder, "observer")
        observer.stopWatching()
        try {
            file.writeBytes(liveWave())
            recorder.stop()
            shadowOf(Looper.getMainLooper()).idleFor(6, TimeUnit.SECONDS)
            awaitSave(recorder)
            assertThat(requests).isEqualTo(3)
            assertThat(recorder.retryStop).isTrue()
            recorder.discard()
            assertThat(file.exists()).isTrue()
            recorder.stop()
            assertThat(requests).isEqualTo(4)
            observer.onEvent(FileObserver.CLOSE_WRITE, file.name)
            shadowOf(Looper.getMainLooper()).idle()
            awaitSave(recorder)
            assertThat(recorder.retryStop).isFalse()
            assertThat(recorder.error).isNull()
            assertThat(recorder.take).isEqualTo(file)
        } finally {
            recorder.discard()
        }
    }

    @Test
    fun lateCloseRecoversValidAudioAndRejectsZeroRateWithoutCrashing() {
        for (zeroRate in listOf(false, true)) {
            val recorder = LiveRecorder(context, mock(), SavedStateHandle())
            recorder.start()
            val file = checkNotNull(recorder.take)
            val observer = ReflectionHelpers.getField<FileObserver>(recorder, "observer")
            // Deliver the close explicitly after the timeout, independent of host file events.
            observer.stopWatching()
            try {
                file.writeBytes(liveWave())
                if (zeroRate) {
                    RandomAccessFile(file, "rw").use {
                        it.seek(24)
                        it.writeInt(0)
                    }
                }
                recorder.stop()
                shadowOf(Looper.getMainLooper()).idleFor(6, TimeUnit.SECONDS)
                awaitSave(recorder)
                assertThat(recorder.error).isEqualTo("Still waiting for the recording to close.")
                observer.onEvent(FileObserver.CLOSE_WRITE, file.name)
                shadowOf(Looper.getMainLooper()).idle()
                awaitSave(recorder)
                if (zeroRate) {
                    assertThat(recorder.error).isEqualTo("Could not finalize the recording.")
                } else {
                    assertThat(recorder.error).isNull()
                    assertThat(recorder.take).isEqualTo(file)
                }
            } finally {
                recorder.discard()
            }
        }
    }

    @Test
    fun restoredTakeSurvivesCanceledPickerAndSavesOnRetry() {
        val source = File.createTempFile("DMach-Live-", ".wav", context.cacheDir)
        val destination = File.createTempFile("destination-", ".wav", context.cacheDir)
        try {
            val payload = liveWave(48000 * 3)
            source.writeBytes(payload)
            val state = SavedStateHandle(mapOf("finishedTake" to source.name, "finishedSeconds" to 3L))
            val recorder = LiveRecorder(context, mock(), state)

            recorder.save(null)
            assertThat(recorder.take).isEqualTo(source)
            assertThat(recorder.seconds).isEqualTo(3L)
            assertThat(source.readBytes()).isEqualTo(payload)

            recorder.save(Uri.fromFile(destination))
            awaitSave(recorder)
            assertThat(destination.readBytes()).isEqualTo(payload)
            assertThat(recorder.take).isNull()
            assertThat(source.exists()).isFalse()
            assertThat(LiveRecorder(context, mock(), state).take).isNull()
        } finally {
            source.delete()
            destination.delete()
        }
    }

    @Test
    fun missingCachedTakePreservesExistingDestination() {
        val destination = File.createTempFile("destination-", ".wav", context.cacheDir)
        try {
            destination.writeText("previous take")
            val state = SavedStateHandle(mapOf("finishedTake" to "${destination.name}.missing"))
            val recorder = LiveRecorder(context, mock(), state)

            recorder.save(Uri.fromFile(destination))
            awaitSave(recorder)
            assertThat(recorder.saveFailed).isFalse()
            assertThat(recorder.error).contains("no longer available")
            assertThat(destination.readText()).isEqualTo("previous take")
        } finally {
            destination.delete()
        }
    }

    @Test
    fun missingRestoredTakeIsReportedWithoutOpeningThePicker() {
        val state = SavedStateHandle(mapOf("finishedTake" to "absent-recording.wav"))
        val recorder = LiveRecorder(context, mock(), state)
        awaitSave(recorder)
        assertThat(recorder.error).contains("no longer available")
        recorder.discard()
        assertThat(state.get<String>("finishedTake")).isNull()
    }

    private class Destination(
        private val failWrite: Boolean = false,
        private val failClose: Boolean = false
    ) : ByteArrayOutputStream() {
        var closes = 0

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (failWrite) throw IOException("write failed")
            super.write(bytes, offset, length)
        }

        override fun close() {
            closes++
            super.close()
            if (failClose) throw IOException("close failed")
        }
    }

    @Test
    fun unavailableDestinationKeepsTheRestoredTakeForRetry() {
        val uri = Uri.parse("content://dmach.test/take.wav")
        val resolver = mock<ContentResolver>()
        val wrapper = object : ContextWrapper(context) {
            override fun getContentResolver() = resolver
        }
        val writeFailure = Destination(failWrite = true)
        val closeFailure = Destination(failClose = true)
        val success = Destination()
        whenever(resolver.openOutputStream(uri, "wt"))
            .thenThrow(FileNotFoundException("open failed"))
            .thenReturn(writeFailure, closeFailure, success)
        val source = File.createTempFile("DMach-Live-", ".wav", context.cacheDir)
        try {
            val payload = liveWave()
            source.writeBytes(payload)
            val state = SavedStateHandle(mapOf("finishedTake" to source.name))
            val recorder = LiveRecorder(wrapper, mock(), state)
            for (output in listOf(null, writeFailure, closeFailure)) {
                recorder.save(uri)
                awaitSave(recorder)
                assertThat(recorder.error).isNull()
                assertThat(recorder.saveFailed).isTrue()
                assertThat(recorder.take).isEqualTo(source)
                assertThat(source.readBytes()).isEqualTo(payload)
                if (output != null) assertThat(output.closes).isEqualTo(1)
            }
            assertThat(closeFailure.toByteArray()).isEqualTo(payload)
            recorder.save(uri)
            awaitSave(recorder)
            verify(resolver, times(4)).openOutputStream(uri, "wt")
            assertThat(success.closes).isEqualTo(1)
            assertThat(success.toByteArray()).isEqualTo(payload)
            assertThat(recorder.saveFailed).isFalse()
            assertThat(recorder.take).isNull()
            assertThat(source.exists()).isFalse()
        } finally {
            source.delete()
        }
    }

    @Test
    fun damagedRestoredTakesCannotTruncateDestinationDuringPickerReturn() {
        val source = File.createTempFile("DMach-Live-", ".wav", context.cacheDir)
        val destination = File.createTempFile("destination-", ".wav", context.cacheDir)
        try {
            destination.writeText("keep me")
            for (payload in listOf(
                byteArrayOf(),
                byteArrayOf(1, 2, 3, 4),
                liveWave(0),
                liveWave().dropLast(1).toByteArray(),
                liveWave().also { it[22] = 1 },
                liveWave().also { it[34] = 24 },
                liveWave().also { it[4] = 0 }
            )) {
                source.writeBytes(payload)
                val state = SavedStateHandle(mapOf("finishedTake" to source.name))
                val recorder = LiveRecorder(context, mock(), state)
                recorder.save(Uri.fromFile(destination))
                awaitSave(recorder)
                assertThat(recorder.error).contains("damaged")
                assertThat(destination.readText()).isEqualTo("keep me")
                assertThat(source.readBytes()).isEqualTo(payload)
                assertThat(recorder.take).isEqualTo(source)
                recorder.discard()
            }
        } finally {
            source.delete()
            destination.delete()
        }
    }

    @Test
    fun writerErrorDuringStopAndEarlyCloseSurviveRestorationAsPartialAudio() {
        val destination = File.createTempFile("destination-", ".wav", context.cacheDir)
        try {
            for ((early, success) in listOf(false to true, false to false, true to true)) {
                val state = SavedStateHandle()
                val player = writer(if (success) LiveTakeStatus.COMPLETE else -1)
                val recorder = LiveRecorder(context, player, state)
                recorder.start()
                val file = checkNotNull(recorder.take)
                val observer = ReflectionHelpers.getField<FileObserver>(recorder, "observer")
                observer.stopWatching()
                val prefix = liveWave(48000)
                file.writeBytes(prefix)
                if (!success) file.appendBytes(byteArrayOf(11, 12))
                if (!early) recorder.stop()
                observer.onEvent(FileObserver.CLOSE_WRITE, file.name)
                shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
                if (early) recorder.stop()
                awaitSave(recorder)
                assertThat(recorder.partial).isEqualTo(early || !success)
                assertThat(recorder.interruption).isNull()
                assertThat(recorder.seconds).isEqualTo(1L)
                val restored = LiveRecorder(context, player, state)
                awaitSave(restored)
                assertThat(restored.partial).isEqualTo(early || !success)
                restored.save(Uri.fromFile(destination))
                awaitSave(restored)
                assertThat(destination.readBytes()).isEqualTo(prefix)
                assertThat(restored.take).isNull()
                assertThat(state.get<Boolean>("partialTake")).isNull()
            }
        } finally {
            destination.delete()
        }
    }

    private fun writer(result: Int): Kortholt.Player {
        val player = mock<Kortholt.Player>()
        return object : Kortholt.Player by player, LiveTakeStatus {
            override fun liveTakeResult(path: String) = result
        }
    }

    @Test
    fun interruptedTakeKeepsItsReasonAndOriginalPcmAcrossPickerRetry() {
        val destination = File.createTempFile("destination-", ".wav", context.cacheDir)
        try {
            val cases = listOf(
                Triple(48000, 44100, "The audio sample rate changed from 48 kHz to 44.1 kHz."),
                Triple(44100, 48000, "The audio sample rate changed from 44.1 kHz to 48 kHz."),
                Triple(48000, LiveTakeStatus.BUFFER_FULL, "Storage couldn't keep up with the recording.")
            )
            for ((rate, result, message) in cases) {
                val state = SavedStateHandle()
                val recorder = LiveRecorder(context, writer(result), state)
                recorder.start()
                val file = checkNotNull(recorder.take)
                val observer = ReflectionHelpers.getField<FileObserver>(recorder, "observer")
                observer.stopWatching()
                val audio = liveWave(rate, rate)
                file.writeBytes(audio)
                // Manual Stop may race the writer's automatic close.
                if (result == LiveTakeStatus.BUFFER_FULL) recorder.stop()
                observer.onEvent(FileObserver.CLOSE_WRITE, file.name)
                awaitSave(recorder)
                assertThat(recorder.partial).isTrue()
                assertThat(recorder.interruption).isEqualTo(message)
                assertThat(recorder.seconds).isEqualTo(1L)
                val restored = LiveRecorder(context, mock(), state)
                restored.save(null)
                awaitSave(restored)
                assertThat(restored.interruption).isEqualTo(message)
                restored.save(Uri.fromFile(destination))
                awaitSave(restored)
                assertThat(destination.readBytes()).isEqualTo(audio)
                assertThat(restored.interruption).isNull()
                assertThat(state.get<String>("takeInterruption")).isNull()
            }
        } finally {
            destination.delete()
        }
    }

    @Test
    fun rateChangeBeforeFirstFrameReportsTheCauseWithoutOfferingAnEmptyTake() {
        val recorder = LiveRecorder(context, writer(44100), SavedStateHandle())
        recorder.start()
        val file = checkNotNull(recorder.take)
        val observer = ReflectionHelpers.getField<FileObserver>(recorder, "observer")
        observer.stopWatching()
        file.writeBytes(liveWave(0))
        observer.onEvent(FileObserver.CLOSE_WRITE, file.name)
        awaitSave(recorder)
        assertThat(recorder.partial).isTrue()
        assertThat(recorder.interruption).isEqualTo("The audio sample rate changed to 44.1 kHz.")
        assertThat(recorder.error).isEqualTo("Could not finalize the recording.")
        recorder.discard()
        assertThat(recorder.interruption).isNull()
    }

    private fun awaitSave(recorder: LiveRecorder) = runBlocking {
        withTimeout(5000) {
            while (recorder.recording || recorder.busy) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(1)
            }
        }
    }
}
