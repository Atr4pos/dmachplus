package atrapos.dmach.util

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import atrapos.dmach.data.Pan
import atrapos.dmach.data.Setting
import atrapos.dmach.machine.state.ViewState
import atrapos.dmach.settings.Settings
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.P])
class BenchmarkWorkloadTests {
    @Test
    fun snapshotIncludesVoiceControlsChordsAndSynthLimits() {
        val state = ViewState(
            voiceSettings = listOf(listOf(Setting.EMPTY.copy(x = .25f))),
            voicePans = listOf(Pan(.75f)),
            settings = Settings(fourNoteSynth = true)
        )
        val expression = state.performance.expression.withSynthNotes(0, listOf(48, 52))
        val changed = state.copy(performance = state.performance.copy(expression = expression))
        val workload = benchmarkWorkload(changed, Json { encodeDefaults = true })
        assertThat(workload.getInt("version")).isEqualTo(2)
        assertThat(workload.getJSONArray("voices").getJSONArray(0).getJSONArray(0).getDouble(2)).isEqualTo(.25)
        assertThat(workload.getJSONArray("pans").getDouble(0)).isEqualTo(.75)
        assertThat(
            workload.getJSONObject("expression").getJSONArray("synthChords").getJSONArray(0).getInt(1)
        ).isEqualTo(52)
        assertThat(workload.getJSONArray("bass").length()).isEqualTo(65)
        assertThat(workload.getJSONArray("poly").length()).isEqualTo(state.performance.synth.values.size)
        assertThat(workload.getInt("polyphony")).isEqualTo(4)
    }
}
