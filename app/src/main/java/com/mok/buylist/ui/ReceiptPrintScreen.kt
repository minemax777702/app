package com.mok.buylist.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mok.buylist.data.*
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles

@Composable
internal fun ReceiptPrintScreen(print: ReceiptPrint, title: String, onBack: () -> Unit, tabs: @Composable () -> Unit = {}) {
    val p = LocalPalette.current
    val context = LocalContext.current
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(p.background).navigationBarsPadding()) {
        SubScreenHeader(title, onBack)
        tabs()
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(print.store, color = p.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text(print.date, color = p.textSecondary, style = UiTextStyles.bodySmall)
            }
            item {
                ReceiptPrintColumns("Продукт", "Цена за ед.", "Кол-во", "Сумма", true)
                HorizontalDivider(color = p.line)
            }
            items(print.rows) { row ->
                ReceiptPrintColumns(row.name, row.unitPrice?.let { receiptMoney(it) + row.unit } ?: "—",
                    row.amount, row.total?.let(::receiptMoney) ?: "—")
                HorizontalDivider(color = p.line)
            }
            item {
                FreshCutDetailLine("Итого", receiptMoney(print.total))
                if (print.unknown > 0) Text("Без цены: ${formatUiCount(print.unknown, "позиция", "позиции", "позиций")}. Они не включены в итог.", color = p.textSecondary, style = UiTextStyles.bodySmall)
            }
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SheetActionButton(onClick = {
                val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, print.asText())
                context.startActivity(Intent.createChooser(intent, "Поделиться чеком"))
            }) { Text("Поделиться") }
            FreshCutSecondaryButton("Скопировать", {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Чек", print.asText()))
            })
        }
    }
}

@Composable
private fun ReceiptPrintColumns(name: String, price: String, quantity: String, sum: String, heading: Boolean = false) {
    val p = LocalPalette.current
    val color = if (heading) p.textSecondary else p.text
    val weight = if (heading) FontWeight.SemiBold else FontWeight.Normal
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(name, Modifier.weight(1.8f), color = color, style = UiTextStyles.caption, fontWeight = weight)
        Text(price, Modifier.weight(1.05f), color = color, style = UiTextStyles.caption, fontWeight = weight, textAlign = TextAlign.End)
        Text(quantity, Modifier.weight(0.8f), color = color, style = UiTextStyles.caption, fontWeight = weight, textAlign = TextAlign.End)
        Text(sum, Modifier.weight(1.05f), color = color, style = UiTextStyles.caption, fontWeight = weight, textAlign = TextAlign.End)
    }
}
