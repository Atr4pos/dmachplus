package atrapos.dmach.machine.ui

import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.unit.dp
import atrapos.dmach.data.BassControls
import atrapos.dmach.data.FocusEffect
import atrapos.dmach.data.Steps
import atrapos.dmach.data.Swing
import atrapos.dmach.data.SynthControls
import atrapos.dmach.data.Tempo
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.BassGainAction
import atrapos.dmach.machine.state.BassParameterAction
import atrapos.dmach.machine.state.ChangeEffectsAction
import atrapos.dmach.machine.state.DrumParameterAction
import atrapos.dmach.machine.state.EditHistory
import atrapos.dmach.machine.state.SynthParameterAction
import atrapos.dmach.machine.state.ViewState
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class QuickControlsTests {
    @Test
    fun progressReportsOnlyChangesAfterClampingAndSnapping() {
        val pitch = QuickParameters.bassOscillators.first().first()
        val sent = mutableListOf<Float>()
        fun change(current: Float, request: Float) = pitch.setProgress(current, request) { sent.add(it) }

        assertThat(change(.5f, .5f)).isFalse()
        assertThat(change(.5f, .501f)).isFalse()
        assertThat(change(0f, -1f)).isFalse()
        assertThat(change(1f, 2f)).isFalse()
        assertThat(change(.5f, Float.NaN)).isFalse()
        assertThat(change(.5f, Float.POSITIVE_INFINITY)).isFalse()
        assertThat(change(.5f, 25f / 48f)).isTrue()
        assertThat(change(.501f, .5f)).isTrue()
        assertThat(change(.5f, 2f)).isTrue()
        assertThat(sent).containsExactly(25f / 48f, .5f, 1f).inOrder()
    }

    @Test
    fun faderFollowsTouchAcrossTheTrackAndClampsOutsideIt() {
        assertThat(quickFaderPosition(-20f, 160)).isEqualTo(0f)
        assertThat(quickFaderPosition(0f, 160)).isEqualTo(0f)
        assertThat(quickFaderPosition(40f, 160)).isEqualTo(.25f)
        assertThat(quickFaderPosition(200f, 400)).isEqualTo(.5f)
        assertThat(quickFaderPosition(400f, 400)).isEqualTo(1f)
        assertThat(quickFaderPosition(430f, 400)).isEqualTo(1f)
    }

    @Test
    fun keyboardReservesPianoWidthAndRestoresPanelTravelOnClose() {
        val width = mutableFloatStateOf(0f)
        val closed = QuickPanel(width, 780.dp, 84.dp, keyboardOpen = false)
        closed.visible = 780f
        assertThat(closed.visible).isWithin(.01f).of(669.6f)
        val open = QuickPanel(width, 780.dp, 84.dp, keyboardOpen = true)
        assertThat(780f - open.visible - quickHandleWidth.value - 58f - 50f).isWithin(.01f).of(128f)
        assertThat(closed.visible).isEqualTo(closed.maximum)
        open.visible = 240f
        assertThat(closed.visible).isEqualTo(240f)
        open.visible = -1f
        assertThat(open.visible).isEqualTo(0f)
        assertThat(QuickPanel(width, 240.dp, 84.dp, keyboardOpen = true).maximum).isEqualTo(0f)
    }

    @Test
    fun panelOnlySuppressesFullyCoveredColumns() {
        assertThat(exposedSteps(16, 41.75f, -4f)).isEqualTo(16)
        assertThat(exposedSteps(16, 41.75f, 166f)).isEqualTo(13)
        assertThat(exposedSteps(16, 41.75f, 167f)).isEqualTo(12)
        assertThat(exposedSteps(16, 41.75f, 668f)).isEqualTo(0)
        assertThat(exposedSteps(16, 0f, 0f)).isEqualTo(0)
        assertThat(exposedSteps(8, 37f, 222f)).isEqualTo(2)
        assertThat(exposedSteps(8, 37f, 221f)).isEqualTo(3)
    }

    @Test
    fun timingHistoryGroupsOnlyIncrementsFromTheSameGesture() {
        val initial = defaultPatch()
        TimingControl.entries.forEach { control ->
            fun incremented(by: Int) = when (control) {
                TimingControl.STEPS -> initial.copy(steps = Steps(initial.steps.value + by))
                TimingControl.BPM -> initial.copy(tempo = Tempo(initial.tempo.value + by))
                TimingControl.SWING -> initial.copy(swing = Swing(initial.swing.value + by))
            }
            val first = incremented(1)
            val second = incremented(2)
            val gesture = nextTimingGesture()
            val history = EditHistory()
            val initialValue = when (control) {
                TimingControl.STEPS -> initial.steps.value
                TimingControl.BPM -> initial.tempo.value
                TimingControl.SWING -> initial.swing.value
            }
            history.record(1L, gesture, control.edit(initialValue + 1), initial, first)
            history.record(1L, gesture, control.edit(initialValue + 2), first, second)
            assertThat(history.restore(1L, false, second)).isEqualTo(initial)
            history.applied()
            assertThat(history.restore(1L, true, initial)).isEqualTo(second)

            history.record(1L, gesture, control.edit(initialValue + 1), initial, first)
            history.record(1L, gesture, control.edit(initialValue + 1), first, first)
            assertThat(history.restore(1L, false, first)).isEqualTo(initial)
            history.record(1L, gesture, control.edit(initialValue), first, initial)
            assertThat(history.status.value).isNull()

            for (separate in listOf(nextTimingGesture(), null)) {
                history.record(1L, gesture, control.edit(initialValue + 1), initial, first)
                history.record(1L, separate, control.edit(initialValue + 2), first, second)
                assertThat(history.restore(1L, false, second)).isEqualTo(first)
            }
        }
    }

    @Test
    fun tempoControlsStopAt420Bpm() {
        val bpm = TimingControl.BPM
        assertThat(bpm.value(0f)).isEqualTo(1)
        assertThat(bpm.value(1f)).isEqualTo(420)
        assertThat(bpm.edit(421)).isEqualTo(bpm.edit(420))
    }

    @Test
    fun timingDragDoesNotWriteOnOpenOrRepeatIntegerValues() {
        val drag = TimingDrag()
        val events = mutableListOf<Action>()
        TimingControl.entries.forEach { target ->
            events.clear()
            for (value in target.min..target.max) {
                val position = target.position(value)
                assertThat(target.value(position)).isEqualTo(value)
            }
            drag.start(target, .5f)
            drag.move(target, .5f) { events.add(it) }
            assertThat(events).isEmpty()
            drag.move(target, 1f) { events.add(it) }
            drag.move(target, 1f) { events.add(it) }
            drag.move(target, 0f) { events.add(it) }
            drag.finish(target)
            drag.move(target, .5f) { events.add(it) }
            assertThat(drag.control).isNull()
            assertThat(events).containsExactly(target.edit(target.max), target.edit(target.min)).inOrder()
        }
    }

    @Test
    fun eachDrumAxisAppearsExactlyOnceAndReadsTheCorrectPartner() {
        val channels = defaultPatch().channels
        val state = ViewState(voiceSettings = channels.map { it.settings.reversed() })
        QuickParameters.drums.forEachIndexed { voice, controls ->
            val ids = channels[voice].settings.flatMap { listOf(it.hIndex, it.vIndex) }
            assertThat(controls.map { it.id }).containsExactlyElementsIn(ids)
            assertThat(controls.first().name).startsWith("Pitch")
            assertThat(controls[1].name).isEqualTo("Gain")
            controls.forEach {
                assertThat(it.read(state, voice)).isEqualTo(it.default)
                assertThat(it.edit(voice, .43f)).isEqualTo(DrumParameterAction(voice, it.id, .43f))
            }
        }
        assertThat(QuickParameters.drums[4].drop(2).take(2).map { it.name })
            .containsExactly("Decay 1", "Decay 2").inOrder()
        assertThat(QuickParameters.drums[5][2].name).isEqualTo("Release")
    }

    @Test
    fun bassPitchUsesIndependentSemitonesAboveOctaveAndSubFollowsOscOne() {
        QuickParameters.bassOscillators.take(2).forEachIndexed { index, controls ->
            assertThat(controls.take(2).map { it.name }).containsExactly("Pitch", "Octave").inOrder()
            val pitch = controls.first()
            assertThat(pitch.default).isEqualTo(.5f)
            assertThat(pitch.edit(6, .75f)).isEqualTo(BassParameterAction(35 + index, .75f))
            for (step in 0..48) {
                val value = pitch.snap((step + .2f) / 48f)
                assertThat(pitch.scale.text(value)).isEqualTo("${step - 24} st")
            }
        }
        assertThat(QuickParameters.bassOscillators.last().map { it.name })
            .containsExactly("Octave", "Gain", "Wave").inOrder()
    }

    @Test
    fun glideArrowReachesOffAndOnlyReleaseChangesWithTiming() {
        val glide = QuickParameters.bassVoice.first()
        val first = glide.adjusted(0f, 1)
        assertThat(first).isGreaterThan(.01f)
        assertThat(glide.adjusted(first, -1)).isEqualTo(0f)
        assertThat(glide.adjusted(glide.scale.position(6.0), -1)).isEqualTo(0f)
        val before = QuickParameters.polyVoice(120, 16)
        val after = QuickParameters.polyVoice(140, 32)
        for (i in listOf(0, 2, 3, 4)) assertThat(after[i]).isSameInstanceAs(before[i])
        assertThat(after[1]).isNotSameInstanceAs(before[1])
    }

    @Test
    fun polyPitchShowsRecalledFractionsAndSnapsManualEdits() {
        for (strip in QuickParameters.polyOscillators) {
            val pitch = strip.first()
            assertThat(pitch.scale.text(.51f)).isEqualTo("0.48 st")
            assertThat(pitch.scale.text(.49f)).isEqualTo("-0.48 st")
            assertThat(pitch.snap(.51f)).isEqualTo(.5f)
            assertThat(pitch.scale.text(pitch.snap(.52f))).isEqualTo("1 st")
        }
    }

    @Test
    fun eachSynthStripUsesTheFullEditorMapping() {
        val strips = QuickParameters.bassOscillators.flatten() + QuickParameters.bassFilter +
            QuickParameters.polyFilterOne + QuickParameters.polyFilterTwo
        strips.filter { it.choices.isNotEmpty() }.forEach { control ->
            control.choices.indices.forEach { index ->
                assertThat(control.choice(control.choiceValue(index))).isEqualTo(index)
            }
        }
        val route = QuickParameters.polyFilterOne.first()
        assertThat(route.choices.indices.map(route::choiceValue)).containsExactly(0f, .5f, 1f).inOrder()
        assertThat(QuickParameters.bassFilter.first().choices).isEqualTo(BassControls.filterTypes)
        QuickParameters.bassOscillators.forEachIndexed { index, controls ->
            val octave = controls.single { it.name == "Octave" }
            assertThat(octave.edit(6, .25f)).isEqualTo(BassParameterAction(5 + index * 4, .25f))
        }
        assertThat(QuickParameters.bassOscillators[2].last().choices).containsExactly("SINE", "TRI", "SQUARE").inOrder()
        assertThat(QuickParameters.bassVoice.last().edit(6, .32f)).isEqualTo(BassGainAction(.32f))
        QuickParameters.polyOscillators.forEachIndexed { osc, controls ->
            assertThat(controls.last().edit(7, .321f))
                .isEqualTo(SynthParameterAction(osc * SynthControls.OSC_SIZE, .321f))
        }
        assertThat(QuickParameters.polyVoice(120, 16).map { it.id }).containsExactly(49, 42, 19, 30, 47).inOrder()
    }

    @Test
    fun sendsAddressOnlyTheChosenVoiceAndEffect() {
        for (voice in 0..7) {
            QuickParameters.sends.forEachIndexed { index, control ->
                assertThat(control.edit(voice, .3f))
                    .isEqualTo(ChangeEffectsAction(FocusEffect.entries[index], -1, .3f, voice))
            }
        }
    }

    @Test
    fun numericEntryRoundTripsDisplayedUnitsIncludingCappedRanges() {
        val controls = QuickParameters.drums.flatten() + QuickParameters.mixer + QuickParameters.bassVoice +
            QuickParameters.bassFilter + QuickParameters.polyFilterOne + QuickParameters.polyFilterTwo +
            QuickParameters.polyOscillators.flatten() + QuickParameters.polyVoice(1000, 8)
        controls.forEach { control ->
            val scale = control.scale
            for (position in listOf(0f, .23f, .5f, .94f, 1f)) {
                val n = scale.number(position.toDouble())
                val restored = scale.position(n)
                assertThat(scale.text(restored)).isEqualTo(scale.text(position))
            }
        }
        assertThat(ControlScale.volume.position(0.0)).isEqualTo(.5f)
        assertThat(ControlScale.pan.position(0.0)).isEqualTo(.5f)
        assertThat(QuickParameters.bassFilter[1].scale.text(1f)).isEqualTo("17000 Hz")
    }
}
