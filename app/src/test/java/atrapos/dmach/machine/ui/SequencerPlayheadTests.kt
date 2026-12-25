package atrapos.dmach.machine.ui

import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Patch.Companion.CHANNELS
import atrapos.dmach.data.Patch.Companion.PAGE_STEPS
import atrapos.dmach.data.StepExpression
import atrapos.dmach.data.Steps
import atrapos.dmach.data.TrackSettings
import atrapos.dmach.settings.ThemeChoice
import atrapos.dmach.util.FollowTrace
import com.google.common.truth.Truth.assertThat
import java.io.PrintWriter
import java.io.StringWriter
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.P])
class SequencerPlayheadTests {
    @Test
    fun followReusesLabelsAndRetiredCellActionsCannotEditTheGrid() {
        withComposeActivity { activity ->
            val sequenceId = mutableIntStateOf(1)
            val length = mutableIntStateOf(64)
            val page = mutableIntStateOf(0)
            val muted = mutableStateOf(persistentSetOf<Int>())
            val laneLength = mutableIntStateOf(64)
            val covered = mutableStateOf(false)
            val edits = mutableListOf<Int>()
            val targets = mutableListOf<Pair<Int, Int>>()
            var root: RootForTest? = null
            var displayedId = 0
            activity.setContent(parent = recomposer) {
                root = LocalView.current as RootForTest
                val id = sequenceId.intValue
                SideEffect { displayedId = id }
                StepSequencer(
                    sequenceId = id,
                    covered = covered.value,
                    sequence = Patch.EMPTY_SEQUENCE,
                    sequenceLength = Steps(length.intValue),
                    committedSteps = Steps(64),
                    laneLengths = LaneLengths.from(List(CHANNELS) { TrackSettings() }, Steps(laneLength.intValue)),
                    mutedChannels = muted.value,
                    staticHighlight = true,
                    page = page.intValue,
                    playhead = null,
                    controls = null,
                    editor = StepEditorState(),
                    onSequenceChange = { _, _ -> edits.add(id) },
                    onKeyboardTap = { channel, step, _ -> targets.add(channel to step) }
                )
            }
            fun cells(label: String) =
                root?.semanticsOwner?.getAllSemanticsNodes(mergingEnabled = false).orEmpty().filter {
                    it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(label)
                }
            fun cell(label: String): SemanticsNode {
                awaitComposeFrame(label) { cells(label).isNotEmpty() }
                return cells(label).single()
            }
            fun click(channel: Int, step: Int = 0): () -> Boolean {
                val label = stepDescription(channel, step, muted = false, outsideLane = false)
                return requireNotNull(cell(label).config[SemanticsActions.OnClick].action)
            }
            val first = cell("KICK step 1").config[SemanticsProperties.ContentDescription].single()
            val previousPage = click(0)
            for (next in listOf(1, 2, 3, 0)) {
                page.intValue = next
                cell("POLY step ${(next + 1) * PAGE_STEPS}")
                if (next != 0) assertThat(previousPage()).isFalse()
            }
            val revisited = cell("KICK step 1").config[SemanticsProperties.ContentDescription].single()
            assertThat(revisited).isSameInstanceAs(first)
            muted.value = persistentSetOf(7)
            cell("POLY step 16, muted")
            laneLength.intValue = 15
            cell("POLY step 16, muted, outside lane length")
            muted.value = persistentSetOf()
            laneLength.intValue = 64
            cell("POLY step 16")
            val retained = click(0)
            val oldBass = click(6)
            sequenceId.intValue = 2
            awaitComposeFrame("sequence 2") { displayedId == 2 }
            val current = click(0)
            assertThat(current).isNotSameInstanceAs(retained)
            assertThat(retained()).isFalse()
            assertThat(oldBass()).isFalse()
            assertThat(edits).isEmpty()
            assertThat(current()).isTrue()
            assertThat(edits).containsExactly(2)
            val lastPoly = click(7, 15)
            length.intValue = 1
            awaitComposeFrame("disabled POLY step 16") {
                cells("POLY step 16").singleOrNull()?.config?.contains(SemanticsProperties.Disabled) == true
            }
            assertThat(lastPoly()).isFalse()
            assertThat(targets).isEmpty()
            val firstPoly = click(7)
            assertThat(firstPoly()).isTrue()
            covered.value = true
            awaitComposeFrame("covered grid") { cells("POLY step 1").isEmpty() }
            assertThat(firstPoly()).isFalse()
            assertThat(targets).containsExactly(7 to 0)
        }
    }

