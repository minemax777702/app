package com.mok.buylist.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.mok.buylist.ui.theme.LocalPalette
import java.util.concurrent.atomic.AtomicBoolean

internal fun validReceiptQr(text: String): Boolean {
    if (text.length !in 30..300) return false
    val parts = text.split('&').map { it.split('=', limit = 2) }
    if (parts.any { it.size != 2 } || parts.map { it[0] }.distinct().size != parts.size) return false
    val values = parts.associate { it[0] to it[1] }
    return values["t"]?.matches(Regex("""\d{8}T\d{4}(?:\d{2})?""")) == true &&
        values["s"]?.matches(Regex("""\d+(?:\.\d{1,2})?""")) == true &&
        listOf("fn", "i", "fp").all { key -> values[key]?.matches(Regex("""\d{1,20}""")) == true } &&
        values["n"] == "1"
}

@Composable
internal fun ReceiptQrSheet(onCode: (String) -> Unit, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var failed by remember { mutableStateOf(false) }
    var raw by remember { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    val accepted = remember { AtomicBoolean(false) }
    val active = remember { AtomicBoolean(true) }
    val handler = remember { Handler(Looper.getMainLooper()) }
    val callback by rememberUpdatedState(onCode)
    DisposableEffect(Unit) { onDispose { active.set(false) } }
    LaunchedEffect(Unit) { if (!granted) permission.launch(Manifest.permission.CAMERA) }
    AppSheet(onDismissRequest = onDismiss, containerColor = p.sheet, title = { SheetHeader("QR-код чека") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (granted && !failed) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(UiMetrics.featureCardRadius)).background(p.field)) {
                        QrScanner(useFront = false, modifier = Modifier.fillMaxSize(), onCameraError = { failed = true },
                            onText = { code ->
                                if (validReceiptQr(code) && accepted.compareAndSet(false, true))
                                    handler.post { if (active.get()) callback(code) }
                            })
                    }
                } else FreshCutSecondaryButton(if (failed) "Повторить" else "Разрешить камеру", {
                    if (failed) failed = false else permission.launch(Manifest.permission.CAMERA)
                })
                SheetTextField(raw, { raw = it.take(300) }, "Или вставьте строку QR")
                Text("Наведите камеру на QR-код кассового чека.", color = p.textSecondary)
            }
        },
        confirmButton = { SheetActionButton(enabled = validReceiptQr(raw), onClick = {
            if (accepted.compareAndSet(false, true)) callback(raw)
        }) { Text("Подтвердить") } })
}
