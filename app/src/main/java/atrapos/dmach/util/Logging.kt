package atrapos.dmach.util

import android.util.Log
import atrapos.dmach.BuildConfig
import atrapos.dmach.data.Patch

fun logSequence(tag: String, sequence: List<Int>) {
    if (!BuildConfig.DEBUG || !BuildConfig.SEQUENCE_DIAGNOSTICS) return
    val names = arrayOf("BD", "SD", "CLP", "TOM", "COW", "HH", "BAS", "SYN")
    for (channel in 0 until Patch.CHANNELS) {
        Log.d(
            tag,
            buildString {
                append('|').append(names[channel]).append('|')
                val mask = Patch.sequenceMask(channel)
                for (step in 0 until Patch.STEPS) {
                    append(if (sequence[Patch.sequenceIndex(channel, step)] and mask != 0) "◼" else "◻")
                    if ((step + 1) % 4 == 0) append('|')
                }
            }
        )
    }
}

fun logError(tag: String, message: String, error: Throwable) {
    if (BuildConfig.DEBUG) {
        Log.e(tag, message, error)
    }
}
