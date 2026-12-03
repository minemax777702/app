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

/** Единая карточка поиска для сохранённых товаров и витрин магазинов. */
@Composable
internal fun CatalogResultCard(
    name: String,
    storeLabel: String,
    row: ProductSearchRow,
    weighted: Boolean,
    comparison: String = "",
    image: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    val subtitle = catalogResultSubtitle(storeLabel, row.normalized?.label(), weighted, comparison)
    val price = catalogResultPrice(row.price, weighted)
    FreshCutListRow(
        icon = com.mok.buylist.R.drawable.ic_package,
        title = name,
        subtitle = subtitle,
        value = price,
        onClick = onClick,
        leading = image,
        showChevron = false,
    )
}

internal fun catalogResultSubtitle(storeLabel: String, normalized: String?, weighted: Boolean, comparison: String): String =
    listOfNotNull(storeLabel.takeIf { it.isNotBlank() }, normalized?.takeIf { !weighted && it.isNotBlank() },
        comparison.takeIf { it.isNotBlank() }).joinToString(" · ")

internal fun catalogResultPrice(price: Long?, weighted: Boolean): String =
    price?.let { formatUiMoney(it) + if (weighted) "/кг" else "" } ?: "—"

@Composable
internal fun LocalProductResultRow(
    row: ProductSearchRow,
    comparison: String = "",
    onSelect: (com.mok.buylist.data.CustomProduct) -> Unit,
) {
    val product = row.custom ?: return
    val store = if (com.mok.buylist.data.magnitExternalId(product.id) != null) "Магнит" else "Свой товар"
    CatalogResultCard(
        name = product.name,
        storeLabel = store,
        row = row,
        weighted = product.isWeighted,
        comparison = comparison,
        image = { CustomProductImage(product.id, Modifier.size(UiMetrics.touchTarget)) },
        onClick = { onSelect(product) },
    )
}
