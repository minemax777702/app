package com.mok.buylist.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mok.buylist.R
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles

/** Базовая поверхность выбора; вкладки и сегменты сохраняют свои визуальные варианты. */
@Composable
internal fun AppSelectionOption(
    label: String, active: Boolean, onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    radius: Dp, activeBackground: Color, inactiveBackground: Color,
    activeText: Color, inactiveText: Color,
    horizontalPadding: Dp, verticalPadding: Dp, maxLines: Int,
    emphasizeSelected: Boolean = false,
) {
    Box(modifier.heightIn(min = UiMetrics.touchTarget).clip(RoundedCornerShape(radius))
        .background(if (active) activeBackground else inactiveBackground)
        .clickable(role = Role.Tab, onClick = onSelect).semantics { selected = active }
        .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        contentAlignment = Alignment.Center) {
        Text(label, color = if (active) activeText else inactiveText,
            style = UiTextStyles.bodySmall.copy(fontWeight = if (active && emphasizeSelected) FontWeight.SemiBold else FontWeight.Medium),
            maxLines = maxLines, textAlign = TextAlign.Center)
    }
}

/** -1 обозначает ещё не выбранную единицу, например при импорте чека. */
@Composable
internal fun ProductUnitSelector(selectedIndex: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    FreshCutSegments(listOf("Штучный", "Весовой"), selectedIndex, onSelect, modifier)
}

@Composable
internal fun AppFieldFrame(
    label: String,
    rowModifier: Modifier = Modifier,
    verticalPadding: Dp = 0.dp,
    horizontalPadding: Dp = UiMetrics.sectionGap,
    content: @Composable RowScope.() -> Unit,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(UiMetrics.controlRadius)
    Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
        Text(label, color = p.textSecondary, style = UiTextStyles.fieldLabel)
        Row(Modifier.fillMaxWidth().heightIn(min = UiMetrics.fieldHeight).clip(shape)
            .background(p.card).border(1.dp, p.controlOutline, shape)
            .then(rowModifier)
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap), content = content)
    }
}

@Composable
internal fun AppSwitchField(
    label: String, valueLabel: String, checked: Boolean,
    onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true,
    description: String = label,
) {
    AppFieldFrame(label) {
        Text(valueLabel, Modifier.weight(1f), color = LocalPalette.current.text, fontSize = 14.sp)
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled,
            modifier = Modifier.semantics { contentDescription = description })
    }
}
