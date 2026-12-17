package atrapos.dmach.machine.ui

import atrapos.dmach.data.Position
import atrapos.dmach.data.defaultCowbellOscillators
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.data.withCowbellOscillators
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Test

class CowbellControlTests {
    @Test
    fun oscillatorPadIsAvailableWithoutDuplicatingItOnLoad() {
        val cowbell = defaultPatch().channels[4]
        assertThat(cowbell.settings[3]).isEqualTo(defaultCowbellOscillators())
        assertThat(cowbell.withCowbellOscillators()).isEqualTo(cowbell)
        assertThat(cowbell.copy(settings = cowbell.settings.take(3)).withCowbellOscillators()).isEqualTo(cowbell)
    }

    @Test
    fun readoutShowsNeutralAndEndpointRatios() {
        fun readout(x: Float, y: Float) = padReadout(4, 3, Position(x, y), 120, .4f)
        assertThat(readout(.5f, .5f)).isEqualTo("Mix: 50%  Ratio: 1.44:1")
        assertThat(readout(0f, 0f)).isEqualTo("Mix: 0%  Ratio: 0.72:1")
        assertThat(readout(1f, 1f)).isEqualTo("Mix: 100%  Ratio: 2.88:1")
        assertThat(readout(-1f, 2f)).isEqualTo("Mix: 0%  Ratio: 2.88:1")
    }

    @Test
    fun bothOscillatorsPassThroughSmoothedMixAndRatioRetunesHeldPitch() {
        val patch = File("src/main/pd/perk-cowbell.pd").readText()
        // Check that the old direct sum cannot bypass the new gain stages.
        assertThat(patch).doesNotContain("#X connect 25 0 5 0;")
        assertThat(patch).doesNotContain("#X connect 22 0 5 0;")
        for (connection in listOf(
            "25 0 75 0", "22 0 76 0", "72 0 75 1", "74 0 76 1",
            "75 0 5 0", "76 0 5 0", "81 1 6 1", "81 0 82 0", "53 0 82 1", "82 0 6 0"
        )) {
            assertThat(patch).contains("#X connect $connection;")
        }
    }
}
