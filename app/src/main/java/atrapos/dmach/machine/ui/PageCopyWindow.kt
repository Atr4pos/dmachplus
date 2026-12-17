package atrapos.dmach.machine.ui

internal data class PageCopyWindow(
    val source: Int,
    val startedAtMillis: Long,
    val pendingPages: Set<Int>
) {
    fun isActive(nowMillis: Long): Boolean = nowMillis - startedAtMillis in 0 until DURATION_MILLIS

    fun canPaste(page: Int, nowMillis: Long): Boolean = isActive(nowMillis) && page in pendingPages

    fun pasted(page: Int): PageCopyWindow = copy(pendingPages = pendingPages - page)

    companion object {
        const val DURATION_MILLIS = 5000L
        const val SOURCE_PULSE_MILLIS = 1000

        fun start(source: Int, pageCount: Int, nowMillis: Long): PageCopyWindow? =
            if (pageCount > 1) {
                PageCopyWindow(source, nowMillis, (0 until pageCount).filter { it != source }.toSet())
            } else {
                null
            }
    }
}