    @Test
    fun workCountersSeparateTheFourteenInteriorCrossingsWithoutCountingTheInitialPage() {
        val work = FollowTrace.Work()
        repeat(16) { i ->
            val now = i * 4_000_000_000L
            work.observe(now)
            work.lights.record(now + 149_999_999L, 10L, 2)
            work.lights.record(now + 150_000_000L, 20L, 0)
        }
        val output = StringWriter()
        work.write(PrintWriter(output))
        val rows = output.toString().lines()
        assertThat(rows).contains("DMACH_WORK lights 32 480 20 14 140 32")
        assertThat(rows).contains("DMACH_WORK gpuFrame 0 0 0 0 0 0")
    }

    @Test
    fun pairedCountersUseTheOpeningMarkerAndIgnoreUnmatchedEnds() {
        val work = FollowTrace.Work()
        work.observe(0L)
        work.observe(4_000_000_000L)
        work.mark(FollowTrace.Event.GRID, 4_000_000_001L)
        work.mark(FollowTrace.Event.SELECT, 4_149_999_990L)
        work.mark(FollowTrace.Event.GRID, 4_150_000_010L)
        work.mark(FollowTrace.Event.GRID, 4_150_000_020L)
        val output = StringWriter()
        work.write(PrintWriter(output))
        val rows = output.toString().lines()
        assertThat(rows).contains("DMACH_WORK selectGrid 1 20 20 1 20 1")
        val cpu = rows.single { it.startsWith("DMACH_WORK selectGridCpu ") }.split(" ")
        assertThat(cpu[2]).isEqualTo("1")
        assertThat(cpu[5]).isEqualTo("1")
    }

    @Test
    fun skippedGridReturnsDoNotOpenOrReuseCommitSpans() {
        val work = FollowTrace.Work { 150L }
        work.mark(FollowTrace.Event.RETURNED, 100L, 1)
        work.buttonStart(0).end()
        work.recordSemantics(110L, 120L)
        work.mark(FollowTrace.Event.COMPOSE, 200L, 2)
        work.mark(FollowTrace.Event.RETURNED, 210L, 1)
        work.buttonStart(1).end()
        work.mark(FollowTrace.Event.RETURNED, 220L, 2)
        work.buttonStart(2).end()
        work.mark(FollowTrace.Event.COMPOSE, 300L, 3)
        work.mark(FollowTrace.Event.RETURNED, 310L, 3)
        work.mark(FollowTrace.Event.COMMIT, 320L, 1)
        work.buttonStart(3).end()
        work.mark(FollowTrace.Event.COMPOSE, 400L, 1)
        work.mark(FollowTrace.Event.RETURNED, 410L, 1)
        work.buttonStart(0).end()
        FollowTrace.Work.Checkpoint.entries.dropLast(1).forEachIndexed { index, point ->
            work.checkpoint(point, 411L + index)
        }
        work.mark(FollowTrace.Event.COMMIT, 420L, 1)
        work.mark(FollowTrace.Event.RETURNED, 430L, 1)
        work.buttonStart(0).end()
        val output = StringWriter()
        work.write(PrintWriter(output))
        val rows = output.toString().lines()
        assertThat(rows).contains("DMACH_WORK buttonInside 1 0 0 0 0 1")
        assertThat(rows).contains("DMACH_WORK semanticsOutside 1 30 30 0 0 1")
        assertThat(rows).contains("DMACH_WORK semanticsInside 0 0 0 0 0 0")
        assertThat(rows).contains("DMACH_WORK returnCommit 1 10 10 0 0 1")
        assertThat(rows).contains("DMACH_WORK invalidCommitOrder 0 0 0 0 0 0")
    }

