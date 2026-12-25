package atrapos.dmach.machine.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.dropUnlessStarted
import atrapos.dmach.core.hapticClick
import atrapos.dmach.theme.AppTheme

@Composable
fun IconButton(
    icon: ImageVector,
    @StringRes description: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconPadding: Dp = AppTheme.dimens.paddingMedium,
    onLongClick: (() -> Unit)? = null,
    unselectedBackground: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    unselectedTint: Color = MaterialTheme.colorScheme.onSurface,
    selectedBackground: Color = MaterialTheme.colorScheme.secondary,
    selectedTint: Color = MaterialTheme.colorScheme.onSecondary,
    onDoubleClick: (() -> Unit)? = null,
    caption: String? = null,
    beforeClick: (() -> Unit)? = null,
    enabled: Boolean = true
) {
    val startedClick = dropUnlessStarted(block = onClick)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val background = if (pressed || selected) selectedBackground else unselectedBackground
    Column(
        modifier = modifier
            .fillMaxSize()
            .semantics { this.selected = selected }
            .background(
                color = background,
                shape = MaterialTheme.shapes.small
            )
            .combinedClickable(
                onClick = if (beforeClick == null) {
                    startedClick
                } else {
                    {
                        beforeClick()
                        startedClick()
                    }
                },
                onDoubleClick = onDoubleClick?.let { dropUnlessStarted(block = it) },
                onLongClick = hapticClick(block = onLongClick),
                enabled = enabled,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = null
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        val tint = if (pressed || selected) selectedTint else unselectedTint
        Icon(
            imageVector = icon,
            contentDescription = stringResource(description),
            tint = if (enabled) tint else tint.copy(alpha = .38f),
            modifier = if (caption == null) {
                Modifier.fillMaxSize().padding(iconPadding)
            } else {
                Modifier.weight(1f, fill = false).size(28.dp).offset(y = 1.dp)
            }
        )
        if (caption != null) {
            BasicText(
                caption,
                modifier = Modifier.heightIn(max = 14.dp).clearAndSetSemantics {},
                style = TextStyle(fontFamily = sequencerFont, color = tint.copy(alpha = .85f)),
                autoSize = TextAutoSize.StepBased(8.sp, 11.sp, .5.sp),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
