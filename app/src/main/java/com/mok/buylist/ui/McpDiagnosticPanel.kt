package com.mok.buylist.ui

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
import com.mok.buylist.data.readMcpResponse
import com.mok.buylist.ui.theme.LocalPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private class DiagnosticMcp {
    private var sequence = 0
    private var session: String? = null
    private var protocol = "2025-03-26"
    private var initialized = false

    suspend fun request(method: String, params: JSONObject = JSONObject(), notification: Boolean = false): JSONObject =
        withContext(Dispatchers.IO) {
            val id = ++sequence
            val body = JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params)
            if (!notification) body.put("id", id)
            val c = URL("https://mcp.lenta.com/mcp").openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.requestMethod = "POST"
                c.connectTimeout = 12000
                c.readTimeout = 20000
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("Accept", "application/json, text/event-stream")
                c.setRequestProperty("MCP-Protocol-Version", protocol)
                session?.let { c.setRequestProperty("Mcp-Session-Id", it) }
                c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val status = c.responseCode
                c.getHeaderField("Mcp-Session-Id")?.let { session = it }
                if (status !in 200..299) {
                    val error = c.errorStream?.use { stream -> stream.bufferedReader(Charsets.UTF_8).use { reader -> val buffer = CharArray(16000); val count = reader.read(buffer); if (count > 0) String(buffer, 0, count) else "" } }.orEmpty()
                    return@withContext JSONObject().put("httpStatus", status).put("error", error)
                }
                if (notification || status == 202 || status == 204) return@withContext JSONObject()
                val started = System.nanoTime()
                val raw = c.inputStream.use { input ->
                    readMcpResponse(c.contentType, input, checkDeadline = {
                        check(System.nanoTime() - started < 45_000_000_000L) { "Превышено время ожидания" }
                    }) { candidate -> runCatching { JSONObject(candidate).optInt("id") == id }.getOrDefault(false) }
                }
                JSONObject(raw)
            } finally { c.disconnect() }
        }

    suspend fun discover(): List<JSONObject> {
        if (!initialized) {
            val init = request("initialize", JSONObject().put("protocolVersion", protocol)
                .put("capabilities", JSONObject()).put("clientInfo", JSONObject().put("name", "BuyList diagnostics").put("version", "1")))
            init.optJSONObject("result")?.let {
                protocol = it.optString("protocolVersion", protocol)
                request("notifications/initialized", notification = true)
                initialized = true
            }
        }
        val result = mutableListOf<JSONObject>()
        val seen = mutableSetOf<String>()
        var cursor = ""
        do {
            val args = JSONObject()
            if (cursor.isNotEmpty()) args.put("cursor", cursor)
            val reply = request("tools/list", args)
            val page = reply.optJSONObject("result") ?: error(reply.toString(2))
            val tools = page.getJSONArray("tools")
            for (i in 0 until tools.length()) result.add(tools.getJSONObject(i))
            cursor = page.optString("nextCursor")
        } while (cursor.isNotBlank() && seen.add(cursor))
        return result
    }
}

private fun diagnosticValue(raw: String, schema: JSONObject): Any {
    val type = schema.optString("type", "string")
    return when (type) {
        "integer" -> raw.toLong()
        "number" -> raw.toBigDecimal()
        "boolean" -> raw.toBooleanStrict()
        "object" -> JSONObject(raw)
        "array" -> JSONArray(raw)
        "null" -> JSONObject.NULL
        else -> raw
    }
}

private fun diagnosticFields(value: Any?, path: String = "", depth: Int = 0): List<Pair<String, String>> {
    if (depth > 40) return listOf(path to value.toString())
    return when (value) {
        is JSONObject -> value.keys().asSequence().flatMap { key ->
            diagnosticFields(value.opt(key), if (path.isEmpty()) key else "$path.$key", depth + 1).asSequence()
        }.toList().ifEmpty { listOf(path to "{}") }
        is JSONArray -> (0 until value.length()).flatMap { diagnosticFields(value.opt(it), "$path[$it]", depth + 1) }
            .ifEmpty { listOf(path to "[]") }
        else -> listOf(path to (value?.toString() ?: "null"))
    }
}

