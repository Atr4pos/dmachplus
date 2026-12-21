package atrapos.dmach.playback

import android.content.Context
import atrapos.dmach.data.Steps
import atrapos.dmach.data.Tempo
import atrapos.dmach.data.defaultPatch
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.simno.kortholt.Kortholt
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Answers
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.whenever

class WaveExporterTests {
    @get:Rule
    val folder = TemporaryFolder()

    private val context = mock(Context::class.java)
    private val kortholt = mock(Kortholt.Player::class.java)
    private val exporter = WaveExporter(context, kortholt)

    @Test
    fun connectedRendererWithNoProgressTimesOutAndCompletedReplyReturns(): Unit = runBlocking {
        val file = folder.newFile()
        val reply = CompletableDeferred<RemoteWave>()
        val failure = runCatching { awaitRenderProgress(reply, file, idleMillis = 20) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalStateException::class.java)
        val finished = RemoteWave(128, false)
        reply.complete(finished)
        assertThat(awaitRenderProgress(reply, file)).isEqualTo(finished)
    }

    @Test
    fun nativeRateRequiredOnlyForMaxAndStems() {
        for (rate in listOf(44100, 48000, 96000)) {
            requireExportRate(ExportQuality.NORMAL, rate)
            for (quality in listOf(ExportQuality.MAX, ExportQuality.STEMS)) {
                if (rate == 48000) {
                    requireExportRate(quality, rate)
                } else {
                    assertThrows(UnsupportedExportRate::class.java) { requireExportRate(quality, rate) }
                }
            }
        }
    }