    @Test
    fun commitMarkersSplitTheReturnIntervalAndFlagMissingUpdates() {
        val start = 4_000_000_000L
        // Body end and recorder end per cell. Outside the commit only the body is timed.
        val times = listOf(2, 3, 8, 9, 13, 14, 27, 31, 32).iterator()
        val work = FollowTrace.Work { start + times.next() }
        work.observe(0L)
        work.observe(start)
        work.mark(FollowTrace.Event.COMPOSE, start - 1)
        work.mark(FollowTrace.Event.RETURNED, start)
        work.recordSemantics(start, start + 1)
        work.checkpoint(FollowTrace.Work.Checkpoint.ROOT_START, start + 4)
        work.recordSemantics(start + 4, start + 5)
        work.checkpoint(FollowTrace.Work.Checkpoint.ROOT, start + 10)
        work.recordSemantics(start + 10, start + 11)
        work.checkpoint(FollowTrace.Work.Checkpoint.FIRST, start + 14)
        work.checkpoint(FollowTrace.Work.Checkpoint.LAST, start + 17)
        work.checkpoint(FollowTrace.Work.Checkpoint.REMEMBERED, start + 23)
        work.mark(FollowTrace.Event.COMMIT, start + 24)
        work.recordSemantics(start + 24, start + 25)
        work.mark(FollowTrace.Event.COMPOSE, start + 29)
        work.mark(FollowTrace.Event.RETURNED, start + 30)
        work.recordSemantics(start + 30, start + 30)
        work.checkpoint(FollowTrace.Work.Checkpoint.LAST, start + 32)
        work.mark(FollowTrace.Event.COMMIT, start + 35)
        val output = StringWriter()
        work.write(PrintWriter(output))
        val rows = output.toString().lines()
        assertThat(rows).contains("DMACH_WORK returnRootStart 1 4 4 1 4 1")
        assertThat(rows).contains("DMACH_WORK rootUpdate 1 6 6 1 6 1")
        assertThat(rows).contains("DMACH_WORK rootFirst 1 4 4 1 4 1")
        assertThat(rows).contains("DMACH_WORK firstLast 1 3 3 1 3 1")
        assertThat(rows).contains("DMACH_WORK lastRemember 1 6 6 1 6 1")
        assertThat(rows).contains("DMACH_WORK rememberCommit 1 1 1 1 1 1")
        assertThat(rows).contains("DMACH_WORK invalidCommitOrder 1 0 0 1 0 1")
        assertThat(rows).contains("DMACH_WORK semanticsInside 4 7 3 4 7 4")
        assertThat(rows).contains("DMACH_WORK semanticsBeforeRoot 2 2 1 2 2 2")
        assertThat(rows).contains("DMACH_WORK semanticsInRoot 1 3 3 1 3 1")
        assertThat(rows).contains("DMACH_WORK semanticsAfterRoot 1 2 2 1 2 1")
        assertThat(rows).contains("DMACH_WORK returnToSemantics 1 1 1 1 1 1")
        assertThat(rows).contains("DMACH_WORK semanticsWindow 1 12 12 1 12 1")
        assertThat(rows).contains("DMACH_WORK semanticsRecorder 2 2 1 2 2 2")
        assertThat(rows).contains("DMACH_WORK semanticsBetween 2 2 1 2 2 2")
        assertThat(rows).contains("DMACH_WORK semanticsVisibility 2 2 1 2 2 2")
        assertThat(rows).contains("DMACH_WORK semanticsToCommit 1 11 11 1 11 1")
        assertThat(rows).contains("DMACH_WORK semanticsOutside 1 2 2 1 2 1")
    }

