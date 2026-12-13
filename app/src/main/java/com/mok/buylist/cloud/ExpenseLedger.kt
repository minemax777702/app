package com.mok.buylist.cloud

import kotlinx.serialization.json.*
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

internal data class ExpenseField(val key: String, val label: String, val kind: String, val required: Boolean,
    val unit: String = "", val options: List<String> = emptyList(), val defaultValue: String = "") {
    fun json(): JsonObject = buildJsonObject {
        put("key", key); put("label", label); put("kind", kind); put("required", required)
        if (kind == "decimal" && unit.isNotBlank()) put("unit", unit)
        if (kind == "choice") {
            put("options", JsonArray(options.map(::JsonPrimitive)))
            if (defaultValue.isNotBlank()) put("default", defaultValue)
        }
    }
}
internal data class ExpensePermission(val userId: String, val enabled: Boolean, val active: Boolean, val hasHistory: Boolean)
internal data class ExpenseDirectoryEntry(val id: String, val key: String, val name: String, val detail: String, val active: Boolean = true) {
    val label get() = listOf(name, detail).filter { it.isNotBlank() }.joinToString(" · ")
}
internal data class ExpenseCategory(val id: String, val name: String, val fields: List<ExpenseField>,
    val quantityField: String?, val active: Boolean, val users: List<ExpensePermission>, val directory: List<ExpenseDirectoryEntry>) {
    fun writableUsers(account: String, admin: Boolean) = users.filter {
        active && it.active && it.enabled && (admin || it.userId == account)
    }.map { it.userId }
    val quantity get() = fields.firstOrNull { it.key == quantityField }
    fun display(field: ExpenseField, value: String): String = when (field.kind) {
        "directory" -> directory.firstOrNull { it.id == value && it.key == field.key }?.label ?: "Неизвестная запись"
        "decimal" -> listOf(value.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString()?.replace('.', ',') ?: value,
            field.unit).filter { it.isNotBlank() }.joinToString(" ")
        else -> value
    }
}
internal data class ExpenseConfig(val account: String, val administrator: Boolean, val categories: List<ExpenseCategory>) {
    fun forPerson(person: CloudPerson?) = takeIf {
        person?.let { it.id == account && it.active && it.admin == administrator } == true
    }
    val visibleCategories get() = categories.filter { c ->
        (administrator && c.active) || c.writableUsers(account, administrator).isNotEmpty() ||
            c.users.any { it.hasHistory && (administrator || it.userId == account) }
    }
}
internal data class LedgerExpense(val id: String, val userId: String, val date: LocalDate,
    val amount: Long, val revision: Long, val attributes: Map<String, String>)
internal data class ExpenseDailyPrice(val date: LocalDate, val price: Long)
internal data class LedgerPage(val amount: Long, val count: Long, val entries: List<LedgerExpense>, val hasMore: Boolean,
    val quantity: BigDecimal?, val averagePrice: Long?, val series: List<ExpenseDailyPrice>, val offline: Boolean = false)

internal val expenseDateFormat: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)

internal fun parseExpenseDate(value: String, today: LocalDate): LocalDate? =
    runCatching { LocalDate.parse(value.trim(), expenseDateFormat) }.getOrNull()
        ?.takeIf { !it.isBefore(LocalDate.of(1900, 1, 1)) && !it.isAfter(today) }

internal fun parseExpenseQuantity(value: String): BigDecimal? {
    val normalized = value.trim().replace(',', '.')
    if (!normalized.matches(Regex("""\d{1,7}(?:\.\d{1,3})?"""))) return null
    return normalized.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO && it <= BigDecimal("1000000") }
}
internal fun parseExpenseMoney(value: String): Long? {
    val normalized = value.trim().replace(',', '.')
    if (!normalized.matches(Regex("""\d{1,7}(?:\.\d{1,2})?"""))) return null
    return runCatching { normalized.toBigDecimal().movePointRight(2).longValueExact() }.getOrNull()
        ?.takeIf { it in 1L..100_000_000L }
}

internal fun expenseUnitPrice(amount: Long, quantity: BigDecimal?): Long? =
    quantity?.takeIf { it > BigDecimal.ZERO }?.let {
        runCatching { BigDecimal.valueOf(amount).divide(it, 0, RoundingMode.HALF_UP).longValueExact() }.getOrNull()
    }

internal enum class ExpenseCalculationMode { AMOUNT_QUANTITY, QUANTITY_PRICE, AMOUNT_PRICE }
internal data class ExpenseCalculation(val amount: Long, val quantity: BigDecimal, val unitPrice: Long)
internal fun calculateExpense(mode: ExpenseCalculationMode, amount: Long?, quantity: BigDecimal?, price: Long?): ExpenseCalculation? {
    if (amount != null && amount !in 1L..100_000_000L || price != null && price <= 0 ||
        quantity != null && (quantity <= BigDecimal.ZERO || quantity > BigDecimal("1000000"))) return null
    return runCatching {
        val total: Long
        val volume: BigDecimal
        when (mode) {
            ExpenseCalculationMode.AMOUNT_QUANTITY -> { total = amount ?: return null; volume = quantity ?: return null }
            ExpenseCalculationMode.QUANTITY_PRICE -> {
                volume = quantity ?: return null
                total = volume.multiply(BigDecimal.valueOf(price ?: return null)).setScale(0, RoundingMode.HALF_UP).longValueExact()
            }
            ExpenseCalculationMode.AMOUNT_PRICE -> {
                total = amount ?: return null
                volume = BigDecimal.valueOf(total).divide(BigDecimal.valueOf(price ?: return null), 3, RoundingMode.HALF_UP)
            }
        }
        if (total !in 1L..100_000_000L || volume <= BigDecimal.ZERO || volume > BigDecimal("1000000")) return null
        ExpenseCalculation(total, volume, expenseUnitPrice(total, volume) ?: return null)
    }.getOrNull()
}

