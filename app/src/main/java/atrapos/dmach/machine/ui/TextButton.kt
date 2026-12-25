package atrapos.dmach.machine.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.dropUnlessResumed
import atrapos.dmach.R
import atrapos.dmach.core.hapticClick
import atrapos.dmach.theme.MutedChannel

@Composable
fun TextButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    faceModifier: Modifier = Modifier,
    enabled: Boolean = true,
    muted: Boolean = false,
    radioButton: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onDoubleClick: (() -> Unit)? = null,
    onDisabledDoubleClick: (() -> Unit)? = null,
    flashAlpha: (() -> Float)? = null,
    uppercase: Boolean = true,
    disabledBackground: Color? = null,
    enabledBackground: Color? = null,
    maxLines: Int = 1,
    textAlign: TextAlign = TextAlign.Unspecified,
    textStyle: TextStyle = MaterialTheme.typography.bodyMedium,
    shape: CornerBasedShape = MaterialTheme.shapes.small,
    buttonGroup: Int? = null,
    semanticsSelected: State<Boolean>? = null,
    content: (@Composable (Color) -> Unit)? = null
) {
    val interactionSource = remember { MutableInteractionSource() }
    val label = if (uppercase) text.uppercase() else text
    val pressed by interactionSource.collectIsPressedAsState()
    val mutedDescription = stringResource(R.string.channel_muted)
    val focus = LocalFocusPalette.current
    val background = when {
        !enabled -> disabledBackground ?: MaterialTheme.colorScheme.surfaceContainerLow
        pressed && enabledBackground != null -> lerp(enabledBackground, MaterialTheme.colorScheme.onSurface, .2f)
        enabledBackground != null -> enabledBackground
        muted -> MutedChannel
        focus != null && pressed -> focus.depressed
        focus?.controls != null && buttonGroup != null -> focus.button(buttonGroup, selected)
        focus != null && selected -> focus.voiceSelected
        selected && radioButton -> MaterialTheme.colorScheme.secondary
        pressed -> MaterialTheme.colorScheme.secondary
        selected -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val foreground = when {
        focus != null && !enabled -> focus.voiceLabel.copy(alpha = .55f)
        focus?.controls != null && buttonGroup != null -> focus.buttonInk(background, focus.label)
        focus != null && (pressed || selected) -> focus.selection
        focus != null -> focus.voiceLabel
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant
        pressed && enabledBackground != null -> MaterialTheme.colorScheme.onSurface
        !muted && (pressed || selected) -> MaterialTheme.colorScheme.onSecondary
        else -> MaterialTheme.colorScheme.onSurface
    }
    val outline = when {
        focus == null || !enabled -> Modifier
        selected || pressed -> Modifier.border(1.dp, focus.selection, shape)
        else -> Modifier.border(1.dp, focus.voiceOutline, shape)
    }
    val flashColor = MaterialTheme.colorScheme.onSurface
    Box(
        modifier = modifier
            .semantics {
                this.selected = semanticsSelected?.value ?: selected
                if (muted) stateDescription = mutedDescription
            }
            .combinedClickable(
                onClick = dropUnlessResumed { if (enabled) onClick() },
                onLongClick = hapticClick(block = if (enabled) onLongClick else null),
                onDoubleClick = (if (enabled) onDoubleClick else onDisabledDoubleClick)
                    ?.let { dropUnlessResumed(block = it) },
                enabled = enabled || onDisabledDoubleClick != null,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = null
            )
            .then(faceModifier)
            .then(outline)
            .background(
                color = background,
                shape = shape
            )
            .drawWithContent {
                flashAlpha?.let { alpha ->
                    val radius = shape.topStart.toPx(size, this)
                    drawRoundRect(flashColor.copy(alpha = alpha() * .15f), cornerRadius = CornerRadius(radius, radius))
                }
                drawContent()
            },
        contentAlignment = Alignment.Center
    ) {
        if (content != null) {
            content(foreground)
        } else {
            Text(
                text = label,
                color = foreground,
                textAlign = textAlign,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
                style = textStyle
            )
        }
    }
}
