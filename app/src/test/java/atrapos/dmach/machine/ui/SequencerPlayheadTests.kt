package atrapos.dmach.machine.ui

import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.graphics.luminance
import androidx.test.ext.junit.runners.AndroidJUnit4
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Patch.Companion.CHANNELS
import atrapos.dmach.data.Patch.Companion.PAGE_STEPS
import atrapos.dmach.data.StepExpression
import atrapos.dmach.data.Steps
import atrapos.dmach.data.TrackSettings
import atrapos.dmach.settings.ThemeChoice
import com.google.common.truth.Truth.assertThat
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
            val direction = if (palette.velocity.brightens) 1f else -1f
            val peak = palette.stepLight(100).luminance()
            assertThat(direction * (palette.stepFlash.luminance() - peak)).isGreaterThan(0f)
            for (velocity in 0..100) {
                val light = palette.stepLight(velocity)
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
