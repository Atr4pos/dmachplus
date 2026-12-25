package atrapos.dmach.util

import android.os.Build
import android.os.Debug
import android.os.SystemClock
import atrapos.dmach.data.Effects
import atrapos.dmach.data.SharedLfo
import atrapos.dmach.data.StepExpression
import atrapos.dmach.data.TrackSettings
import atrapos.dmach.machine.state.ViewState
import atrapos.dmach.playback.NativeSequencer
import java.io.PrintWriter
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject

// Same order as benchmark::Stage. Each native row contains six counters.
private val stageNames = listOf(
    "delayReverb",
    "modal",
    "saturation",
    "oscillator",
    "delay",
    "reverb",
    "periodicModulation",
    "polyDispatch"
)

private fun JSONObject.runtimeCounters(): JSONObject = put("timeNs", SystemClock.elapsedRealtimeNanos())
    .put("gcCount", Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull())
    .put("gcTimeMs", Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull())
    .put("blockingGcCount", Debug.getRuntimeStat("art.gc.blocking-gc-count")?.toLongOrNull())
    .put("blockingGcTimeMs", Debug.getRuntimeStat("art.gc.blocking-gc-time")?.toLongOrNull())
    .put("allocatedBytes", Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull())

internal fun dumpBenchmark(writer: PrintWriter, begin: Boolean, state: ViewState?, callback: (Boolean) -> String?) {
    val enteredNs = SystemClock.elapsedRealtimeNanos()
    val raw = NativeSequencer.benchmark(begin)
    val timings = raw?.takeIf { it.size == if (begin) 0 else stageNames.size * 6 }
    val status = when (raw?.singleOrNull()) {
        -1L -> "busy"
        -2L -> "expired"
        -3L -> "pending"
        -4L -> "already-active"
        else -> if (timings == null) "unavailable" else "ok"
    }
    val result = JSONObject()
        .put("pid", android.os.Process.myPid())
        .put("manufacturer", Build.MANUFACTURER)
        .put("model", Build.MODEL)
        .put("sdk", Build.VERSION.SDK_INT)
        .put("begin", begin)
        .put("active", timings != null)
        .put("status", status)
        .runtimeCounters()
    val probe = JSONObject().put("enteredNs", enteredNs)
    if (timings != null || (!begin && status == "busy")) {
        val startNs = SystemClock.elapsedRealtimeNanos()
        val summary = callback(begin)
        probe.put("callbackNs", SystemClock.elapsedRealtimeNanos() - startNs)
        summary?.let { result.put("callback", JSONObject(it)) }
    }
    if (state != null && state.voiceSettings.isNotEmpty()) {
        result.put("follow", state.settings.follow)
        val json = Json { encodeDefaults = true }
        val lfos = json.encodeToString(ListSerializer(SharedLfo.serializer()), state.performance.lfos)
        val tracks = json.encodeToString(ListSerializer(TrackSettings.serializer()), state.performance.tracks)
        val sends = JSONArray()
        for (voice in state.voiceSends) {
            sends.put(
                JSONObject()
                    .put("delay", voice.delay)
                    .put("reverb", voice.reverb)
                    .put("sat", voice.saturation)
                    .put("modal", voice.modal)
            )
        }
        result.put(
            "state",
            JSONObject()
                .put("workload", benchmarkWorkload(state, json))
                .put("title", state.title)
                .put("bank", state.bank)
                .put("playing", state.isPlaying)
                .put("tempo", state.tempo.value)
                .put("swing", state.swing.value)
                .put("steps", state.steps.value)
                .put("sequence", JSONArray(state.sequence))
                .put("tracks", JSONArray(tracks))
                .put("muted", JSONArray(state.mutedChannels.sorted()))
                .put("bypassedEffects", state.bypassedEffects)
                .put("effects", JSONObject(json.encodeToString(Effects.serializer(), state.effects)))
                .put("sends", sends)
                .put("lfos", JSONArray(lfos))
        )
    }
    if (!begin && timings != null) {
        val stages = JSONObject()
        stageNames.forEachIndexed { index, name ->
            val offset = index * 6
            val count = timings[offset]
            val stage = JSONObject()
                .put("count", count)
                .put("totalNs", timings[offset + 1])
            if (count > 0) {
                stage.put("meanUs", timings[offset + 1] / 1000.0 / count)
                    .put("maxUs", timings[offset + 2] / 1000.0)
                    .put("p95Us", timings[offset + 3].takeIf { it >= 0 })
                    .put("p99Us", timings[offset + 4].takeIf { it >= 0 })
                    .put("overflowCount", timings[offset + 5])
            }
            stages.put(name, stage)
        }
        result.put("stages", stages)
    }
    // Keep the original close counters even when a busy DSP dump needs a retry.
    // This second reading bounds snapshot construction, excluding final printing.
    result.put("probe", probe.runtimeCounters())
    writer.println("DMACH_BENCH $result")
}

internal fun benchmarkWorkload(state: ViewState, json: Json): JSONObject {
    val performance = state.performance
    val voices = JSONArray()
    for (voice in state.voiceSettings) {
        val controls = JSONArray()
        for (setting in voice) {
            controls.put(JSONArray(listOf(setting.hIndex, setting.vIndex, setting.x, setting.y)))
        }
        voices.put(controls)
    }
    return JSONObject()
        .put("version", 2)
        .put("voices", voices)
        .put("pans", JSONArray(state.voicePans.map { it.value }))
        .put("expression", JSONObject(json.encodeToString(StepExpression.serializer(), performance.expression)))
        .put("bass", JSONArray(performance.bass.values))
        .put("poly", JSONArray(performance.synth.values))
        .put("fallbackNote", performance.synth.lastNote)
        .put("polyphony", if (state.settings.fourNoteSynth) 4 else 8)
}