    @Test
    fun aCommitWithoutVisibleCellsDoesNotReusePreviousSemanticsTimes() {
        val work = FollowTrace.Work { 105L }
        work.observe(0L)
        work.observe(100L)
        for (start in listOf(100L, 200L)) {
            work.mark(FollowTrace.Event.COMPOSE, start - 1)
            work.mark(FollowTrace.Event.RETURNED, start)
            if (start == 100L) work.recordSemantics(start + 1, start + 2)
            work.checkpoint(FollowTrace.Work.Checkpoint.ROOT_START, start + 6)
            work.checkpoint(FollowTrace.Work.Checkpoint.ROOT, start + 7)
            work.checkpoint(FollowTrace.Work.Checkpoint.FIRST, start + 8)
            work.checkpoint(FollowTrace.Work.Checkpoint.LAST, start + 9)
            work.checkpoint(FollowTrace.Work.Checkpoint.REMEMBERED, start + 10)
            work.mark(FollowTrace.Event.COMMIT, start + 11)
        }
        val output = StringWriter()
        work.write(PrintWriter(output))
        val rows = output.toString().lines()
        assertThat(rows).contains("DMACH_WORK returnCommit 2 22 11 2 22 2")
        assertThat(rows).contains("DMACH_WORK returnToSemantics 1 2 2 1 2 1")
        assertThat(rows).contains("DMACH_WORK semanticsWindow 1 3 3 1 3 1")
        assertThat(rows).contains("DMACH_WORK semanticsToCommit 1 6 6 1 6 1")
        assertThat(rows).contains("DMACH_WORK semanticsBetween 0 0 0 0 0 0")
    }

    @Test
    fun visibleCellGapsExcludeTheFirstCheckAndLastRecorderOfEachPage() {
        val times = listOf(120L, 123L, 150L, 158L, 220L, 223L, 250L, 258L).iterator()
        val work = FollowTrace.Work { times.next() }
        work.observe(0L)
        work.observe(100L)
        for (start in listOf(100L, 200L)) {
            work.mark(FollowTrace.Event.COMPOSE, start - 1)
            work.mark(FollowTrace.Event.RETURNED, start)
            work.recordSemantics(start + 2, start + 10)
            work.recordSemantics(start + 35, start + 40)
            FollowTrace.Work.Checkpoint.entries.dropLast(1).forEachIndexed { index, point ->
                work.checkpoint(point, start + 60 + index)
            }
            work.mark(FollowTrace.Event.COMMIT, start + 70)
        }
        val output = StringWriter()
        work.write(PrintWriter(output))
        val rows = output.toString().lines()
        assertThat(rows).contains("DMACH_WORK semanticsWindow 2 80 40 2 80 2")
        assertThat(rows).contains("DMACH_WORK semanticsInside 4 40 10 4 40 4")
        assertThat(rows).contains("DMACH_WORK semanticsRecorder 2 6 3 2 6 2")
        assertThat(rows).contains("DMACH_WORK semanticsBetween 2 24 12 2 24 2")
        assertThat(rows).contains("DMACH_WORK semanticsVisibility 2 10 5 2 10 2")
    }

    @Test
    fun laneAndGlowReadersCanEnterAndLeaveIndependently() {
        val head = SequencerPlayhead()
        head.step = 3
        head.updateFeedback(3L, 10L, true, 20f, showLanes = false, showGlow = false)
        assertThat(head.lanePositions).isEqualTo(0L)
        assertThat(head.glow).isEqualTo(0f)
        head.updateFeedback(3L, 15L, false, 20f, showLanes = false, showGlow = true)
        assertThat(head.glow).isEqualTo(.25f)
        head.updateFeedback(4L, 15L, true, 20f, showLanes = true, showGlow = true)
        assertThat(head.glow).isEqualTo(.5f)
        assertThat(head.laneStep(0)).isEqualTo(4)
        head.updateFeedback(5L, 1L, true, 20f, showLanes = true, showGlow = false)
        assertThat(head.laneStep(0)).isEqualTo(5)
        assertThat(head.glow).isEqualTo(0f)
        head.step = -1
        head.updateFeedback(6L, 0L, true, 20f, showLanes = false, showGlow = true)
        assertThat(head.lanePositions).isEqualTo(0L)
        assertThat(head.glow).isEqualTo(0f)
    }

    @Test
    fun laneLengthsIgnoreMixerChangesAndFollowOverridesAndGlobalLength() {
        val tracks = List(CHANNELS) { TrackSettings(lengthOverride = if (it == 0) null else it * 8) }
        val original = LaneLengths.from(tracks, Steps(64))
        assertThat(original[0]).isEqualTo(64)
        for (channel in 1 until CHANNELS) assertThat(original[channel]).isEqualTo(channel * 8)
        val edited = tracks.map { it.copy(volume = .25f, ratchetArmed = true) }
        assertThat(LaneLengths.from(edited, Steps(64))).isEqualTo(original)
        val shorter = LaneLengths.from(edited, Steps(16))
        assertThat(shorter[0]).isEqualTo(16)
        assertThat(shorter[1]).isEqualTo(8)
        assertThat(shorter[7]).isEqualTo(16)
        assertThat(LaneLengths.from(tracks.reversed(), Steps(64))[7]).isEqualTo(64)
    }

