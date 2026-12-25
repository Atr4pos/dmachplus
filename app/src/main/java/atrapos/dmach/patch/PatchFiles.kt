package atrapos.dmach.patch

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import atrapos.dmach.BuildConfig
import atrapos.dmach.data.BassPitch
import atrapos.dmach.data.Channel
import atrapos.dmach.data.Effects
import atrapos.dmach.data.InstrumentPreset
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Performance
import atrapos.dmach.data.Steps
import atrapos.dmach.data.Swing
import atrapos.dmach.data.Tempo
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.data.defaultSynthChannel
import atrapos.dmach.data.withCurrentControlLayout
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

sealed interface PresetDocument {
    data class Complete(
        val patch: Patch
    ) : PresetDocument
    data class Instrument(
        val preset: InstrumentPreset
    ) : PresetDocument
}

class PatchFiles @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val json = Json { encodeDefaults = true }

    suspend fun snapshot(patch: Patch): File = withContext(IO) {
        val file = newShareFile(patch.title)
        write(Uri.fromFile(file), patch)
        file
    }

    suspend fun shareUri(snapshot: File): Uri = withContext(IO) {
        FileProvider.getUriForFile(context, BuildConfig.APPLICATION_ID, snapshot)
    }

    suspend fun readDocument(uri: Uri): PresetDocument = withContext(IO) {
        val text = checkNotNull(context.contentResolver.openInputStream(uri)).use {
            var buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var size = 0
            while (true) {
                if (size == buffer.size) {
                    buffer = buffer.copyOf(minOf(buffer.size * 2, MAX_FILE_BYTES + 1))
                }
                val count = it.read(buffer, size, buffer.size - size)
                if (count < 0) break
                size += count
                require(size <= MAX_FILE_BYTES) { "Preset file is too large" }
            }
            String(buffer, 0, size, Charsets.UTF_8)
        }
        val document = json.parseToJsonElement(text)
        val marker = document.jsonObject["format"]?.jsonPrimitive?.content
        if (marker == "DMach+ Instrument") {
            val file = Json.decodeFromJsonElement(InstrumentFile.serializer(), document)
            require(file.version in 1..2)
            PresetDocument.Instrument(file.preset.withMergedReverbSend())
        } else {
            PresetDocument.Complete(json.decodeFromJsonElement(PatchFile.serializer(), document).toPatch())
        }
    }

    suspend fun snapshot(preset: InstrumentPreset): File = withContext(IO) {
        val file = newShareFile(preset.title)
        writeInstrument(Uri.fromFile(file), preset)
        file
    }

    suspend fun copyExport(snapshot: String, destination: Uri) = withContext(IO) {
        File(snapshot).inputStream().use { input ->
            checkNotNull(context.contentResolver.openOutputStream(destination, "wt")).use { output ->
                input.copyTo(output)
            }
        }
    }

    suspend fun writeInstrument(uri: Uri, preset: InstrumentPreset) = withContext(IO) {
        val text = Json.encodeToString(InstrumentFile.serializer(), InstrumentFile("DMach+ Instrument", 2, preset))
        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(text) }
    }

    internal fun newShareFile(title: String): File {
        val root = File(context.cacheDir, "presets")
        val cutoff = System.currentTimeMillis() - SHARE_RETENTION_MILLIS
        root.listFiles()?.forEach { directory ->
            if (directory.isDirectory && directory.lastModified() < cutoff) directory.deleteRecursively()
        }
        val directory = File(root, UUID.randomUUID().toString())
        check(directory.mkdirs()) { "Unable to create preset share directory" }
        return File(directory, fileName(title))
    }

    @Serializable
    private data class InstrumentFile(
        val format: String,
        val version: Int,
        val preset: InstrumentPreset
    )

    suspend fun write(uri: Uri, patch: Patch) = withContext(IO) {
        val file = PatchFile(
            format = "DMach+",
            version = when {
                patch.performance.tracks.any { it.ratchetArmed || it.randomArmed } -> COMPLETE_PATCH_VERSION
                patch.performance.tracks.any { it.drumPad != null } -> VERSION_WITH_DRUM_PADS
                patch.performance.tracks.any { it.livePads.isNotEmpty() } -> VERSION_WITH_LIVE_PADS
                else -> VERSION_WITHOUT_LIVE_PADS
            },
            title = patch.title,
            sequence = patch.sequence,
            mutedChannels = patch.mutedChannels,
            channels = patch.channels,
            selectedChannel = patch.selectedChannel,
            tempo = patch.tempo.value,
            swing = patch.swing.value,
            steps = patch.steps.value,
            effects = patch.effects,
            performance = patch.performance
        )
        val text = json.encodeToString(PatchFile.serializer(), file)
        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
            it.write(text)
        }
    }

    @Serializable
    private data class PatchFile(
        val format: String,
        val version: Int,
        val title: String,
        val sequence: List<Int>,
        val mutedChannels: Set<Int>,
        val channels: List<Channel>,
        val selectedChannel: Int,
        val tempo: Int,
        val swing: Int,
        val steps: Int,
        val effects: Effects = Effects(),
        val performance: Performance = Performance()
    ) {
        fun toPatch(): Patch {
            require(format == "DMach+" && version in 1..COMPLETE_PATCH_VERSION)
            require(title.isNotBlank() && title.length <= 50)
            require(sequence.size == Patch.GROUPS * Patch.STEPS && sequence.all { it in 0..7 })
            require(mutedChannels.all { it in 0 until Patch.CHANNELS })
            require(selectedChannel in 0 until Patch.CHANNELS)
            // Accept the original file range and cap the working tempo when loading.
            require(tempo in 1..1000 && swing in 0..75 && steps in 8..Patch.STEPS)
            val defaults = defaultPatch().channels
            require(channels.size == defaults.size || (version <= 2 && channels.size == 7))
            val expanded = if (channels.size == 7) channels + defaultSynthChannel() else channels
            val converted = expanded.zip(defaults).map { (channel, expected) ->
                require(channel.name == expected.name)
                require(
                    channel.reverbSend in 0f..1f &&
                        channel.delaySend in 0f..1f &&
                        channel.secondaryReverbSend in 0f..1f &&
                        channel.saturationSend in 0f..1f &&
                        channel.modalSend in 0f..1f
                )
                require(channel.pan.value in 0f..1f)
                require(
                    channel.selectedSetting in channel.settings.indices ||
                        (channel.name == "syn" && channel.selectedSetting == 0)
                )
                channel.settings.forEach { setting ->
                    val maxX = if (channel.name == "bas" && setting.hIndex == 0) BassPitch.MAX_STORED_POSITION else 1f
                    val maxY = if (channel.name == "bas" && setting.vIndex == 0) BassPitch.MAX_STORED_POSITION else 1f
                    require(setting.x in 0f..maxX && setting.y in 0f..maxY)
                }
                val axes = channel.settings.map { it.hIndex to it.vIndex }
                val current = expected.settings.map { it.hIndex to it.vIndex }
                val upgradedChannel = if (axes == current) {
                    channel
                } else {
                    require(version < CURRENT_CONTROL_LAYOUT_VERSION && hasLegacyLayout(channel.name, axes, current))
                    channel.withCurrentControlLayout(tempo).also { upgraded ->
                        require(upgraded.settings.map { it.hIndex to it.vIndex } == current)
                    }
                }
                upgradedChannel.withPlateauSend(upgradedChannel.plateauSend)
            }
            return Patch(
                title,
                sequence.mapIndexed { index, value ->
                    if (channels.size == 7 && index >= 2 * Patch.STEPS) value and 1 else value
                }.toPersistentList(),
                mutedChannels.toPersistentSet(),
                converted.toPersistentList(),
                selectedChannel,
                Tempo.bounded(tempo),
                Swing(swing.coerceIn(0, 50)),
                Steps(steps),
                effects = effects,
                performance = performance.withChordRepresentatives()
            )
        }

        private fun hasLegacyLayout(name: String, axes: List<Pair<Int, Int>>, current: List<Pair<Int, Int>>): Boolean =
            when (name) {
                "bd" -> {
                    val original = current.dropLast(1)
                    val click = 8 to 9
                    axes == original ||
                        axes == original + click ||
                        axes == current + click ||
                        axes == original + click + current.last()
                }
                "sd", "cp", "cb" -> axes == current.dropLast(1)
                "tt" -> axes == current.take(1) || axes == current.take(2)
                "bas" -> {
                    val legacy = listOf(0 to 9, 2 to 1, 4 to 5, 6 to 7, 3 to 8)
                    val earlierEnvelope = listOf(0 to 9, 1 to 2, 4 to 5, 6 to 7, 3 to 8)
                    axes == legacy ||
                        axes == legacy + (10 to 11) ||
                        axes == earlierEnvelope ||
                        axes == earlierEnvelope + (10 to 11) ||
                        axes == listOf(0 to 8, 1 to 2, 4 to 5, 6 to 7, 3 to 9) ||
                        axes == listOf(0 to 7, 5 to 3, 1 to 2, 6 to 4)
                }
                else -> false
            }
    }

    companion object {
        private const val VERSION_WITHOUT_LIVE_PADS = 12
        private const val VERSION_WITH_LIVE_PADS = 13
        private const val VERSION_WITH_DRUM_PADS = 14
        private const val COMPLETE_PATCH_VERSION = 15
        private const val CURRENT_CONTROL_LAYOUT_VERSION = 11
        private const val MAX_FILE_BYTES = 1024 * 1024
        private const val SHARE_RETENTION_MILLIS = 7L * 24 * 60 * 60 * 1000

        fun fileName(title: String): String =
            title.trim().replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").ifBlank { "patch" } + ".txt"
    }
}
