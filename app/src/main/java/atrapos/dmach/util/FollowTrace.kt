package atrapos.dmach.util

import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window
import atrapos.dmach.BuildConfig
import java.io.PrintWriter
import java.util.function.LongSupplier

// Activity dumps, Compose and the frame listener all run on the main thread.
// Use monotonic nanoseconds throughout. Callback delivery can lag the measured frame.
internal class FollowTrace private constructor(
    private val window: Window,
    private val counters: Work?
) : Window.OnFrameMetricsAvailableListener {
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { stop(window) }
    private val frames = LongArray(12_000 * STRIDE)
    private val events = LongArray(4096 * 3)
    private var frameIndex = 0
    private var eventIndex = 0
    private var dropped = 0
    private var overflow = 0
    private var lastPage = -1

    fun playhead(page: Int, frameNs: Long) {
        if (page == lastPage) return
        lastPage = page
        mark(Event.BOUNDARY, page, frameNs)
        mark(Event.OBSERVED, page)
    }

    enum class Event {
        BOUNDARY,
        OBSERVED,
        SELECT,
        GRID,
        COMPOSE,
        COLUMNS,
        BUILT,
        RETURNED,
        COMMIT,
        MEASURE,
        MEASURED
    }

    fun mark(event: Event, page: Int, timeNs: Long = System.nanoTime()) {
        counters?.mark(event, timeNs, page)
        if (eventIndex == events.size) {
            overflow++
            return
        }
        events[eventIndex++] = event.ordinal.toLong()
        events[eventIndex++] = page.toLong()
        events[eventIndex++] = timeNs
    }

    override fun onFrameMetricsAvailable(window: Window, metrics: FrameMetrics, dropCountSinceLastInvocation: Int) {
        dropped += dropCountSinceLastInvocation
        if (frameIndex == frames.size) {
            overflow++
            return
        }
        val intended = metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
        if (counters != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val gpu = metrics.getMetric(FrameMetrics.GPU_DURATION)
            if (gpu >= 0L) counters.gpuFrame.record(intended, gpu, 1)
        }
        frames[frameIndex++] = intended
        frames[frameIndex++] = metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP)
        frames[frameIndex++] = metrics.getMetric(FrameMetrics.ANIMATION_DURATION)
        frames[frameIndex++] = metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION)
        frames[frameIndex++] = metrics.getMetric(FrameMetrics.DRAW_DURATION)
        frames[frameIndex++] = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
    }

    private fun write(writer: PrintWriter) {
        counters?.write(writer)
        writer.println(
            "DMACH_FOLLOW frames=${frameIndex / STRIDE} events=${eventIndex / 3} dropped=$dropped overflow=$overflow"
        )
        for (i in 0 until eventIndex step 3) {
            writer.println("${Event.entries[events[i].toInt()]},${events[i + 1]},${events[i + 2]}")
        }
        writer.println("intendedNs,vsyncNs,animationNs,layoutNs,drawNs,totalNs")
        for (i in 0 until frameIndex step STRIDE) {
            writer.println(
                "${frames[i]},${frames[i + 1]},${frames[i + 2]},${frames[i + 3]},${frames[i + 4]},${frames[i + 5]}"
            )
        }
        writer.println("DMACH_FOLLOW_END")
    }

    // Optional main-thread counters. No per-frame records or Compose state.
    // Scopes can overlap, so their times must not be added together.
    class Work(
        private val semanticsClock: LongSupplier = LongSupplier { System.nanoTime() }
    ) {
        private val timers = mutableListOf<Timer>()
        private var observations = 0
        private var crossingNs = 0L

        fun observe(timeNs: Long) {
            observations++
            crossingNs = timeNs
        }

        inner class Timer(
            private val name: String
        ) {
            private var startNs = 0L
            private var calls = 0
            private var totalNs = 0L
            private var maxNs = 0L
            private var nearCalls = 0
            private var nearNs = 0L
            private var units = 0L

            fun start(): Timer {
                startNs = System.nanoTime()
                return this
            }

            fun end(count: Int = 1) {
                record(startNs, System.nanoTime() - startNs, count)
            }

            fun hit() = record(System.nanoTime(), 0L, 1)

            fun record(start: Long, elapsed: Long, count: Int) {
                calls++
                totalNs += elapsed
                maxNs = maxOf(maxNs, elapsed)
                units += count
                if (observations in 2..15 && start - crossingNs in 0L until 150_000_000L) {
                    nearCalls++
                    nearNs += elapsed
                }
            }

            fun write(writer: PrintWriter) {
                writer.println("DMACH_WORK $name $calls $totalNs $maxNs $nearCalls $nearNs $units")
            }
        }

        private fun timer(name: String) = Timer(name).also { timers.add(it) }

        // Use the same wall-clock origin for both counters' crossing windows.
        // Thread CPU includes other main-thread work between the two markers.
        inner class TimedScope(
            name: String
        ) {
            private val wall = timer(name)
            private val cpu = timer("${name}Cpu")
            private var startNs = -1L
            private var cpuNs = 0L

            fun start(now: Long = System.nanoTime()): TimedScope {
                startNs = now
                cpuNs = Debug.threadCpuTimeNanos()
                return this
            }

            fun end(now: Long = System.nanoTime()) {
                if (startNs < 0L) return
                val finish = Debug.threadCpuTimeNanos()
                wall.record(startNs, now - startNs, 1)
                if (cpuNs >= 0L && finish >= cpuNs) cpu.record(startNs, finish - cpuNs, 1)
                startNs = -1L
            }
        }

        private val selection = TimedScope("selectGrid")
        private val columns = TimedScope("columns")
        private val commit = TimedScope("returnCommit")
        val cells = TimedScope("cellNodes")

        // Checkpoint spans are inclusive of any other main-thread work in between.
        // Reject out-of-order samples instead of attributing time to the wrong span.
        private val spans = arrayOf(
            TimedScope("returnRootStart"),
            TimedScope("rootUpdate"),
            TimedScope("rootFirst"),
            TimedScope("firstLast"),
            TimedScope("lastRemember"),
            TimedScope("rememberCommit")
        )
        private var span = -1
        private var composedPage = -1
        private var returnedPage = -1
        private val invalidOrder = timer("invalidCommitOrder")
        private val semanticsInside = timer("semanticsInside")
        private val semanticsOutside = timer("semanticsOutside")
        private val semanticsBeforeRoot = timer("semanticsBeforeRoot")
        private val semanticsInRoot = timer("semanticsInRoot")
        private val semanticsAfterRoot = timer("semanticsAfterRoot")
        private val returnToSemantics = timer("returnToSemantics")
        private val semanticsWindow = timer("semanticsWindow")
        private val semanticsToCommit = timer("semanticsToCommit")
        private val semanticsRecorder = timer("semanticsRecorder")
        private val semanticsBetween = timer("semanticsBetween")
        private val semanticsVisibility = timer("semanticsVisibility")
        private var returnedNs = 0L
        private var firstSemanticsNs = -1L
        private var lastSemanticsNs = 0L
        private var lastRecorderNs = 0L
        private val buttonInside = timer("buttonInside")

        // The callbacks may run on either side of a modifier update. Measure the
        // enclosing window separately from the sum of the callback bodies.
        fun recordSemantics(entry: Long, start: Long) {
            val end = semanticsClock.asLong
            if (span < 0) {
                semanticsOutside.record(start, end - start, 1)
                return
            }
            // Only adjacent visible bodies contribute gaps. Leave the first visibility
            // check and final recorder outside the window, as in the original trace.
            if (firstSemanticsNs < 0) {
                firstSemanticsNs = start
            } else {
                semanticsRecorder.record(lastSemanticsNs, lastRecorderNs - lastSemanticsNs, 1)
                semanticsBetween.record(lastRecorderNs, entry - lastRecorderNs, 1)
                semanticsVisibility.record(entry, start - entry, 1)
            }
            lastSemanticsNs = end
            semanticsInside.record(start, end - start, 1)
            val phase = when (span) {
                Checkpoint.ROOT_START.ordinal -> semanticsBeforeRoot
                Checkpoint.ROOT.ordinal -> semanticsInRoot
                else -> semanticsAfterRoot
            }
            phase.record(start, end - start, 1)
            lastRecorderNs = semanticsClock.asLong
        }

        fun buttonStart(index: Int): TimedScope {
            if (span >= 0) buttonInside.hit()
            return button[index].start()
        }

        enum class Checkpoint { ROOT_START, ROOT, FIRST, LAST, REMEMBERED, COMMIT }

        fun checkpoint(point: Checkpoint, now: Long = System.nanoTime()) {
            if (span < 0) return
            if (point.ordinal != span) {
                invalidOrder.record(now, 0L, 1)
                span = -1
                return
            }
            spans[span].end(now)
            span++
            if (span == spans.size) span = -1 else spans[span].start(now)
        }

        fun mark(event: Event, now: Long, page: Int = 0) {
            when (event) {
                Event.OBSERVED -> observe(now)
                Event.SELECT -> selection.start(now)
                Event.GRID -> selection.end(now)
                Event.COMPOSE -> {
                    composedPage = page
                    returnedPage = -1
                    span = -1
                }
                Event.COLUMNS -> columns.start(now)
                Event.BUILT -> columns.end(now)
                Event.RETURNED -> {
                    // The parent also returns when Compose skips the grid and queues no SideEffect.
                    returnedPage = composedPage
                    composedPage = -1
                    if (returnedPage != page) {
                        returnedPage = -1
                        span = -1
                        return
                    }
                    commit.start(now)
                    returnedNs = now
                    firstSemanticsNs = -1L
                    span = 0
                    spans[span].start(now)
                }
                Event.COMMIT -> {
                    composedPage = -1
                    val matches = returnedPage == page
                    returnedPage = -1
                    if (!matches) {
                        span = -1
                        return
                    }
                    commit.end(now)
                    if (span == Checkpoint.COMMIT.ordinal && firstSemanticsNs >= 0) {
                        returnToSemantics.record(returnedNs, firstSemanticsNs - returnedNs, 1)
                        semanticsWindow.record(firstSemanticsNs, lastSemanticsNs - firstSemanticsNs, 1)
                        semanticsToCommit.record(lastSemanticsNs, now - lastSemanticsNs, 1)
                    }
                    checkpoint(Checkpoint.COMMIT, now)
                }
                else -> Unit
            }
        }

        val machine = timer("machine")
        val editor = timer("editor")
        val rail = timer("rail")
        val button = Array(4) { TimedScope("button$it") }
        val geometry = Array(4) { timer("geometry$it") }
        val preview = Array(4) { timer("preview$it") }
        val previewBase = timer("previewBase")
        val fades = timer("fades")
        val base = timer("base")
        val lights = timer("lights")
        val gpuFrame = timer("gpuFrame")
        val masks = timer("masks")
        val focusMasks = timer("focusMasks")
        val revealMasks = timer("revealMasks")
        val coveredColumns = timer("coveredColumns")
        val clippedWithoutLight = timer("clippedWithoutLight")
        val editBase = timer("editBase")
        val previewLevels = timer("previewLevels")
        val gridMeasure = timer("gridMeasure")
        val columnMeasure = timer("columnMeasure")

        fun write(writer: PrintWriter) {
            for (timer in timers) timer.write(writer)
        }
    }

    companion object {
        private const val STRIDE = 6
        var active: FollowTrace? = null
            private set
        val work: Work? get() = if (BuildConfig.DEBUG) active?.counters else null

        fun begin(window: Window, writer: PrintWriter, measureWork: Boolean = false) {
            if (active != null) {
                writer.println("DMACH_FOLLOW busy")
                return
            }
            val trace = FollowTrace(window, if (measureWork) Work() else null)
            window.addOnFrameMetricsAvailableListener(trace, trace.handler)
            active = trace
            trace.handler.postDelayed(trace.timeout, 90_000L)
            writer.println("DMACH_FOLLOW started")
        }

        fun stop(window: Window, writer: PrintWriter? = null) {
            val trace = active
            if (trace == null || trace.window !== window) {
                writer?.println("DMACH_FOLLOW inactive")
                return
            }
            active = null
            trace.handler.removeCallbacks(trace.timeout)
            window.removeOnFrameMetricsAvailableListener(trace)
            if (writer != null) trace.write(writer)
        }
    }
}