    @Test
    fun shortenedLaneFadesDirectlyToSavedDimmingAndReversesWithoutJumping() {
        val wheel = TrackLengthPreview(0, 16, 12)
        assertThat(wheel.dimAmount(15, SystemClock.uptimeMillis())).isEqualTo(.62f)
        wheel.moveTo(8)
        SystemClock.sleep(250L)
        val now = SystemClock.uptimeMillis()
        val midway = wheel.dimAmount(11, now)
        assertThat(midway).isWithin(.01f).of(.31f)
        wheel.moveTo(12)
        assertThat(wheel.dimAmount(11, now)).isEqualTo(midway)
        // Step 12 follows three 16 ms stagger intervals on the way back.
        assertThat(wheel.dimAmount(11, now + 250L)).isWithin(.0001f).of(midway * 48f / 250f)
        assertThat(wheel.dimAmount(11, now + 298L)).isEqualTo(0f)
    }

    @Test
    fun gridVisibilityChangesOnlyWhenWholeColumnsOrRowsAreCoveredOrRevealed() {
        val panel = QuickPanel(mutableFloatStateOf(0f), 780.dp, 84.dp, keyboardOpen = true)
        val keys = SequencerKeys()
        val pitch = Size(40f, 60f)
        val grid = visibleGridSize(pitch, 2f, panel, keys)
        val observer = SnapshotStateObserver { callback -> callback() }
        var redraws = 0
        val redraw: (Unit) -> Unit = { redraws++ }
        fun checkGrid(width: Int, height: Int, expectedRedraws: Int) {
            assertThat(redraws).isEqualTo(expectedRedraws)
            observer.observeReads(Unit, redraw) { assertThat(grid.value).isEqualTo(IntSize(width, height)) }
        }

        Snapshot.sendApplyNotifications()
        observer.start()
        try {
            checkGrid(16, 8, 0)
            Snapshot.withMutableSnapshot {
                panel.visible = quickHandleGap.value + 19.5f
                keys.height = 31.5f
            }
            checkGrid(16, 8, 0)
            Snapshot.withMutableSnapshot { panel.visible = quickHandleGap.value + 20f }
            checkGrid(15, 8, 1)
            Snapshot.withMutableSnapshot { keys.height = 32f }
            checkGrid(15, 7, 2)
            Snapshot.withMutableSnapshot {
                panel.visible = 500f
                keys.height = 300f
            }
            checkGrid(0, 0, 3)
            Snapshot.withMutableSnapshot {
                panel.visible = 0f
                keys.height = 0f
            }
            checkGrid(16, 8, 4)
        } finally {
            observer.stop()
        }
        assertThat(visibleGridSize(Size.Zero, 2f, null, null).value).isEqualTo(IntSize.Zero)
        assertThat(visibleGridSize(pitch, 2f, null, null).value).isEqualTo(IntSize(16, 8))
    }

    @Test
    fun releasedOutlineStopsInvalidatingWhileStepsStillDim() {
        val wheel = TrackLengthPreview(0, 16, 16)
        SystemClock.sleep(500L)
        wheel.moveTo(8)
        wheel.release()
        val released = SystemClock.uptimeMillis()
        val clock = mutableStateOf(released + 249L)
        val outline = observeWheelOutline(wheel, clock)
        val observer = SnapshotStateObserver { callback -> callback() }
        var redraws = 0
        val redraw: (Unit) -> Unit = { redraws++ }
        Snapshot.sendApplyNotifications()
        observer.start()
        try {
            observer.observeReads(Unit, redraw) { assertThat(outline.value).isGreaterThan(0f) }
            Snapshot.withMutableSnapshot { clock.value = released + 250L }
            assertThat(redraws).isEqualTo(1)
            observer.observeReads(Unit, redraw) { assertThat(outline.value).isEqualTo(0f) }
            val halfway = wheel.dimAmount(15, clock.value)
            Snapshot.withMutableSnapshot { clock.value = released + TrackLengthPreview.SETTLE_MS }
            assertThat(wheel.dimAmount(15, clock.value)).isGreaterThan(halfway)
            assertThat(wheel.dimAmount(15, clock.value)).isEqualTo(.62f)
            assertThat(redraws).isEqualTo(1)
        } finally {
            observer.stop()
        }
    }

