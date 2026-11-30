package com.mok.buylist.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mok.buylist.ui.theme.LocalPalette

/** Один сценарий получения кассового чека для импорта и сверки. */
@Composable
internal fun ReceiptQrActions(configured: Boolean?, busy: Boolean, hasQr: Boolean, onScan: () -> Unit, onRetry: () -> Unit) {
    val p = LocalPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (configured == false) {
            Text("Для получения чеков войдите в аккаунт. Если API ещё не подключён, обратитесь к администратору.",
                color = p.textSecondary, fontSize = 14.sp)
        }
        SheetActionButton(enabled = configured == true && !busy, onClick = onScan) {
            Text(if (hasQr) "Сканировать другой чек" else "Сканировать QR чека")
        }
        if (hasQr) FreshCutSecondaryButton("Получить чек", onRetry, enabled = configured == true && !busy)
    }
}
