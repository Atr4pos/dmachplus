package atrapos.dmach.util

import android.os.SystemClock
import android.util.Log
import atrapos.dmach.BuildConfig
import java.util.concurrent.ConcurrentHashMap

/** Diagnostic APK only; never called by the audio callback. */
object StartupDiagnostics {
    val enabled = BuildConfig.DEBUG && BuildConfig.STARTUP_DIAGNOSTICS
    private val seen by lazy { ConcurrentHashMap.newKeySet<String>() }

    fun event(stage: String) {
        if (enabled) {
            Log.i("DMachStartup", "t=${SystemClock.uptimeMillis()} thread=${Thread.currentThread().name} $stage")
        }
    }

    fun once(stage: String) {
        if (enabled && seen.add(stage)) event(stage)
    }
}
