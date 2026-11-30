package com.mok.buylist.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles

/** Values and captions are shared by statistics and product history. */
@Composable
internal fun AppMetricText(
    label: String,
    value: String,
    valueStyle: TextStyle = UiTextStyles.metricValue,
    labelStyle: TextStyle = UiTextStyles.metricLabel,
    valueMaxLines: Int = 1,
) {
    val p = LocalPalette.current
    Text(value, color = p.text, style = valueStyle, maxLines = valueMaxLines, overflow = TextOverflow.Ellipsis)
    Text(label, color = p.textSecondary, style = labelStyle)
}

@Composable
internal fun AppMetricCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    minHeight: Dp = 0.dp,
    valueStyle: TextStyle = UiTextStyles.metricValue,
    gap: Dp = UiMetrics.compactGap,
    centerVertically: Boolean = false,
    valueMaxLines: Int = 1,
) {
    AppCard(modifier = modifier.heightIn(min = minHeight), radius = UiMetrics.compactCardRadius,
        inset = UiMetrics.metricInset, gap = gap, centerVertically = centerVertically) {
        AppMetricText(label, value, valueStyle, valueMaxLines = valueMaxLines)
    }
}