    @Test
    fun cancellationAfterRemoteWriteKeepsOnlyPreviouslySharedFile(): Unit = runBlocking {
        val root = folder.newFolder()
        whenever(context.filesDir).thenReturn(root)
        val dir = File(root, "wav").also { check(it.mkdir()) }
        val shared = File(dir, "shared.wav").also { it.writeText("previous") }
        val patch = defaultPatch()
        val player = object : Kortholt.Player by kortholt, IsolatedWavePlayer {
            override suspend fun renderIsolated(
                file: File,
                batch: PresetBatch,
                steps: Int,
                bpm: Int,
                tails: Boolean,
                quality: ExportQuality
            ): RemoteWave {
                file.writeBytes(streamingWaveBytes())
                repeat(9) { file.stemFile(it).writeBytes(ByteArray(58)) }
                throw CancellationException("Cancelled")
            }
        }
        val renderer = WaveExporter(
            context,
            player,
            snapshot = { RenderSnapshot(patch, false, 0) },
            availableBytes = { Long.MAX_VALUE }
        )
        val result = runCatching {
            renderer.saveWaveFile(patch.title, patch.tempo, patch.steps, ExportQuality.STEMS) {}
        }
        assertThat(result.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
        assertThat(dir.listFiles()?.toList()).containsExactly(shared)
        assertThat(shared.readText()).isEqualTo("previous")
        assertThat(renderer.isExporting()).isFalse()
    }

    @Test
    fun rejectsReplacementsAndSameRevisionChangesBeforeStoppingAudio(): Unit = runBlocking {
        val patch = defaultPatch()
        val expected = RenderSnapshot(patch, false, 0, 7)
        for (replacement in listOf(
            expected.copy(revision = 8),
            expected.copy(patch = patch.copy(bank = "Factory")),
            expected.copy(patch = patch.copy(sequence = patch.sequence.set(0, patch.sequence[0] xor 1))),
            expected.copy(fourNotes = true),
            expected.copy(bypass = 1)
        )) {
            val renderer = WaveExporter(context, kortholt, snapshot = { replacement })
            assertThat(renderer.isCurrent(expected)).isFalse()
            val result = renderer.saveWaveFile(patch.title, patch.tempo, patch.steps, expected = expected) {
                throw AssertionError("Stale export stopped audio")
            }
            assertThat(result).isNull()
        }
        verifyNoInteractions(kortholt)
    }

    @Test
    fun isolatedRendersSendFreshCompleteControlsWithoutTouchingLivePd(): Unit = runBlocking {
        whenever(context.filesDir).thenReturn(folder.newFolder())
        val initial = defaultPatch()
        val tracks = initial.performance.tracks.mapIndexed { voice, track ->
            track.copy(randomArmed = voice == 1 || voice == 7, ratchetArmed = voice == 4)
        }
        val patch = initial.copy(performance = initial.performance.copy(tracks = tracks))
        val batches = mutableListOf<List<String>>()
        val randomMasks = mutableListOf<Float>()
        val player = object : Kortholt.Player by kortholt, IsolatedWavePlayer, PresetSink {
            override fun commitPreset(names: Array<String>, sizes: IntArray, values: FloatArray, edit: Boolean) {
                batches.add(names.toList())
                var offset = 0
                names.forEachIndexed { index, name ->
                    if (name == "dmach-performance" && sizes[index] == 2 && values[offset] == 47f) {
                        randomMasks.add(values[offset + 1])
                    }
                    offset += kotlin.math.abs(sizes[index])
                }
            }

            override suspend fun renderIsolated(
                file: File,
                batch: PresetBatch,
                steps: Int,
                bpm: Int,
                tails: Boolean,
                quality: ExportQuality
            ): RemoteWave {
                batch.commit(this)
                val frames = patternFrames(steps, bpm, 48000)
                file.writeBytes(streamingWaveBytes(dataBytes = frames.toInt() * 6))
                return RemoteWave(frames, false)
            }
        }
        val renderer = WaveExporter(context, player, snapshot = { RenderSnapshot(patch, true, 0) })
        repeat(2) {
            val expected = RenderSnapshot(patch, true, 0)
            val result = renderer.saveWaveFile(
                patch.title,
                patch.tempo,
                patch.steps,
                ExportQuality.MAX,
                expected = expected
            ) {
            }
            assertThat(result?.source).isEqualTo(expected)
            assertThat(result?.file?.length()).isEqualTo(44L + 192000 * 6)
        }
        assertThat(batches).hasSize(2)
        assertThat(randomMasks).containsExactly(130f, 130f)
        assertThat(batches[0]).isEqualTo(batches[1])
        assertThat(
            batches[0]
        ).containsAtLeast("dmach-performance", "swing", "steps", "dmach-rewind", "dmach-fx").inOrder()
        verifyNoInteractions(kortholt)
    }

    @Test
    fun storedStemArchiveKeepsFloatPeaksAndOneSharedEndpoint(): Unit = runBlocking {
        val master = folder.newFile()
        master.writeBytes(streamingWaveBytes(dataBytes = 12))
        master.finalizeWaveHeader()
        val destination = folder.newFile()
        for (index in 0 until 9) {
            val data = ByteBuffer.allocate(58 + 3 * 8).order(ByteOrder.LITTLE_ENDIAN)
            data.putFloat(58, index + 1.5f)
            master.stemFile(index).writeBytes(data.array())
        }
        master.writeStemArchive(destination, 2, 3)
        ZipFile(destination).use { zip ->
            val entries = zip.entries().toList()
            assertThat(entries).hasSize(10)
            entries.forEachIndexed { index, entry ->
                assertThat(entry.method).isEqualTo(ZipEntry.STORED)
                val data = zip.getInputStream(entry).use { it.readBytes() }
                if (index == 9) {
                    assertThat(data).isEqualTo(master.readBytes())
                } else {
                    val bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                    assertThat(bytes.getInt(4)).isEqualTo(data.size - 8)
                    assertThat(bytes.getShort(20).toInt()).isEqualTo(3)
                    assertThat(bytes.getInt(24)).isEqualTo(48000)
                    assertThat(bytes.getInt(46)).isEqualTo(2)
                    assertThat(bytes.getInt(54)).isEqualTo(16)
                    assertThat(bytes.getFloat(58)).isEqualTo(index + 1.5f)
                    assertThat(data.size).isEqualTo(74)
                }
            }
        }
        ZipInputStream(destination.inputStream()).use { zip ->
            repeat(10) {
                checkNotNull(zip.nextEntry)
                zip.closeEntry()
            }
            assertThat(zip.nextEntry).isNull()
        }
    }

    @Test
    fun stemsUseOneIsolatedRenderAndRejectTruncatedTrackWithoutLeavingFiles(): Unit = runBlocking {
        val root = folder.newFolder()
        whenever(context.filesDir).thenReturn(root)
        val patch = defaultPatch()
        var calls = 0
        val player = object : Kortholt.Player by kortholt, IsolatedWavePlayer {
            override suspend fun renderIsolated(
                file: File,
                batch: PresetBatch,
                steps: Int,
                bpm: Int,
                tails: Boolean,
                quality: ExportQuality
            ): RemoteWave {
                calls++
                check(quality == ExportQuality.STEMS && !tails && steps == patch.steps.value * 2)
                val frames = patternFrames(steps, bpm, 48000)
                file.writeBytes(streamingWaveBytes(dataBytes = frames.toInt() * 6))
                for (index in 0 until 9) {
                    RandomAccessFile(file.stemFile(index), "rw").use {
                        val missing = if (calls == 1 && index == 8) 8 else 0
                        it.setLength(58 + frames * 8 - missing)
                    }
                }
                return RemoteWave(frames, false)
            }
        }
        val dir = File(root, "wav")
        val expected = RenderSnapshot(patch, true, 0)
        val ready = CompletableDeferred<Unit>()
        var freeBytes = 0L
        val renderer = WaveExporter(context, player, availableBytes = { freeBytes }, snapshot = {
            if (calls == 2 && dir.listFiles().orEmpty().any { it.extension == "zip" }) {
                ready.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            expected
        })
        suspend fun render() = renderer.saveWaveFile(
            patch.title,
            patch.tempo,
            patch.steps,
            ExportQuality.STEMS,
            repetitions = 2,
            expected = expected
        ) {}
        assertThat(render()).isNull()
        assertThat(calls).isEqualTo(0)
        assertThat(dir.listFiles()).isEmpty()

        freeBytes = Long.MAX_VALUE
        assertThat(render()).isNull()
        assertThat(dir.listFiles()).isEmpty()

        // Cancel after the master and central directory are written, before delivery.
        val job = launch { render() }
        withTimeout(10000) { ready.await() }
        ZipFile(dir.listFiles().orEmpty().single { it.extension == "zip" }).use {
            assertThat(it.size()).isEqualTo(10)
        }
        job.cancelAndJoin()
        assertThat(renderer.isExporting()).isFalse()
        assertThat(dir.listFiles()).isEmpty()
        val file = checkNotNull(render()).file
        assertThat(file.extension).isEqualTo("zip")
        assertThat(dir.listFiles()?.toList()).containsExactly(file)
        assertThat(calls).isEqualTo(3)
        verifyNoInteractions(kortholt)
    }

    @Test
    fun reservesExportBeforeStoppingAudioAndReleasesOnFailure() = runBlocking {
        val result = exporter.saveWaveFile("test", Tempo(120), Steps(16)) {
            assertThat(exporter.isExporting()).isTrue()
            throw IllegalStateException("Stream stop failed")
        }

        assertThat(result).isNull()
        assertThat(exporter.isExporting()).isFalse()
        verifyNoInteractions(kortholt)
    }

    @Test
    fun keepsExportReservedThroughNativeCleanupEvenWhenCleanupFails() = runBlocking {
        whenever(context.filesDir).thenThrow(IllegalStateException("Files unavailable"))
        doAnswer {
            assertThat(exporter.isExporting()).isTrue()
            throw IllegalStateException("Native reset failed")
        }.whenever(kortholt).sendList("dmach-performance", 15, 0)

        val result = exporter.saveWaveFile("test", Tempo(120), Steps(16)) {}

        assertThat(result).isNull()
        assertThat(exporter.isExporting()).isFalse()
        verify(kortholt).sendBang("dmach-fx")
    }

    @Test
    fun rejectsWholeFrameShortWritesIncludingTheTailWindow(): Unit = runBlocking {
        val root = folder.newFolder()
        whenever(context.filesDir).thenReturn(root)
        val patch = defaultPatch().copy(tempo = Tempo(123), steps = Steps(16))
        val attempts = mutableListOf<Boolean>()
        val player = object : Kortholt.Player by kortholt, IsolatedWavePlayer {
            override suspend fun renderIsolated(
                file: File,
                batch: PresetBatch,
                steps: Int,
                bpm: Int,
                tails: Boolean,
                quality: ExportQuality
            ): RemoteWave {
                attempts.add(tails)
                val frames = patternFrames(steps, bpm, 48000)
                file.writeBytes(streamingWaveBytes())
                val expected = frames + if (tails) 60L * 48000 else 0L
                RandomAccessFile(file, "rw").use { it.setLength(44 + (expected - 1) * 6) }
                return RemoteWave(frames, false)
            }
        }
        val renderer = WaveExporter(context, player, snapshot = { RenderSnapshot(patch, false, 0) })
        for (tails in listOf(false, true)) {
            val result = renderer.saveWaveFile(
                patch.title,
                patch.tempo,
                patch.steps,
                ExportQuality.MAX,
                tails = tails
            ) {
            }
            assertThat(result).isNull()
            assertThat(File(root, "wav").listFiles()).isEmpty()
        }
        assertThat(attempts).containsExactly(false, true).inOrder()
    }

    @Test
    fun clearsLiveEffectsBeforeRenderingAndOfflineEffectsAfterwards() = runBlocking {
        whenever(context.filesDir).thenReturn(folder.newFolder())
        val events = mutableListOf<String>()
        val player = mock(Kortholt.Player::class.java) { call ->
            when (call.method.name.substringBefore('-')) {
                "sendBang" -> if (call.arguments.first() == "dmach-fx") events.add("reset")
                "sendFloat" -> if (call.arguments.first() == "dmach-export-steps") {
                    events.add("steps ${call.arguments[1]}")
                }
                "saveWaveFile" -> {
                    events.add("render")
                    val file = call.arguments.filterIsInstance<File>().single()
                    file.writeBytes(streamingWaveBytes(dataBytes = 48000 * 6 * 5))
                }
            }
            Answers.RETURNS_DEFAULTS.answer(call)
        }
        val renderer = WaveExporter(context, player)
        for (tails in listOf(false, true)) {
            events.clear()
            val result = renderer.saveWaveFile("test", Tempo(120), Steps(16), ExportQuality.MAX, tails = tails) {
                events.add("stop stream")
            }
            assertThat(result).isNotNull()
            val expected = listOfNotNull("stop stream", if (tails) "steps 32.0" else null, "reset", "render", "reset")
            assertThat(events).containsExactlyElementsIn(expected).inOrder()
        }
    }

    @Test
    fun hiddenEchoWarnsWithoutChangingSilentTailTrimming() = runBlocking {
        whenever(context.filesDir).thenReturn(folder.newFolder())
        val player = mock(Kortholt.Player::class.java) { call ->
            if (call.method.name.substringBefore('-') == "saveWaveFile") {
                val file = call.arguments.filterIsInstance<File>().single()
                file.writeBytes(streamingWaveBytes(dataBytes = 48000 * 6 * 8))
            }
            Answers.RETURNS_DEFAULTS.answer(call)
        }
        for (pending in listOf(false, true)) {
            val renderer = WaveExporter(context, player, hiddenEchoPending = { pending })
            val result = checkNotNull(
                renderer.saveWaveFile("test", Tempo(120), Steps(16), ExportQuality.MAX, tails = true) {}
            )
            assertThat(result.tailLimitReached).isEqualTo(pending)
            assertThat(result.file.length()).isEqualTo(44L + 48000 * 6 * 6)
        }
    }

    @Test
    fun finalResetFailureRemovesCompletedNormalAndMaxFiles() = runBlocking {
        val player = mock(Kortholt.Player::class.java) { call ->
            if (call.method.name.substringBefore('-') == "saveWaveFile") {
                call.arguments.filterIsInstance<File>().single().writeBytes(streamingWaveBytes())
            }
            Answers.RETURNS_DEFAULTS.answer(call)
        }
        val renderer = WaveExporter(context, player)
        for (quality in listOf(ExportQuality.NORMAL, ExportQuality.MAX)) {
            val filesDir = folder.newFolder(quality.name)
            val wavDir = File(filesDir, "wav")
            var completedBits: Int? = null
            var resets = 0
            whenever(context.filesDir).thenReturn(filesDir)
            doAnswer {
                if (++resets == 1) return@doAnswer null
                val output = checkNotNull(wavDir.listFiles()).single()
                completedBits = RandomAccessFile(output, "r").use { it.readPcmLayout().bitsPerSample }
                throw IllegalStateException("Final effects reset failed")
            }.whenever(player).sendBang("dmach-fx")

            assertThat(renderer.saveWaveFile("test", Tempo(120), Steps(16), quality) {}).isNull()
            assertThat(completedBits).isEqualTo(if (quality == ExportQuality.NORMAL) 16 else 24)
            assertThat(checkNotNull(wavDir.listFiles()).asList()).isEmpty()
            assertThat(renderer.isExporting()).isFalse()
        }
    }

    @Test
    fun clearsEffectBuffersBeforeReleasingLiveAudio() = runBlocking {
        whenever(context.filesDir).thenThrow(IllegalStateException("Files unavailable"))
        doAnswer {
            assertThat(exporter.isExporting()).isTrue()
            null
        }.whenever(kortholt).sendBang("dmach-fx")

        exporter.saveWaveFile("test", Tempo(120), Steps(16)) {}

        val order = inOrder(kortholt)
        order.verify(kortholt).sendList("dmach-performance", 15, 1)
        order.verify(kortholt).sendList("dmach-performance", 15, 0)
        order.verify(kortholt).sendBang("dmach-fx")
        assertThat(exporter.isExporting()).isFalse()
    }

    @Test
    fun cancellationReleasesExportAndPropagates() {
        val cancelled = CancellationException("Export cancelled")

        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking {
                exporter.saveWaveFile("test", Tempo(120), Steps(16)) { throw cancelled }
            }
        }

        assertThat(thrown).hasMessageThat().isEqualTo(cancelled.message)
        assertThat(exporter.isExporting()).isFalse()
        verifyNoInteractions(kortholt)
    }

    @Test
    fun cancelDuringNormalConversionRemovesBothFilesAndAllowsRetry(): Unit = runBlocking {
        val filesDir = folder.newFolder()
        val wavDir = File(filesDir, "wav")
        whenever(context.filesDir).thenReturn(filesDir)
        // The peak scan must finish before the first output byte. Keep the
        // fixture short enough to reach the write pass within the timeout.
        var frames = 48000 * 10
        val player = mock(Kortholt.Player::class.java) { call ->
            if (call.method.name.substringBefore('-') == "saveWaveFile") {
                val file = call.arguments.filterIsInstance<File>().single()
                file.writeBytes(streamingWaveBytes())
                RandomAccessFile(file, "rw").use { it.setLength(44L + frames * 6L) }
            }
            Answers.RETURNS_DEFAULTS.answer(call)
        }
        val renderer = WaveExporter(context, player)
        val render = launch {
            renderer.saveWaveFile("test", Tempo(120), Steps(16), ExportQuality.NORMAL) {}
        }
        try {
            withTimeout(5000) {
                while (wavDir.listFiles().orEmpty().count { it.length() > 0 } < 2) delay(5)
            }
            withTimeout(2000) { render.cancelAndJoin() }
            assertThat(wavDir.listFiles().orEmpty().asList()).isEmpty()
            assertThat(renderer.isExporting()).isFalse()
        } finally {
            render.cancelAndJoin()
        }
        frames = 4800
        val retry = checkNotNull(renderer.saveWaveFile("test", Tempo(120), Steps(16), ExportQuality.NORMAL) {})
        assertThat(retry.tailLimitReached).isFalse()
        assertThat(RandomAccessFile(retry.file, "r").use { it.readPcmLayout() }.bitsPerSample).isEqualTo(16)
        assertThat(wavDir.listFiles().orEmpty().asList()).containsExactly(retry.file)
    }

    @Test
    fun patchOperationWaitsForRenderAndNativeCleanup() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var nativeCleanupFinished = false
        var patchOperationRan = false
        whenever(context.filesDir).thenThrow(IllegalStateException("Files unavailable"))
        doAnswer {
            nativeCleanupFinished = true
            null
        }.whenever(kortholt).sendBang("dmach-fx")
        val render = async {
            exporter.saveWaveFile("test", Tempo(120), Steps(16)) {
                entered.complete(Unit)
                release.await()
            }
        }

        withTimeout(5000) { entered.await() }
        val patchOperation = launch(start = CoroutineStart.UNDISPATCHED) {
            exporter.withIdleRenderer {
                assertThat(nativeCleanupFinished).isTrue()
                assertThat(exporter.isExporting()).isFalse()
                patchOperationRan = true
            }
        }
        try {
            assertThat(patchOperationRan).isFalse()
        } finally {
            release.complete(Unit)
        }
        withTimeout(5000) {
            render.await()
            patchOperation.join()
        }

        assertThat(patchOperationRan).isTrue()
    }
}