internal enum class ExpenseInputField { QUANTITY, PRICE, AMOUNT }

/** Only manually entered values are inputs. Calculated values are never fed
 * back into the next calculation unless the user explicitly edits them. */
internal data class ExpenseInputDraft(
    val quantity: String = "",
    val price: String = "",
    val amount: String = "",
    val sources: List<ExpenseInputField> = emptyList(),
) {
    val calculation: ExpenseCalculation?
        get() {
            if (sources.size != 2) return null
            val volume = parseExpenseQuantity(quantity).takeIf { ExpenseInputField.QUANTITY in sources }
            val total = parseExpenseMoney(amount).takeIf { ExpenseInputField.AMOUNT in sources }
            val unitPrice = parseExpenseMoney(price).takeIf { ExpenseInputField.PRICE in sources }
            val mode = when {
                ExpenseInputField.AMOUNT !in sources -> ExpenseCalculationMode.QUANTITY_PRICE
                ExpenseInputField.QUANTITY !in sources -> ExpenseCalculationMode.AMOUNT_PRICE
                else -> ExpenseCalculationMode.AMOUNT_QUANTITY
            }
            return calculateExpense(mode, total, volume, unitPrice)
        }

    fun text(field: ExpenseInputField): String {
        if (field in sources) return when (field) {
            ExpenseInputField.QUANTITY -> quantity
            ExpenseInputField.PRICE -> price
            ExpenseInputField.AMOUNT -> amount
        }
        val result = calculation ?: return ""
        return when (field) {
            ExpenseInputField.QUANTITY -> result.quantity.stripTrailingZeros().toPlainString().replace('.', ',')
            ExpenseInputField.PRICE -> moneyText(result.unitPrice)
            ExpenseInputField.AMOUNT -> moneyText(result.amount)
        }
    }

    fun edit(field: ExpenseInputField, value: String): ExpenseInputDraft {
        if (value == text(field)) return this
        val next = (listOf(field) + sources.filterNot { it == field }).take(2)
        fun input(candidate: ExpenseInputField): String = when {
            candidate == field -> value
            candidate in next -> text(candidate)
            else -> ""
        }
        return ExpenseInputDraft(input(ExpenseInputField.QUANTITY), input(ExpenseInputField.PRICE),
            input(ExpenseInputField.AMOUNT), next)
    }

    companion object {
        private fun moneyText(value: Long) = BigDecimal.valueOf(value, 2).toPlainString().replace('.', ',')
        fun fromReceipt(amount: Long, quantity: String) = ExpenseInputDraft(
            quantity = quantity.replace('.', ','), amount = moneyText(amount),
            sources = listOf(ExpenseInputField.QUANTITY, ExpenseInputField.AMOUNT),
        )
    }
}

private fun JsonObject.string(key: String) = get(key)?.jsonPrimitive?.contentOrNull.orEmpty()
private fun JsonObject.flag(key: String) = get(key)?.jsonPrimitive?.booleanOrNull == true
internal fun decodeExpenseConfig(account: String, admin: Boolean, raw: String): ExpenseConfig =
    ExpenseConfig(account, admin, Json.parseToJsonElement(raw).jsonArray.map { element ->
        val c = element.jsonObject
        ExpenseCategory(c.string("id"), c.string("name"), c.getValue("fields").jsonArray.map {
            val f = it.jsonObject
            ExpenseField(f.string("key"), f.string("label"), f.string("kind"), f.flag("required"), f.string("unit"),
                f["options"]?.jsonArray?.map { option -> option.jsonPrimitive.content }.orEmpty(), f.string("default"))
        }, c["quantity_field"]?.jsonPrimitive?.contentOrNull, c.flag("active"),
            c.getValue("users").jsonArray.map {
                val u = it.jsonObject
                ExpensePermission(u.string("user_id"), u.flag("enabled"), u.flag("active"), u.flag("has_history"))
            }.filter { admin || it.userId == account },
            c.getValue("directory").jsonArray.map {
                val d = it.jsonObject
                ExpenseDirectoryEntry(d.string("id"), d.string("key"), d.string("name"), d.string("detail"), d["active"]?.jsonPrimitive?.booleanOrNull ?: true)
            })
    })

internal fun decodeLedgerPage(raw: String): LedgerPage {
    val r = Json.parseToJsonElement(raw).jsonObject
    return LedgerPage(r.getValue("total_kopecks").jsonPrimitive.long, r.getValue("count").jsonPrimitive.long,
        r.getValue("entries").jsonArray.map {
            val e = it.jsonObject
            LedgerExpense(e.string("id"), e.string("user_id"), LocalDate.parse(e.string("expense_date")),
                e.getValue("amount_kopecks").jsonPrimitive.long, e.getValue("revision").jsonPrimitive.long,
                e.getValue("attributes").jsonObject.mapValues { (_, v) -> v.jsonPrimitive.content })
        }, r.flag("has_more"), r["quantity"]?.jsonPrimitive?.contentOrNull?.toBigDecimalOrNull(),
        r["average_price"]?.jsonPrimitive?.longOrNull, r.getValue("series").jsonArray.map {
            val point = it.jsonObject
            ExpenseDailyPrice(LocalDate.parse(point.string("expense_date")), point.getValue("price").jsonPrimitive.long)
        })
}
