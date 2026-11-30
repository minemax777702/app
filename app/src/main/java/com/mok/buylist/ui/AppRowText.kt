package com.mok.buylist.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles

/** Текстовая часть строки: общая для каталога, покупок и сущностей. */
@Composable
internal fun AppRowText(
    title: String,
    subtitle: String = "",
    modifier: Modifier = Modifier,
    titleStyle: TextStyle = UiTextStyles.rowTitle,
    subtitleStyle: TextStyle = UiTextStyles.rowSubtitle,
    titleColor: Color = LocalPalette.current.text,
    decoration: TextDecoration? = null,
    gap: Dp = UiMetrics.tightGap,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
        Text(title, color = titleColor, style = titleStyle, textDecoration = decoration)
        if (subtitle.isNotBlank()) Text(subtitle, color = LocalPalette.current.textSecondary, style = subtitleStyle)
    }
}
