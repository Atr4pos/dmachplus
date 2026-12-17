package atrapos.dmach.machine.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import atrapos.dmach.core.LightSmallText
import atrapos.dmach.theme.AppTheme

@Composable
fun ConfigCheckbox(
    text: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val surface = MaterialTheme.colorScheme.onSurface
    val onPrimary = MaterialTheme.colorScheme.surfaceContainerHigh
    val shapeMedium = MaterialTheme.shapes.medium
    val paddingLarge = AppTheme.dimens.paddingLarge
    val paddingSmall = AppTheme.dimens.paddingSmall
    val configHeightSmall = AppTheme.dimens.configHeightSmall

    Row(
        modifier = modifier
            .background(
                color = onPrimary,
                shape = shapeMedium
            )
            .fillMaxWidth()
            .height(configHeightSmall)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .padding(
                start = paddingLarge,
                top = paddingSmall,
                end = paddingSmall,
                bottom = paddingSmall
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        LightSmallText(text = text)
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            colors = CheckboxDefaults.colors(
                checkedColor = MaterialTheme.colorScheme.secondary,
                uncheckedColor = surface,
                checkmarkColor = onPrimary
            )
        )
    }
}
