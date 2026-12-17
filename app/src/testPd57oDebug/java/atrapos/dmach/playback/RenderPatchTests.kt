package atrapos.dmach.playback

import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import atrapos.dmach.R
import com.google.common.truth.Truth.assertThat
import java.util.zip.ZipInputStream
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.P])
class RenderPatchTests {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun packagedPatchAcceptsMixSignalsAndClearsBothSaturatorsOnReset() {
        fun patch(name: String): String = ZipInputStream(context.resources.openRawResource(R.raw.dmach)).use { zip ->
            while (checkNotNull(zip.nextEntry).name != name) zip.closeEntry()
            zip.readBytes().decodeToString()
        }
        val cowbell = patch("perk-cowbell.pd")
        for (x in listOf(80, 190)) assertThat(cowbell).contains("#X obj $x 155 *~;")
        val root = patch("dmach.pd")
        assertThat(root).contains("#X connect 161 0 140 0;")
        assertThat(root).contains("#X connect 161 0 154 2;")
        assertThat(root).doesNotContain("dmach-performance-stems")
        val stems = patch("dmach-stems.pd")
        assertThat(stems).contains("dac~ 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 19 20;")
        assertThat(stems).contains("dmach-performance-stems;")
        val poly = patch("dmach-performance-stems.pd")
        assertThat(poly).contains("dac~ 17 18;")
        for (side in 0..1) {
            assertThat(poly).contains("#X connect 22 $side 28 $side;")
            for (index in 0..7) {
                val source = if (index == 7) 133 else 105 + index
                val inlet = 2 + 2 * index + side
                assertThat(stems).contains("#X connect $source $side 0 $inlet;")
            }
        }
    }

    @Test
    fun rendererIsPrivateAndUsesAnotherProcess() {
        val info = context.packageManager.getServiceInfo(ComponentName(context, RenderService::class.java), 0)
        assertThat(info.exported).isFalse()
        assertThat(info.processName).isEqualTo("${context.packageName}:wav")
    }
}
