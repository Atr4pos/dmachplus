package atrapos.dmach.data

@JvmInline
value class Steps(
    val value: Int
) {
    fun expandedForLane(length: Int?): Steps {
        if (length == null || length <= value) return this
        return Steps(((length - 1) / Patch.PAGE_STEPS + 1) * Patch.PAGE_STEPS)
    }
}
