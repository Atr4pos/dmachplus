package atrapos.dmach.util

import android.os.Build
import android.os.SystemClock
import android.util.Log
import atrapos.dmach.BuildConfig
import java.util.concurrent.ConcurrentHashMap

/** Diagnostic APK only; never called by the audio callback. */
object StartupDiagnostics {
    // Plain JVM tests have SDK_INT zero and no Android clock or log implementation.
    val enabled = BuildConfig.DEBUG && BuildConfig.STARTUP_DIAGNOSTICS && Build.VERSION.SDK_INT > 0
    private val seen by lazy { ConcurrentHashMap.newKeySet<String>() }

    // Clicks run on the main thread. Carry the immutable attempt through the
    // action queue and delayed focus instead of looking up the latest click.
    private var nextClick = 0

    class PlayAttempt {
        val id = ++nextClick

        fun log(stage: String) = event("transport id=$id $stage")
    }

    interface Traced {
        val attempt: PlayAttempt?
    }

    // The stream mutex serializes live Play. Count only actual native marks,
    // including failed bangs. CallbackTrace reserves phases 1 and 2 for them.
    var playMarks = 0
        private set

    fun markedPlay() {
        playMarks++
    }

    inline fun traceBang(attempt: PlayAttempt?, send: () -> Unit) {
        if (attempt == null) return send()
        attempt.log("bang.begin")
        val previous = playMarks
        try {
            send()
        } finally {
            val phase = when {
                playMarks == previous -> "missing"
                playMarks <= 2 -> playMarks.toString()
                else -> "full"
            }
            attempt.log("bang.phase=$phase")
        }
    }

    fun event(stage: String) {
        if (enabled) {
            Log.i("DMachStartup", "t=${SystemClock.uptimeMillis()} thread=${Thread.currentThread().name} $stage")
        }
    }

    inline fun <T> timed(stage: String, block: () -> T): T {
        if (!enabled) return block()
        val start = System.nanoTime()
        try {
            return block()
        } finally {
            event("$stage elapsedNs=${System.nanoTime() - start}")
        }
    }

    fun once(stage: String) {
        if (enabled && seen.add(stage)) event(stage)
    }
}
