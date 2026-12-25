package atrapos.dmach.data

@JvmInline
value class Tempo(
    val value: Int
) {
    companion object {
        const val MAX = 420

        fun bounded(value: Int) = Tempo(value.coerceIn(1, MAX))
    }
}