    @Test
    fun previewFadesOverTheScheduledIntervalWithoutTheGridTail() {
        assertThat(previewFlash(12, 125000, true)).isEqualTo(1f)
        assertThat(previewFlash(50, 125000, false)).isEqualTo(.6f)
        assertThat(previewFlash(125, 125000, false)).isEqualTo(0f)
        assertThat(previewFlash(100, 156250, false)).isWithin(.001f).of(.36f)
        assertThat(previewFlash(100, 93750, false)).isEqualTo(0f)
        assertThat(previewFlash(0, 0, true)).isEqualTo(0f)
    }

    @Test
    fun gridTailOverlapsTheNextTickAndClearsOnStop() {
        val grid = GridFlashes()
        val last = 63L shl 42
        grid.frame(last, 1000, 1000, 70f)
        assertThat(grid.column(63) ushr 56).isEqualTo(255L)
        grid.frame(last, 1000, 1070, 70f)
        assertThat(grid.column(63) ushr 56).isEqualTo(51L)
        grid.frame(0L, 1094, 1105, 70f)
        assertThat(grid.column(63) ushr 56).isEqualTo(13L)
        assertThat(grid.column(0) ushr 56).isGreaterThan(200L)
        grid.frame(0L, 1094, 1140, 70f)
        assertThat(grid.column(63)).isEqualTo(0L)
        grid.clear()
        assertThat(grid.column(0)).isEqualTo(0L)
    }

    @Test
    fun pagePreviewsUseOnlyProgrammedVelocitiesAcrossAllVoicesAndPages() {
        var sequence = Patch.EMPTY_SEQUENCE
        var expression = StepExpression.initial()
        val expected = IntArray(Patch.STEPS) { -1 }
        assertThat(previewVelocities(sequence, expression)).isEqualTo(expected)
        val steps = listOf(0, 15, 16, 31, 32, 47, 48, 63)
        steps.forEachIndexed { channel, step ->
            sequence = sequence.set(Patch.sequenceIndex(channel, step), Patch.sequenceMask(channel))
            expression = expression.withVelocity(channel, step, channel * 10)
            expected[step] = channel * 10
        }
        assertThat(previewVelocities(sequence, expression)).isEqualTo(expected)
        sequence = sequence.set(Patch.sequenceIndex(0, 63), Patch.sequenceMask(0))
        expression = expression.withVelocity(0, 63, 100)
        assertThat(previewVelocities(sequence, expression)[63]).isEqualTo(100)
        assertThat(previewVelocities(sequence, expression.withVelocity(0, 63, 0))[63]).isEqualTo(70)
    }

    @Test
    fun allVelocityRampsStayReadableAndMatchAcrossViews() {
        val variants = ThemeChoice.entries.flatMap { listOf(it.palette(false), it.palette(true)) }.distinct()
        for (palette in variants) {
            assertThat(palette.stepLight(-1)).isEqualTo(palette.unlit)
            assertThat(palette.patternLight(-1)).isEqualTo(palette.unlit)
            assertThat(palette.stepLight(0)).isNotEqualTo(palette.unlit)
            assertThat(palette.stepLight(101)).isEqualTo(palette.stepLight(100))
            val flash = palette.stepFlash.luminance() + .05f
            assertThat(palette.stepFlash).isNotEqualTo(androidx.compose.ui.graphics.Color.White)
            assertThat(flash / (palette.unlit.luminance() + .05f)).isAtLeast(2f)
            for (velocity in 0..100) {
                val light = palette.stepLight(velocity)
                assertThat(flash / (light.luminance() + .05f)).isAtLeast(2f)
                assertThat(palette.patternLight(velocity)).isEqualTo(light)
                assertThat(stepFaceColor(true, true, 0, velocity, palette)).isEqualTo(light)
                if (velocity > 0) {
                    val previous = palette.stepLight(velocity - 1).luminance()
                    if (palette.velocity.brightens) {
                        assertThat(light.luminance()).isAtLeast(previous)
                    } else {
                        assertThat(light.luminance()).isAtMost(previous)
                    }
                }
                for (group in 0..3) {
                    val face = palette.stepFace(group * 4).luminance() + .05f
                    val dot = light.luminance() + .05f
                    assertThat(maxOf(dot / face, face / dot)).isAtLeast(3f)
                }
            }
            assertThat(stepFaceColor(true, false, 0, 0, palette)).isEqualTo(palette.stepFace(0))
        }
    }

