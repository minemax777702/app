package com.mok.buylist.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mok.buylist.ui.theme.LocalPalette

/** Shared search sheet geometry and keyboard dismissal; result actions belong to callers. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProductPickerSheet(
    onDismiss: () -> Unit,
    title: String,
    heightFraction: Float = 0.98f,
    content: @Composable ColumnScope.(() -> Unit) -> Unit,
) {
    val p = LocalPalette.current
    AppModalSheet(
        onDismissRequest = onDismiss,
        containerColor = p.sheet,
        contentColor = p.text,
    ) {
        val dismissKeyboard = rememberDismissKeyboard()
        Column(Modifier.fillMaxWidth().imePadding().navigationBarsPadding().fillMaxHeight(heightFraction)
            .padding(start = UiMetrics.screenInset, end = UiMetrics.screenInset, bottom = UiMetrics.screenInset),
            verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
            SheetHeader(title)
            content(dismissKeyboard)
        }
    }
}

/** The two pickers share a result row while keeping context-specific selection callbacks. */
@Composable
internal fun LocalProductResultRow(
    row: ProductSearchRow,
    showNormalizedPrice: Boolean = false,
    onSelect: (com.mok.buylist.data.CustomProduct) -> Unit,
) {
    val product = row.custom ?: return
    val kind = if (com.mok.buylist.data.magnitExternalId(product.id) != null) {
        if (product.isWeighted) "Магнит · Весовой" else "Магнит"
    } else if (product.isWeighted) "Весовой товар" else "Свой товар"
    val subtitle = if (showNormalizedPrice) listOfNotNull(kind, row.normalized?.label()).joinToString(" · ") else kind
    FreshCutListRow(com.mok.buylist.R.drawable.ic_package, product.name, subtitle,
        value = row.price?.let(::formatUiMoney), onClick = { onSelect(product) },
        leading = if (com.mok.buylist.data.magnitExternalId(product.id) != null) { {
            CustomProductImage(product.id, Modifier.size(UiMetrics.touchTarget))
        } } else null)
}
