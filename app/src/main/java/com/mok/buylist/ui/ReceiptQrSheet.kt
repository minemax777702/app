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

internal fun validReceiptQr(text: String): Boolean = com.mok.buylist.data.parseFiscalQr(text) != null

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