private fun diagnosticExplanation(path: String): String = when (path.substringAfterLast('.')) {
    "price" -> "Цена, возвращённая источником; единица цены отдельно не подтверждена."
    "isWeight" -> "Признак весового товара."
    "quantityUnit" -> "Единица количества источника."
    "weightGrams" -> "Базовое количество для заказа, не ограничивает вес покупки в магазине."
    "pricePerKg" -> "Цена за килограмм, используется для весовых товаров."
    "pricePerKgRegular" -> "Обычная цена за килограмм без карты."
    "priceRegular" -> "Обычная цена."
    "priceType" -> "Тип цены."
    "package" -> "Фасовка; не обязательно единица цены."
    "stock" -> "Остаток по данным источника."
    "id" -> "Идентификатор."
    "ean", "barcode" -> "Штрихкод."
    "storeId" -> "Идентификатор магазина."
    "channel" -> "Канал продаж."
    "name" -> "Название."
    else -> "Описание поля источником не предоставлено."
}

@Composable
internal fun McpDiagnosticPanel() {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val client = remember { DiagnosticMcp() }
    var tools by remember { mutableStateOf(emptyList<JSONObject>()) }
    var selected by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf<JSONObject?>(null) }
    var sent by remember { mutableStateOf("") }
    var elapsed by remember { mutableStateOf(0L) }
    var tab by remember { mutableIntStateOf(0) }
    val values = remember(selected) { mutableStateMapOf<String, String>() }
    val enabledFields = remember(selected) { mutableStateMapOf<String, Boolean>() }
    val tool = tools.firstOrNull { it.optString("name") == selected }
    val schema = tool?.optJSONObject("inputSchema") ?: JSONObject()
    val properties = schema.optJSONObject("properties") ?: JSONObject()
    val required = schema.optJSONArray("required") ?: JSONArray()
    val requiredKeys = (0 until required.length()).map { required.getString(it) }.toSet()
    val keys = properties.keys().asSequence().toList()
    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failure = ""
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { failure = e.message ?: "Ошибка запроса" }
            finally { busy = false }
        }
    }
    LaunchedEffect(Unit) {
        run {
            tools = client.discover()
            selected = tools.firstOrNull { it.optString("name") == "storefront_products_search" }?.optString("name")
                ?: tools.firstOrNull()?.optString("name").orEmpty()
        }
    }
    FilterSelect("Источник", "Лента MCP", listOf("Лента MCP")) {}
    FreshCutSecondaryButton(if (busy) "Выполняется…" else "Обновить методы", {
        run {
            tools = client.discover()
            if (tools.none { it.optString("name") == selected })
                selected = tools.firstOrNull { it.optString("name") == "storefront_products_search" }?.optString("name")
                    ?: tools.firstOrNull()?.optString("name").orEmpty()
        }
    }, enabled = !busy)
    if (tools.isNotEmpty()) {
        val names = tools.map { it.getString("name") }
        FilterSelect("Метод", selected, names) { if (!busy) { selected = names[it]; reply = null; sent = "" } }
        tool?.optString("description")?.takeIf { it.isNotBlank() }?.let { Text(it, color = p.textSecondary, fontSize = 13.sp) }
        keys.forEach { name ->
            val field = properties.optJSONObject(name) ?: JSONObject()
            val type = field.optString("type", "string")
            val mandatory = name in requiredKeys
            val active = mandatory || enabledFields[name] == true
            if (!mandatory) FilterSelect(name, if (active) "Передать" else "Не передавать", listOf("Не передавать", "Передать")) {
                if (!busy) enabledFields[name] = it == 1
            }
            if (active) {
                val options = field.optJSONArray("enum")?.let { a -> (0 until a.length()).map { a.get(it).toString() } }
                    ?: if (type == "boolean") listOf("false", "true") else emptyList()
                val default = field.opt("default")?.toString() ?: options.firstOrNull().orEmpty()
                val value = values[name] ?: default
                if (options.isNotEmpty()) FilterSelect("$name ($type)", value, options) { if (!busy) values[name] = options[it] }
                else SheetTextField(value, { values[name] = it }, "$name ($type)" + if (mandatory) " *" else "",
                    keyboardOptions = KeyboardOptions(keyboardType = when (type) {
                        "integer" -> KeyboardType.Number
                        "number" -> KeyboardType.Decimal
                        else -> KeyboardType.Text
                    }), readOnly = busy)
                field.optString("description").takeIf { it.isNotBlank() }?.let { Text(it, color = p.textSecondary, fontSize = 12.sp) }
            }
        }
        val readOnlyMethod = selected in setOf("storefront_products_search", "storefront_product_details")
            || (tool?.optJSONObject("annotations")?.optBoolean("readOnlyHint") == true &&
                tool?.optJSONObject("annotations")?.optBoolean("destructiveHint") != true)
        if (!readOnlyMethod) Text("Метод доступен для просмотра схемы. Выполнение разрешено только для методов чтения.", color = p.textSecondary, fontSize = 13.sp)
        FreshCutSecondaryButton("Выполнить запрос", {
            run {
                reply = null
                val args = JSONObject()
                keys.filter { it in requiredKeys || enabledFields[it] == true }.forEach { name ->
                    val field = properties.getJSONObject(name)
                    val fallback = field.opt("default")?.toString() ?: field.optJSONArray("enum")?.opt(0)?.toString()
                        ?: if (field.optString("type") == "boolean") "false" else ""
                    val raw = values[name] ?: fallback
                    args.put(name, diagnosticValue(raw, field))
                }
                val params = JSONObject().put("name", selected).put("arguments", args)
                sent = params.toString(2)
                val started = System.nanoTime()
                reply = client.request("tools/call", params)
                elapsed = (System.nanoTime() - started) / 1_000_000
                tab = 0
            }
        }, enabled = !busy && readOnlyMethod)
    }
    if (failure.isNotBlank()) SelectionContainer { Text(failure, color = p.error) }
    reply?.let { result ->
        Text("Ответ · $elapsed мс", color = p.textSecondary, fontSize = 13.sp)
        FreshCutTabs(listOf("Поля", "JSON", "Запрос"), tab, { tab = it })
        val decoded = remember(result) {
            val content = result.optJSONObject("result")?.optJSONArray("content")
            val parts = JSONArray()
            if (content != null) for (i in 0 until content.length()) {
                val raw = content.optJSONObject(i)?.optString("text").orEmpty()
                if (raw.isNotBlank()) parts.put(runCatching { JSONObject(raw) }.getOrElse { raw })
            }
            JSONObject().put("response", result).put("decodedContent", parts)
        }
        val log = remember(decoded, sent, elapsed) { "Запрос:\n$sent\nОтвет ($elapsed мс):\n" + decoded.toString(2) }
        val context = LocalContext.current
        FreshCutSecondaryButton("Копировать полный лог", {
            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("MCP", log))
        })
        FreshCutSecondaryButton("Поделиться логом", {
            val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_TEXT, log)
            }
            context.startActivity(android.content.Intent.createChooser(intent, "Экспорт лога MCP"))
        })
        SelectionContainer {
            if (tab == 0) {
                val fields = remember(decoded) { diagnosticFields(decoded) }
                var limit by remember(decoded) { mutableIntStateOf(50) }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    fields.take(limit).forEach { (path, value) ->
                        Text(path, color = p.textSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        Text(value, color = p.text, fontSize = 14.sp)
                        Text(diagnosticExplanation(path), color = p.textSecondary, fontSize = 12.sp)
                    }
                    if (fields.size > limit) FreshCutSecondaryButton("Показать ещё · ${fields.size - limit}", { limit += 50 })
                }
            } else Text(if (tab == 1) decoded.toString(2) else sent, color = p.text, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        }
    }
}
