package atrapos.dmach.data

@JvmInline
value class Steps(
    val value: Int
) {
    fun canDeletePage(page: Int): Boolean {
        val last = (value - 1) / Patch.PAGE_STEPS
        return if (last == 0) page == 0 else page in 1..last
    }

    fun expandedForLane(length: Int?): Steps {
        if (length == null || length <= value) return this
        return Steps(((length - 1) / Patch.PAGE_STEPS + 1) * Patch.PAGE_STEPS)
    }
}
