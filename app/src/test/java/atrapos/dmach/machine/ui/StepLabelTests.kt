package atrapos.dmach.machine.ui

import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.P])
class StepLabelTests {
    @Test
    fun chordLabelFitsNarrowStepsAtDifferentDensities() {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        for (density in listOf(1f, 2f, 3f)) {
            for (width in listOf(10f, 14f, 20f, 32f)) {
                for (height in listOf(12f, 24f, 40f)) {
                    val availableWidth = (width - 4f) * density
                    val availableHeight = (height - 2f) * density
                    fitStepLabel(
                        paint,
                        "CHRD",
                        minOf(14f, height * .5f) * density,
                        availableWidth,
                        availableHeight
                    )
                    assertThat(paint.textSize).isGreaterThan(0f)
                    assertThat(paint.measureText("CHRD")).isAtMost(availableWidth + .01f)
                    assertThat(paint.descent() - paint.ascent()).isAtMost(availableHeight + .01f)
                }
            }
        }
    }
}
