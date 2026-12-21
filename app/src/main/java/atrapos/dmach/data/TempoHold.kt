package atrapos.dmach.data

object TempoHold {
    const val TAP_LIMIT_MS = 300L

    // Total change for one press. Integrate 6 + 3t² units/s, then hold the peak rate.
    fun change(heldMs: Long, tempo: Boolean): Int {
        if (heldMs <= TAP_LIMIT_MS) return 1
        val seconds = (heldMs - TAP_LIMIT_MS) / 1000.0
        val ramp = seconds.coerceAtMost(if (tempo) 5.0 else 2.0)
        val rate = 6 + 3 * ramp * ramp
        val repeated = 6 * ramp + ramp * ramp * ramp + rate * (seconds - ramp)
        return 2 + repeated.toInt()
    }
}
