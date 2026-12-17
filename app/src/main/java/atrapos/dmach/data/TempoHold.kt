package atrapos.dmach.data

object TempoHold {
    fun step(heldMs: Long): Int = when {
        heldMs >= 5000 -> 10
        heldMs >= 3000 -> 5
        heldMs >= 1500 -> 2
        else -> 1
    }
}
