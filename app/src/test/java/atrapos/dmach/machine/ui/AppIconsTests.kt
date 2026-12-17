package atrapos.dmach.machine.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Remove
import androidx.compose.ui.graphics.vector.VectorPath
import atrapos.dmach.core.AppIcons
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AppIconsTests {
    @Test
    fun retainedIconsMatchOriginalGeometryAndPaint() {
        val icons = listOf(
            AppIcons.casino to Icons.Filled.Casino,
            AppIcons.chevronLeft to Icons.Filled.ChevronLeft,
            AppIcons.chevronRight to Icons.Filled.ChevronRight,
            AppIcons.remove to Icons.Filled.Remove,
            AppIcons.fileDownload to Icons.Filled.FileDownload
        )
        icons.forEach { (actual, expected) ->
            assertThat(actual.defaultWidth).isEqualTo(expected.defaultWidth)
            assertThat(actual.defaultHeight).isEqualTo(expected.defaultHeight)
            assertThat(actual.viewportWidth).isEqualTo(expected.viewportWidth)
            assertThat(actual.viewportHeight).isEqualTo(expected.viewportHeight)
            assertThat(actual.autoMirror).isEqualTo(expected.autoMirror)
            assertThat(actual.root.size).isEqualTo(expected.root.size)
            val path = actual.root[0] as VectorPath
            val reference = expected.root[0] as VectorPath
            assertThat(path.pathData).isEqualTo(reference.pathData)
            assertThat(path.pathFillType).isEqualTo(reference.pathFillType)
            assertThat(path.fill).isEqualTo(reference.fill)
            assertThat(path.fillAlpha).isEqualTo(reference.fillAlpha)
            assertThat(path.stroke).isEqualTo(reference.stroke)
            assertThat(path.strokeAlpha).isEqualTo(reference.strokeAlpha)
            assertThat(path.strokeLineWidth).isEqualTo(reference.strokeLineWidth)
            assertThat(path.strokeLineCap).isEqualTo(reference.strokeLineCap)
            assertThat(path.strokeLineJoin).isEqualTo(reference.strokeLineJoin)
        }
    }
}
