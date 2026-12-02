package com.mok.buylist.ui

import android.annotation.SuppressLint
import android.net.http.SslError
import android.webkit.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.mok.buylist.data.*
import com.mok.buylist.ui.theme.LocalPalette
import kotlinx.coroutines.*
import org.json.JSONTokener

@Composable
internal fun X5DiagnosticSheet(onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf(X5DiagnosticSource.CHIZHIK) }
    var code by remember { mutableStateOf(source.exampleCode) }
    var mode by remember { mutableStateOf(source.defaultMode) }
    var query by remember { mutableStateOf("Колбаса") }
    var limit by remember { mutableStateOf("12") }
    var offset by remember { mutableStateOf("") }
    val results = remember { mutableStateListOf<X5DiagnosticResult>() }
    var webUrl by remember { mutableStateOf<String?>(null) }
    var webAttempt by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val dismissKeyboard = rememberDismissKeyboard()
    val request = remember(source, code, mode, query, limit, offset) {
        X5DiagnosticRequest(source, code.trim().uppercase(java.util.Locale.ROOT), mode, query,
            limit.toIntOrNull() ?: 0, if (offset.isBlank()) null else offset.toIntOrNull() ?: -1)
    }
    val url = remember(request) { runCatching { request.url() }.getOrNull() }
    fun reset() { results.clear(); webUrl = null }
    fun record(value: X5DiagnosticResult) {
        results.removeAll { it.transport == value.transport }
        results.add(value)
    }
    AppSheet(onDismissRequest = {
        job?.cancel(); onDismiss()
    }, containerColor = p.sheet, title = { SheetHeader("Диагностика X5") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
            FilterSelect("Магазин", source.label, X5DiagnosticSource.entries.map { it.label }) {
                if (!busy) { source = X5DiagnosticSource.entries[it]; code = source.exampleCode; mode = source.defaultMode; reset() }
            }
            SheetTextField(code, { if (!busy) { code = it.take(12); reset() } }, "Код магазина", readOnly = busy)
            Text("Код тестовый, адрес не подтверждён.", color = p.textSecondary, fontSize = 12.sp)
            FilterSelect("Режим", mode, listOf("store", "delivery")) {
                if (!busy) { mode = listOf("store", "delivery")[it]; reset() }
            }
            SheetTextField(query, { if (!busy) { query = it.take(200); reset() } }, "Поисковый запрос", readOnly = busy)
            Row(horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                Column(Modifier.weight(1f)) {
                    SheetTextField(limit, { if (!busy) { limit = it.filter(Char::isDigit).take(2); reset() } },
                        "Limit", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), readOnly = busy)
                }
                Column(Modifier.weight(1f)) {
                    SheetTextField(offset, { if (!busy) { offset = it.filter(Char::isDigit).take(5); reset() } },
                        "Offset", placeholder = "Не передавать", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), readOnly = busy)
                }
            }
            FreshCutSecondaryButton("Проверить HTTP", {
                if (url != null && !busy) {
                    dismissKeyboard(); webUrl = null; busy = true
                    job = scope.launch {
                        try { record(runX5HttpDiagnostic(request)) }
                        finally { busy = false }
                    }
                }
            }, enabled = url != null && !busy)
            FreshCutSecondaryButton("Проверить WebView", {
                if (url != null && !busy) { dismissKeyboard(); busy = true; webAttempt++; webUrl = url }
            }, enabled = url != null && !busy)
            if (busy) {
                FreshCutLoading("Выполняется запрос…", compact = true)
                FreshCutSecondaryButton("Отменить", {
                    if (webUrl != null) { webUrl = null; busy = false } else job?.cancel()
                })
            }
            webUrl?.let { address ->
                key(address, webAttempt) {
                    X5DiagnosticWebView(address) {
                        record(it); busy = false
                    }
                }
            }
            if (results.isNotEmpty()) {
                val report = remember(results.toList()) { results.joinToString(",\n", "[\n", "\n]") { it.report() } }
                results.forEach { response ->
                    Text(response.transport + " · " + (response.status?.let { "HTTP $it" } ?: "Статус HTTP неизвестен") +
                        " · " + response.elapsedMs + " мс", color = p.text, fontSize = 14.sp)
                }
                FreshCutSecondaryButton("Копировать лог", {
                    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("X5", report))
                })
                FreshCutSecondaryButton("Поделиться логом", {
                    val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_TEXT, report)
                    }
                    context.startActivity(android.content.Intent.createChooser(intent, "Диагностика X5"))
                })
                SelectionContainer { Text(report, color = p.text, fontFamily = FontFamily.Monospace, fontSize = 12.sp) }
            }
        }
    })
}

/** Only the exact public API URL is loaded. No JS bridge, custom cookies, header spoofing,
 * automatic challenges or authentication. A rendered JSON page does not prove HTTP 200:
 * WebViewClient reports main-frame errors but does not expose a successful status. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun X5DiagnosticWebView(url: String, onResult: (X5DiagnosticResult) -> Unit) {
    val context = LocalContext.current
    val currentResult by rememberUpdatedState(onResult)
    val web = remember(url, context) { WebView(context) }
    var finished by remember(url) { mutableStateOf(false) }
    val start = remember(url) { System.nanoTime() }
    fun finish(status: Int?, outcome: String, summary: kotlinx.serialization.json.JsonObject? = null) {
        if (finished) return
        finished = true
        currentResult(X5DiagnosticResult("WebView", url, status,
            (System.nanoTime() - start) / 1_000_000, outcome, summary = summary))
    }
    DisposableEffect(web) {
        web.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            domStorageEnabled = false
            blockNetworkImage = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                // Refuse redirects and unrelated top-level navigation for an anonymous API probe.
                if (request.isForMainFrame && request.url.toString() != url) {
                    finish(null, "navigation_not_followed")
                    return true
                }
                return false
            }
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                if (request.isForMainFrame) finish(errorResponse.statusCode, "http_error")
            }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) finish(null, "webview_error:" + error.errorCode)
            }
            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                finish(null, "ssl_error")
            }
            override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String) {
                handler.cancel()
                finish(null, "authentication_required")
            }
            override fun onPageFinished(view: WebView, loaded: String) {
                if (finished) return
                if (loaded != url || view.url != url) { finish(null, "navigation_changed"); return }
                // Read only the already rendered public response. No network request from JavaScript.
                view.evaluateJavascript("(function(){return (document.body ? document.body.innerText : '').slice(0,2000001);})()") { encoded ->
                    if (finished) return@evaluateJavascript
                    val raw = runCatching { JSONTokener(encoded ?: "null").nextValue() as? String }.getOrNull()
                    if (raw == null || raw.length > X5_MAX_RESPONSE) finish(null, "response_unavailable")
                    else finish(null, "page_loaded", x5DiagnosticSummary(raw))
                }
            }
        }
        web.loadUrl(url)
        onDispose {
            finished = true
            web.stopLoading()
            web.webViewClient = WebViewClient()
        }
    }
    LaunchedEffect(web) {
        delay(30_000)
        if (!finished) { web.stopLoading(); finish(null, "timeout") }
    }
    AndroidView(factory = { web }, modifier = Modifier.fillMaxWidth().height(220.dp),
        onRelease = { it.stopLoading(); it.destroy() })
}
