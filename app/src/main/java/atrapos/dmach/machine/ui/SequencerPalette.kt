package atrapos.dmach.machine.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.pow
import kotlin.math.roundToInt

@Immutable
internal class FourColors(
    private val first: Color,
    private val second: Color,
    private val third: Color,
    private val fourth: Color
) {
    operator fun get(index: Int): Color = when (index) {
        0 -> first
        1 -> second
        2 -> third
        else -> fourth
    }
}

@Immutable
internal class LightControls(
    val steps: FourColors,
    val buttons: FourColors,
    val selected: Color,
    val dial: Color
)

private fun linear(channel: Int): Double {
    val value = channel / 255.0
    return if (value <= .04045) value / 12.92 else ((value + .055) / 1.055).pow(2.4)
}

private fun encoded(mixed: Double): Int {
    val value = if (mixed <= .0031308) 12.92 * mixed else 1.055 * mixed.pow(1.0 / 2.4) - .055
    return (value * 255).roundToInt().coerceIn(0, 255)
}

@Immutable
internal class VelocityRamp(
    low: Color,
    middle: Color,
    high: Color
) {
    val brightens = high.luminance() > low.luminance()
    private val levels = Array(101) { velocity ->
        val from = if (velocity <= 50) low else middle
        val to = if (velocity <= 50) middle else high
        val fraction = if (velocity <= 50) velocity / 50.0 else (velocity - 50) / 50.0
        fun mix(a: Float, b: Float) =
            linear((a * 255).roundToInt()) * (1 - fraction) + linear((b * 255).roundToInt()) * fraction

        val red = mix(from.red, to.red)
        val green = mix(from.green, to.green)
        val blue = mix(from.blue, to.blue)
        val g = encoded(green)
        if (!brightens) return@Array Color(encoded(red), g, encoded(blue))

        // On the compressed ramps, rounding green alone can reverse a brightness step.
        // Carry the linear luminance error into red, then blue, with a small hue limit.
        fun corrected(channel: Double, adjustment: Double): Int {
            val nearest = encoded(channel)
            return encoded(channel + adjustment).coerceIn(nearest - 3, nearest + 3)
        }

        val greenError = .7152 * (green - linear(g))
        val r = corrected(red, greenError / .2126)
        val b = corrected(blue, (greenError + .2126 * (red - linear(r))) / .0722)
        Color(r, g, b)
    }

    operator fun get(velocity: Int): Color = levels[velocity.coerceIn(0, 100)]
}

@Immutable
internal class SequencerPalette(
    val body: Color,
    val panel: Color,
    val voice: Color,
    val voiceSelected: Color,
    val voiceOutline: Color,
    val voiceLabel: Color,
    val label: Color,
    val accent: Color,
    val selection: Color,
    val unlit: Color,
    val edge: Color,
    val face: Color,
    val depressed: Color,
    val pianoKey: Color,
    val velocity: VelocityRamp,
    val stepFlash: Color,
    val pageOutline: Color = selection,
    val controls: LightControls? = null
) {
    val lightMode = controls != null
    val dialCap = controls?.dial ?: face
    val dialInk = if (lightMode) contrastInk(dialCap, voiceLabel) else voiceLabel
    val blackKey = if (lightMode) Color(0xFF17171A) else unlit

    fun stepFace(step: Int): Color = controls?.steps?.get(step % 16 / 4) ?: face

    fun pageFace(page: Int): Color = controls?.steps?.get(page) ?: panel

    // A programmed zero has a color. Negative levels denote empty steps.
    fun stepLight(level: Int): Color = if (level < 0) unlit else velocity[level]

    fun patternLight(level: Int): Color = stepLight(level)

    fun button(index: Int, selected: Boolean = false): Color = when {
        controls == null -> if (selected) voiceSelected else voice
        selected -> controls.selected
        else -> controls.buttons[index]
    }

    fun toolbar(index: Int): Color = controls?.buttons?.get(index) ?: panel

    fun buttonInk(fill: Color, preferred: Color): Color = if (lightMode) contrastInk(fill, preferred) else preferred

    private fun contrastInk(fill: Color, preferred: Color): Color {
        val surface = fill.luminance() + .05f
        val text = preferred.luminance() + .05f
        if (surface >= 4.5f * text || text >= 4.5f * surface) return preferred
        return if (surface < .229f) Color.White else Color.Black
    }

    val focusColors by lazy {
        val scheme = if (lightMode) lightColorScheme() else darkColorScheme()
        scheme.copy(
            background = body,
            onBackground = label,
            surface = body,
            surfaceContainerLow = body,
            surfaceContainer = panel,
            surfaceContainerHigh = voice,
            surfaceContainerHighest = face,
            surfaceVariant = face,
            onSurface = label,
            onSurfaceVariant = voiceLabel,
            outline = edge,
            outlineVariant = voiceOutline,
            primary = accent,
            onPrimary = buttonInk(accent, body),
            secondary = selection,
            onSecondary = buttonInk(selection, body),
            secondaryContainer = voiceSelected,
            onSecondaryContainer = selection
        )
    }
}

internal val LocalSequencerPalette = staticCompositionLocalOf { Afterglow }

@Composable
internal fun MachineTheme(palette: SequencerPalette, content: @Composable () -> Unit) {
    val colors = if (palette.lightMode) palette.focusColors else MaterialTheme.colorScheme
    CompositionLocalProvider(LocalSequencerPalette provides palette) {
        MaterialTheme(colorScheme = colors, content = content)
    }
}

// Focus and Live share the same overrides for pads, buttons and effects.
internal val LocalFocusPalette = staticCompositionLocalOf<SequencerPalette?> { null }

private val focusShapes = Shapes(
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(7.dp),
    extraLarge = RoundedCornerShape(8.dp)
)
private val focusTypography = Typography(
    titleLarge = TextStyle(fontFamily = sequencerFont, fontSize = 18.sp, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontFamily = sequencerFont, fontSize = 18.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontFamily = sequencerFont, fontSize = 15.sp, lineHeight = 18.sp),
    bodySmall = TextStyle(fontFamily = sequencerFont, fontSize = 14.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontFamily = sequencerFont, fontSize = 15.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontFamily = sequencerFont, fontSize = 13.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontFamily = sequencerFont, fontSize = 12.sp, lineHeight = 14.sp)
)

@Composable
internal fun FocusTheme(content: @Composable () -> Unit) {
    val palette = LocalSequencerPalette.current
    MaterialTheme(colorScheme = palette.focusColors, typography = focusTypography, shapes = focusShapes) {
        CompositionLocalProvider(
            LocalFocusPalette provides palette,
            LocalContentColor provides palette.label,
            content = content
        )
    }
}
