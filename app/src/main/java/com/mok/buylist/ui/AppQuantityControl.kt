package com.mok.buylist.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mok.buylist.ui.theme.LocalPalette

/** Штучное количество и вес используют одну панель; действия передаются вызывающим экраном. */
@Composable
internal fun AppQuantityControl(
    amount: String,
    quantity: Int?,
    onQuantity: (Int) -> Unit,
    onAmountClick: () -> Unit,
    menu: @Composable () -> Unit = {},
) {
    val p = LocalPalette.current
    Row(Modifier.clip(RoundedCornerShape(UiMetrics.nestedRadius)).background(p.field),
        verticalAlignment = Alignment.CenterVertically) {
        if (quantity != null) QuantityButton("−", "Уменьшить количество", quantity > 1) {
            onQuantity(quantity - 1)
        }
        Box {
            Box(
                Modifier.widthIn(min = UiMetrics.touchTarget).heightIn(min = UiMetrics.touchTarget)
                    .clickable(role = Role.Button, onClick = onAmountClick)
                    .semantics { contentDescription = "Количество: $amount. Действия с товаром" }
                    .padding(horizontal = UiMetrics.compactGap),
                contentAlignment = Alignment.Center,
            ) {
                Text(amount, color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            }
            menu()
        }
        if (quantity != null) QuantityButton("+", "Увеличить количество", quantity < 999) {
            onQuantity(quantity + 1)
        }
    }
}

@Composable
private fun QuantityButton(symbol: String, label: String, enabled: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(Modifier.size(UiMetrics.touchTarget)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = label },
        contentAlignment = Alignment.Center) {
        Text(symbol, color = if (enabled) p.text else p.disabledInk,
            fontSize = 20.sp, fontWeight = FontWeight.Medium)
    }
}