    @Test
    fun groupedKeysStayInsideTheirOwnTouchTargets() {
        for (pitch in listOf(21f, 41.75f, 72f)) {
            for (column in 0 until PAGE_STEPS) {
                val x = stepCenterX(column, pitch)
                assertThat(x - pitch * .42f).isAtLeast(column * pitch)
                assertThat(x + pitch * .42f).isAtMost((column + 1) * pitch)
            }
            assertThat(stepCenterX(4, pitch) - stepCenterX(3, pitch)).isGreaterThan(pitch)
        }
    }

    @Test
    fun followCatchesCrossingsWhileHiddenAndAcrossOneStepFinalPages() = runBlocking {
        for (length in listOf(17, 33, 49)) {
            val head = SequencerPlayhead()
            head.step = 0
            val wait = launch(start = CoroutineStart.UNDISPATCHED) {
                head.awaitPage(length / PAGE_STEPS, length - 2, length)
            }
            assertThat(wait.isCompleted).isTrue()
            wait.cancelAndJoin()
        }
        val head = SequencerPlayhead()
        head.step = 48
        kotlinx.coroutines.withTimeout(1000L) { head.awaitPage(2, 4, 64) }
    }

    @Test
    fun followWaitSurvivesStopAndDoesNotTreatRestartAsWrap() = runBlocking {
        val head = SequencerPlayhead()
        val wait = launch(start = CoroutineStart.UNDISPATCHED) { head.awaitPage(3, 47, 49) }
        Snapshot.withMutableSnapshot { head.step = 0 }
        yield()
        assertThat(wait.isActive).isTrue()
        Snapshot.withMutableSnapshot { head.step = 48 }
        yield()
        assertThat(wait.isCompleted).isTrue()
        wait.cancelAndJoin()
    }

