package com.mok.buylist.ui

import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Locale

/** Presentation only: stored kopecks/grams and editable numeric inputs remain unchanged. */
internal fun formatUiMoney(kopecks: Long): String =
    NumberFormat.getNumberInstance(Locale.forLanguageTag("ru-RU")).apply {
        minimumFractionDigits = 2
        maximumFractionDigits = 2
    }.format(BigDecimal.valueOf(kopecks, 2)) + " ₽"

internal fun formatUiWeight(grams: Long): String =
    NumberFormat.getNumberInstance(Locale.forLanguageTag("ru-RU")).apply {
        minimumFractionDigits = 0
        maximumFractionDigits = 3
    }.format(BigDecimal.valueOf(grams, 3)) + " кг"

private val receiptDateFormatter = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm", Locale.forLanguageTag("ru-RU"))

/** Только отображение: локальное время чека не переводится в другой часовой пояс. */
internal fun formatUiReceiptDate(raw: String): String {
    val value = raw.trim()
    val parsed = runCatching { java.time.LocalDateTime.parse(value) }.getOrNull()
        ?: runCatching { java.time.OffsetDateTime.parse(value).toLocalDateTime() }.getOrNull()
        ?: return raw
    return parsed.format(receiptDateFormatter)
}

internal fun formatUiCount(count: Int, one: String, few: String, many: String): String {
    val mod100 = kotlin.math.abs(count.toLong()) % 100
    val word = when {
        mod100 in 11L..14L -> many
        mod100 % 10 == 1L -> one
        mod100 % 10 in 2L..4L -> few
        else -> many
    }
    return "$count $word"
}
