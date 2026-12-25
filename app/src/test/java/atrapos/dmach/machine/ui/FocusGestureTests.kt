package atrapos.dmach.machine.ui

import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import atrapos.dmach.data.Pan
import atrapos.dmach.data.Position
import atrapos.dmach.machine.state.BassParameterAction
import atrapos.dmach.machine.state.ChangePatchResult
import atrapos.dmach.machine.state.MachineStateReducer
import atrapos.dmach.machine.state.PerformanceResult
import atrapos.dmach.machine.state.SynthParameterAction
import atrapos.dmach.machine.state.ViewState
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.P], qualifiers = "w900dp-h480dp-land-mdpi")
class FocusGestureTests {
    @Test
    fun replacingFocusControlsDuringDragRequiresFreshTouch() {
        withComposeActivity { activity ->
            checkDrag(activity, "POLY OSC 1 Level", bass = false)
            checkDrag(activity, "BASS OSC 1 Tune", bass = true)
        }
    }

    private fun ComposeTestFrames.checkDrag(activity: ComponentActivity, label: String, bass: Boolean) {
        val state = mutableStateOf(ViewState(lfoSource = 1L))
        val edits = mutableListOf<Int>()
        var displayed: ViewState? = null
        lateinit var view: View
        activity.setContent(parent = recomposer) {
            view = LocalView.current
            val editor = state.value
            SideEffect { displayed = editor }
            if (bass) {
                BassPanel(
                    bass = editor.performance.bass,
                    gain = .5f,
                    patchGeneration = editor.patchGeneration,
                    onAction = { if (it is BassParameterAction) edits.add(editor.patchGeneration) }
                )
            } else {
                SynthPanel(
                    performance = editor.performance,
                    patchGeneration = editor.patchGeneration,
                    onAction = { if (it is SynthParameterAction) edits.add(editor.patchGeneration) }
                )
            }
        }
        fun sliderBounds() = (view as RootForTest).semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            .singleOrNull { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(label) }
            ?.boundsInRoot
        awaitComposeFrame("$label initial layout") {
            displayed === state.value && (sliderBounds()?.height ?: 0f) > 0f
        }
        val slider = requireNotNull(sliderBounds())
        assertThat(slider.height).isGreaterThan(100f)
        var down = 0L
        fun touch(action: Int, fraction: Float) {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) down = now
            val y = slider.top + slider.height * fraction
            val event = MotionEvent.obtain(down, now, action, slider.center.x, y, 0)
            view.dispatchTouchEvent(event)
            event.recycle()
            // Keep the original gesture cadence independent of recomposition waits.
            repeat(5) { advanceFrame() }
        }
        // Recall advances the draft source. Undo and Redo replace it in place.
        for (id in 1..3) {
            touch(MotionEvent.ACTION_DOWN, .8f)
            touch(MotionEvent.ACTION_MOVE, .6f)
            assertThat(edits).contains(id - 1)
            edits.clear()
            val old = state.value
            val performance = old.performance.copy(synth = old.performance.synth.copy(lastNote = 48 + id))
            state.value = MachineStateReducer(old, PerformanceResult(performance))
            awaitComposeFrame("$label performance refresh before recall $id") { displayed === state.value }
            touch(MotionEvent.ACTION_MOVE, .45f)
            assertThat(edits).contains(id - 1)
            edits.clear()
            state.value = MachineStateReducer(
                state.value,
                ChangePatchResult(
                    lfoSource = 2L,
                    sequenceId = id,
                    sequence = old.sequence,
                    pan = Pan(0f),
                    position = Position(0f, 0f)
                )
            )
            assertThat(state.value.patchGeneration).isEqualTo(id)
            awaitComposeFrame("$label recall generation $id") { displayed === state.value }
            assertThat(displayed?.patchGeneration).isEqualTo(id)
            touch(MotionEvent.ACTION_MOVE, .25f)
            touch(MotionEvent.ACTION_UP, .25f)
            assertThat(edits).isEmpty()
        }
        touch(MotionEvent.ACTION_DOWN, .8f)
        touch(MotionEvent.ACTION_MOVE, .4f)
        touch(MotionEvent.ACTION_UP, .4f)
        assertThat(edits).contains(3)
    }
}
