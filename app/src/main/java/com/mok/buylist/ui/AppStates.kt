package com.mok.buylist.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mok.buylist.R
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles

@Composable
internal fun AppSpinner(size: Dp, strokeWidth: Dp = 2.dp, modifier: Modifier = Modifier) {
    CircularProgressIndicator(modifier.size(size), color = LocalPalette.current.textSecondary, strokeWidth = strokeWidth)
}

/** Сообщение внутри существующего контента, без перекрытия и потери результатов. */
@Composable
internal fun AppInlineNotice(message: String, warning: Boolean = false, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val tint = if (warning) p.error else p.textSecondary
    val shape = RoundedCornerShape(UiMetrics.nestedRadius)
    Row(modifier.fillMaxWidth().clip(shape).background(tint.copy(alpha = 0.08f))
        .border(1.dp, tint.copy(alpha = 0.16f), shape).padding(10.dp)
        .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
        Icon(painterResource(R.drawable.ic_info), null, Modifier.size(18.dp), tint = tint)
        Text(message, Modifier.weight(1f), color = if (warning) tint else p.text, style = UiTextStyles.screenSubtitle)
    }
}
