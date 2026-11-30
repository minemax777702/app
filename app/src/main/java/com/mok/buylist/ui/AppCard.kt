package com.mok.buylist.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import com.mok.buylist.ui.theme.LocalPalette

/** Общая поверхность карточки; варианты сохраняют геометрию существующих экранов. */
@Composable
internal fun AppCard(
    modifier: Modifier = Modifier,
    radius: Dp = UiMetrics.cardRadius,
    inset: Dp = UiMetrics.cardInset,
    gap: Dp = UiMetrics.gap,
    background: Color = LocalPalette.current.card,
    centerVertically: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(radius)).background(background).padding(inset),
        verticalArrangement = if (centerVertically) Arrangement.spacedBy(gap, androidx.compose.ui.Alignment.CenterVertically)
            else Arrangement.spacedBy(gap),
        content = content,
    )
}
