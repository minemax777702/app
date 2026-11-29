package com.mok.buylist.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection
import java.math.BigDecimal

internal class ReceiptApiException(message: String) : Exception(message)

internal data class FiscalQr(val raw: String, val fn: String, val fd: String, val fp: String, val total: Long) {
    fun matches(document: ReceiptDocument): Boolean =
        fn == document.fn && fd.trimStart('0') == document.fd.trimStart('0') &&
            fp.trimStart('0') == document.fp.trimStart('0') && total == document.total
}

internal fun parseFiscalQr(raw: String): FiscalQr? {
    val text = raw.trim()
    if (text.length !in 30..300) return null
    val parts = text.split('&').map { it.split('=', limit = 2) }
    if (parts.any { it.size != 2 } || parts.map { it[0] }.distinct().size != parts.size) return null
    val values = parts.associate { it[0] to it[1] }
    if (values.keys != setOf("t", "s", "fn", "i", "fp", "n") || values["n"] != "1") return null
    if (values["t"]?.matches(Regex("""\d{8}T\d{4}(?:\d{2})?""")) != true) return null
    val totalText = values.getValue("s")
    if (!totalText.matches(Regex("""\d{1,10}(?:\.\d{1,2})?"""))) return null
    val total = runCatching { BigDecimal(totalText).movePointRight(2).longValueExact() }.getOrNull() ?: return null
    if (!listOf("fn", "i", "fp").all { values[it]?.matches(Regex("""\d{1,20}""")) == true }) return null
    return FiscalQr(text, values.getValue("fn"), values.getValue("i"), values.getValue("fp"), total)
}

internal fun receiptApiForm(qr: FiscalQr, token: String): String {
    require(token.isNotBlank() && token.length <= 1024)
    return listOf("qrraw" to qr.raw, "token" to token).joinToString("&") { (key, value) ->
        key + "=" + URLEncoder.encode(value, "UTF-8")
    }
}

internal fun parseReceiptApiResponse(raw: String, qr: FiscalQr): ReceiptDocument {
    val root = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
        ?: throw ReceiptApiException("Сервис вернул неверный ответ")
    val code = (root["code"] as? JsonPrimitive)?.contentOrNull
    if (code != "1") throw ReceiptApiException(when (code) {
        "401", "403" -> "Проверьте API-токен"
        "429" -> "Лимит запросов исчерпан. Повторите позже"
        else -> "Чек пока не получен. Повторите позже или импортируйте JSON"
    })
    val document = runCatching { parseReceiptJson(raw) }.getOrElse {
        throw ReceiptApiException("Не удалось разобрать данные чека. Попробуйте импорт JSON")
    }
    if (!qr.matches(document)) throw ReceiptApiException("Реквизиты ответа не совпадают с QR-кодом")
    return document
}

internal object ReceiptApi {
    suspend fun fetch(qr: FiscalQr, token: String): ReceiptDocument = withContext(Dispatchers.IO) {
        val request = receiptApiForm(qr, token).toByteArray(Charsets.UTF_8)
        val connection = URL("https://proverkacheka.com/api/v1/check/get").openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.useCaches = false
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            connection.setRequestProperty("Accept", "application/json")
            connection.setFixedLengthStreamingMode(request.size)
            connection.outputStream.use { it.write(request) }
            val status = connection.responseCode
            if (status !in 200..299) throw ReceiptApiException(when (status) {
                401, 403 -> "Проверьте API-токен"
                429 -> "Лимит запросов исчерпан. Повторите позже"
                else -> "Сервис недоступен (HTTP $status)"
            })
            val raw = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > 2_000_000) throw ReceiptApiException("Ответ слишком большой")
                    output.write(buffer, 0, count)
                }
                output.toString("UTF-8")
            }
            parseReceiptApiResponse(raw, qr)
        } finally { connection.disconnect() }
    }
}