    @Test
    fun followObservesPageBoundariesAndWaitsForEditorClose() = runBlocking {
        val playhead = SequencerPlayhead()
        val editing = mutableStateOf(false)
        val pages = mutableListOf<Int>()
        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            playhead.followPages(3) { editing.value }.collect { pages.add(it) }
        }
        suspend fun tick(step: Int, held: Boolean = false) {
            Snapshot.withMutableSnapshot {
                playhead.step = step
                editing.value = held
            }
            yield()
        }
        tick(0)
        tick(15)
        tick(16)
        tick(17, held = true)
        tick(48, held = true)
        tick(0, held = true)
        tick(1)
        tick(-1)
        observer.cancelAndJoin()
        assertThat(pages).containsExactly(-1, 0, 1, PAGE_HELD, 0, -1).inOrder()
    }

    @Test
    fun patternSelectionInvalidatesOnlyPreviousAndNextReadersIncludingWrap() {
        val page = mutableIntStateOf(0)
        val selections = List(4) { patternSelection(page, it) }
        val observer = SnapshotStateObserver { callback -> callback() }
        val changed = mutableSetOf<Int>()
        val onChanged: (Int) -> Unit = { changed.add(it) }
        fun observeButtons() {
            selections.forEachIndexed { index, selection ->
                val expected = index == page.intValue
                observer.observeReads(index, onChanged) { assertThat(selection.value).isEqualTo(expected) }
            }
            changed.clear()
        }
        Snapshot.sendApplyNotifications()
        observer.start()
        try {
            observeButtons()
            for (next in listOf(1, 2, 3, 0, 3, 1)) {
                val previous = page.intValue
                Snapshot.withMutableSnapshot { page.intValue = next }
                assertThat(changed).containsExactly(previous, next)
                observeButtons()
            }
            Snapshot.withMutableSnapshot { page.intValue = 1 }
            assertThat(changed).isEmpty()
        } finally {
            observer.stop()
        }
    }

    @Test
    fun triggerMaskChangesInvalidateOnlyLampsWhoseBitChanged() {
        val playhead = SequencerPlayhead()
        val triggers = List(CHANNELS) { playhead.observeLaneTrigger(it) }
        val invalidated = mutableSetOf<Int>()
        val onChanged: (Int) -> Unit = { invalidated.add(it) }
        val observer = SnapshotStateObserver { callback -> callback() }
        fun observeLamps() {
            triggers.forEachIndexed { channel, trigger ->
                observer.observeReads(channel, onChanged) {
                    if (trigger.value) playhead.glow
                }
            }
            invalidated.clear()
        }
        Snapshot.sendApplyNotifications()
        observer.start()
        try {
            observeLamps()
            Snapshot.withMutableSnapshot { playhead.triggeredLanes = 0b10000001 }
            assertThat(invalidated).containsExactly(0, 7)
            observeLamps()
            Snapshot.withMutableSnapshot { playhead.triggeredLanes = 0b10000100 }
            assertThat(invalidated).containsExactly(0, 2)
            observeLamps()
            Snapshot.withMutableSnapshot { playhead.glow = .5f }
            assertThat(invalidated).containsExactly(2, 7)
            observeLamps()
            Snapshot.withMutableSnapshot { playhead.triggeredLanes = 0 }
            assertThat(invalidated).containsExactly(2, 7)
        } finally {
            observer.stop()
        }
    }

    @Test
    fun visibleColumnsMatchPerLaneGlowAcrossPagesAndTrackLengths() {
        val playhead = SequencerPlayhead()
        val lengths = listOf(1, 15, 16, 17, 37, 64)
        for (length in lengths) {
            val columns = List(64) { playhead.observeColumnChannels(it, length) }
            for (tick in 0 until 64) {
                playhead.step = tick
                playhead.lanePositions = (0 until CHANNELS).fold(0L) { packed, channel ->
                    packed or ((tick % (64 - channel * 7)).toLong() shl (6 * channel))
                }
                for (columnStep in columns.indices) {
                    for (channel in 0 until CHANNELS) {
                        val lit = columns[columnStep].value and (1 shl channel) != 0
                        assertThat(lit).isEqualTo(columnStep < length && playhead.laneStep(channel) == columnStep)
                    }
                }
            }
            playhead.step = -1
            assertThat(columns.all { it.value == 0 }).isTrue()
        }
    }

    @Test
    fun glowChangesInvalidateOnlyActiveColumns() {
        val playhead = SequencerPlayhead()
        playhead.step = 0
        val columns = List(PAGE_STEPS) { playhead.observeColumnChannels(it, PAGE_STEPS) }
        val invalidated = mutableSetOf<Int>()
        val onChanged: (Int) -> Unit = { invalidated.add(it) }
        val observer = SnapshotStateObserver { callback -> callback() }
        fun observeDraws() {
            columns.forEachIndexed { column, channels ->
                observer.observeReads(column, onChanged) {
                    if (channels.value != 0) playhead.glow
                }
            }
            invalidated.clear()
        }
        Snapshot.sendApplyNotifications()
        observer.start()
        try {
            observeDraws()
            Snapshot.withMutableSnapshot { playhead.glow = .5f }
            assertThat(invalidated).containsExactly(0)
            // Channel zero advances to column 3, while the other lanes remain in column zero.
            Snapshot.withMutableSnapshot { playhead.lanePositions = 3L }
            observeDraws()
            Snapshot.withMutableSnapshot { playhead.glow = .25f }
            assertThat(invalidated).containsExactly(0, 3)
            Snapshot.withMutableSnapshot { playhead.step = -1 }
            observeDraws()
            Snapshot.withMutableSnapshot { playhead.glow = 0f }
            assertThat(invalidated).isEmpty()
        } finally {
            observer.stop()
        }
    }
}
