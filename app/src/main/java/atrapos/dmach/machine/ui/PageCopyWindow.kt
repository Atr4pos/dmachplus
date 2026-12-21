package atrapos.dmach.machine.ui

import atrapos.dmach.data.StepExpression
import atrapos.dmach.machine.state.ChangeSequenceAction
import kotlinx.collections.immutable.PersistentList

internal data class PageCopyWindow(
    val source: Int,
    val startedAtMillis: Long,
    val pendingPages: Set<Int>,
    private val sequence: PersistentList<Int>,
    private val expression: StepExpression
) {
    fun isActive(nowMillis: Long): Boolean = nowMillis - startedAtMillis in 0 until DURATION_MILLIS

    fun canPaste(page: Int, nowMillis: Long): Boolean = isActive(nowMillis) && page in pendingPages

    fun paste(page: Int) = ChangeSequenceAction.Paste(sequence, expression, source, page)

    fun pasted(page: Int): PageCopyWindow = copy(pendingPages = pendingPages - page)

    companion object {
        const val DURATION_MILLIS = 5000L
        const val SOURCE_PULSE_MILLIS = 1000

        fun start(
            source: Int,
            pageCount: Int,
            nowMillis: Long,
            sequence: PersistentList<Int>,
            expression: StepExpression
        ): PageCopyWindow? {
            if (pageCount <= 1) return null
            val pending = (0 until pageCount).filter { it != source }.toSet()
            return PageCopyWindow(source, nowMillis, pending, sequence, expression)
        }
    }
}
