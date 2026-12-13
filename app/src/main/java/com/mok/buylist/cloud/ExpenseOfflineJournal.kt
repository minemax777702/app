package com.mok.buylist.cloud

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.File
import java.io.FileNotFoundException
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.LocalDate

/** Only the signed-in account's own expenses may enter the disk journal.
 * Administrative views of other users are deliberately never cached. */
internal data class ExpenseCachedCategory(val through: LocalDate, val rows: List<LedgerExpense>)
internal data class ExpenseMutation(
    val category: String,
    val row: LedgerExpense,
    val expectedRevision: Long?,
    val deleted: Boolean = false,
    val blocked: String? = null,
) {
    fun args(): JsonObject = buildJsonObject {
        put("category", category)
        put("entry_id", row.id)
        put("expected_revision", expectedRevision?.let(::JsonPrimitive) ?: JsonNull)
        if (!deleted) {
            put("target", row.userId); put("spent_on", row.date.toString()); put("amount", row.amount)
            put("values_json", JsonObject(row.attributes.mapValues { JsonPrimitive(it.value) }))
        }
    }

    /** Do not overwrite a newer server revision or resurrect a deleted row. */
    fun applyTo(rows: List<LedgerExpense>): List<LedgerExpense> {
        val existing = rows.firstOrNull { it.id == row.id }
        if (expectedRevision == null) {
            return if (!deleted && existing == null) rows + row.copy(revision = 0) else rows
        }
        if (existing?.revision != expectedRevision) return rows
        return rows.filterNot { it.id == row.id } +
            if (deleted) emptyList() else listOf(row.copy(revision = Math.addExact(expectedRevision, 1)))
    }
}

internal data class ExpenseSyncState(val account: String, val pending: Int, val blocked: Int,
    val pendingIds: Set<String>)

internal data class ExpenseLocalState(
    val config: JsonArray? = null,
    val admin: Boolean = false,
    val categories: Map<String, ExpenseCachedCategory> = emptyMap(),
    val mutations: List<ExpenseMutation> = emptyList(),
) {
    fun status(account: String) = ExpenseSyncState(account, mutations.count { it.blocked == null },
        mutations.count { it.blocked != null }, mutations.mapTo(hashSetOf()) { it.row.id })

    fun enqueue(mutation: ExpenseMutation): ExpenseLocalState {
        val previous = mutations.firstOrNull { it.row.id == mutation.row.id }
        check(previous == null || previous == mutation) { "Дождитесь синхронизации предыдущего изменения" }
        return if (previous != null) this else copy(mutations = mutations + mutation)
    }

    fun acknowledge(mutation: ExpenseMutation): ExpenseLocalState {
        val cache = categories[mutation.category]
        return copy(
            categories = if (cache == null) categories else categories +
                (mutation.category to cache.copy(rows = mutation.applyTo(cache.rows))),
            mutations = mutations.filterNot { it == mutation },
        )
    }

    fun block(mutation: ExpenseMutation, reason: String) = copy(
        mutations = mutations.map { if (it == mutation) it.copy(blocked = reason) else it })

    fun projected(category: String): List<LedgerExpense>? {
        val cache = categories[category] ?: return null
        return mutations.filter { it.category == category && it.blocked == null }
            .fold(cache.rows) { rows, mutation -> mutation.applyTo(rows) }
    }
}

internal fun privateExpenseConfig(raw: String, account: String): JsonArray =
    JsonArray(Json.parseToJsonElement(raw).jsonArray.map { element ->
        val category = element.jsonObject
        JsonObject(category + ("users" to JsonArray(category.getValue("users").jsonArray.filter {
            it.jsonObject.getValue("user_id").jsonPrimitive.content == account
        })))
    })

/** Match the server's date, attribute, cursor and aggregate semantics. */
internal fun localExpensePage(rows: List<LedgerExpense>, from: LocalDate?, through: LocalDate,
    filters: Map<String, String>, before: LedgerExpense?, quantityKey: String?,
    offline: Boolean): LedgerPage {
    val filtered = rows.filter { (from == null || it.date >= from) && it.date <= through &&
        filters.all { (key, value) -> it.attributes[key] == value } }
    val ordered = filtered.sortedWith(compareByDescending<LedgerExpense> { it.date }.thenByDescending { it.id })
    val page = ordered.filter { before == null || it.date < before.date ||
        (it.date == before.date && it.id < before.id) }.take(101)
    fun quantity(row: LedgerExpense) = quantityKey?.let { row.attributes[it]?.toBigDecimalOrNull() }
    val quantities = filtered.mapNotNull(::quantity)
    val quantity = quantities.takeIf { it.isNotEmpty() }?.fold(BigDecimal.ZERO, BigDecimal::add)
    val measurable = filtered.filter { quantity(it)?.let { q -> q > BigDecimal.ZERO } == true }
    fun total(values: List<LedgerExpense>) = values.fold(0L) { sum, row -> Math.addExact(sum, row.amount) }
    fun average(values: List<LedgerExpense>) = expenseUnitPrice(total(values),
        values.mapNotNull(::quantity).fold(BigDecimal.ZERO, BigDecimal::add))
    val series = measurable.groupBy { it.date }.entries.sortedByDescending { it.key }.take(90)
        .mapNotNull { (day, values) -> average(values)?.let { ExpenseDailyPrice(day, it) } }.sortedBy { it.date }
    return LedgerPage(total(filtered), filtered.size.toLong(), page.take(100), page.size > 100,
        quantity, average(measurable), series, offline)
}

private fun LedgerExpense.encodeRow(): JsonObject = buildJsonObject {
    put("id", id); put("user", userId); put("date", date.toString()); put("amount", amount)
    put("revision", revision); put("attributes", JsonObject(attributes.mapValues { JsonPrimitive(it.value) }))
}
private fun JsonObject.decodeRow(): LedgerExpense = LedgerExpense(
    getValue("id").jsonPrimitive.content, getValue("user").jsonPrimitive.content,
    LocalDate.parse(getValue("date").jsonPrimitive.content), getValue("amount").jsonPrimitive.long,
    getValue("revision").jsonPrimitive.long, getValue("attributes").jsonObject.mapValues { it.value.jsonPrimitive.content })

internal fun encodeExpenseLocalState(account: String, state: ExpenseLocalState): String = buildJsonObject {
    require(state.categories.values.all { cache -> cache.rows.all { it.userId == account } })
    require(state.mutations.all { it.row.userId == account })
    require(state.config?.all { category -> category.jsonObject.getValue("users").jsonArray.all {
        it.jsonObject.getValue("user_id").jsonPrimitive.content == account
    } } != false)
    put("version", 1); put("account", account); put("admin", state.admin)
    put("config", state.config ?: JsonNull)
    put("categories", JsonObject(state.categories.mapValues { (_, cache) -> buildJsonObject {
        put("through", cache.through.toString()); put("rows", JsonArray(cache.rows.map { it.encodeRow() }))
    } }))
    put("mutations", JsonArray(state.mutations.map { mutation -> buildJsonObject {
        put("category", mutation.category); put("row", mutation.row.encodeRow())
        put("expected", mutation.expectedRevision?.let(::JsonPrimitive) ?: JsonNull)
        put("deleted", mutation.deleted); put("blocked", mutation.blocked?.let(::JsonPrimitive) ?: JsonNull)
    } }))
}.toString()

internal fun decodeExpenseLocalState(account: String, raw: String): ExpenseLocalState {
    val root = Json.parseToJsonElement(raw).jsonObject
    require(root.getValue("version").jsonPrimitive.int == 1 && root.getValue("account").jsonPrimitive.content == account)
    val state = ExpenseLocalState(
        root.getValue("config").takeUnless { it is JsonNull }?.jsonArray,
        root.getValue("admin").jsonPrimitive.boolean,
        root.getValue("categories").jsonObject.mapValues { (_, value) ->
            val cache = value.jsonObject
            ExpenseCachedCategory(LocalDate.parse(cache.getValue("through").jsonPrimitive.content),
                cache.getValue("rows").jsonArray.map { it.jsonObject.decodeRow() })
        },
        root.getValue("mutations").jsonArray.map {
            val m = it.jsonObject
            ExpenseMutation(m.getValue("category").jsonPrimitive.content, m.getValue("row").jsonObject.decodeRow(),
                m.getValue("expected").jsonPrimitive.longOrNull, m.getValue("deleted").jsonPrimitive.boolean,
                m.getValue("blocked").jsonPrimitive.contentOrNull)
        },
    )
    require(state.categories.values.all { cache -> cache.rows.all { it.userId == account } })
    require(state.mutations.all { it.row.userId == account })
    require(state.config?.all { category -> category.jsonObject.getValue("users").jsonArray.all {
        it.jsonObject.getValue("user_id").jsonPrimitive.content == account
    } } != false)
    return state
}

/** Atomic, app-private, account-scoped storage. No Android cloud-backup of
 * another user's administrative data or session credentials. The caller
 * serializes read/modify/write with the same expense synchronization lock. */
internal class ExpenseOfflineJournal(private val context: Context) {
    private fun file(account: String): AtomicFile {
        require(account.isNotBlank())
        val key = MessageDigest.getInstance("SHA-256").digest(account.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return AtomicFile(File(context.noBackupFilesDir, "expense-journal-$key.json"))
    }
    suspend fun read(account: String): ExpenseLocalState = withContext(Dispatchers.IO) {
        try { decodeExpenseLocalState(account, file(account).readFully().toString(Charsets.UTF_8)) }
        catch (_: FileNotFoundException) { ExpenseLocalState() }
    }
    suspend fun write(account: String, state: ExpenseLocalState) = withContext(Dispatchers.IO) {
        val bytes = encodeExpenseLocalState(account, state).toByteArray(Charsets.UTF_8)
        val atomic = file(account)
        val stream = atomic.startWrite()
        try { stream.write(bytes); atomic.finishWrite(stream) }
        catch (failure: Exception) { atomic.failWrite(stream); throw failure }
    }
}

internal fun Throwable.expenseRetryable(): Boolean =
    (this is java.io.IOException && this !is javax.net.ssl.SSLException) ||
        (this is SessionRpcException && status in setOf(429, 502, 503, 504))

// A portable backup contains facts and queued mutations, never the cached
// configuration/ACL. A restored file cannot enable tracking or confer admin.
internal const val MAX_EXPENSE_BACKUP_BYTES = 16 * 1024 * 1024

internal fun encodeExpenseBackup(account: String, state: ExpenseLocalState): ByteArray {
    val payload = encodeExpenseLocalState(account, state.copy(config = null, admin = false))
    val digest = expenseBackupDigest(payload)
    val bytes = buildJsonObject {
        put("format", "buylist-expenses")
        put("version", 1)
        put("payload", payload)
        put("sha256", digest)
    }.toString().toByteArray(Charsets.UTF_8)
    require(bytes.size <= MAX_EXPENSE_BACKUP_BYTES) { "Копия слишком большая" }
    return bytes
}

private fun expenseBackupDigest(payload: String): String =
    MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

internal fun decodeExpenseBackup(account: String, bytes: ByteArray): ExpenseLocalState {
    require(bytes.size in 1..MAX_EXPENSE_BACKUP_BYTES) { "Недопустимый размер копии" }
    val root = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
    require(root.getValue("format").jsonPrimitive.content == "buylist-expenses" &&
        root.getValue("version").jsonPrimitive.int == 1) { "Неизвестный формат копии расходов" }
    val payload = root.getValue("payload").jsonPrimitive.content
    require(expenseBackupDigest(payload) == root.getValue("sha256").jsonPrimitive.content) { "Копия повреждена" }
    val state = decodeExpenseLocalState(account, payload)
    require(state.config == null && !state.admin) { "Копия содержит настройки доступа" }
    val latestDate = LocalDate.now().plusDays(1)
    fun validRow(row: LedgerExpense): Boolean =
        runCatching { java.util.UUID.fromString(row.id).toString() == row.id }.getOrDefault(false) &&
            row.userId == account && row.amount in 1L..100_000_000L && row.revision >= 0 &&
            row.revision < Long.MAX_VALUE && row.date >= LocalDate.of(1900, 1, 1) &&
            row.date <= latestDate && row.attributes.size <= 32 &&
            row.attributes.all { (key, value) -> key.length in 1..100 && value.length <= 1000 }
    require(state.categories.size <= 1000 && state.categories.all { (key, cache) ->
        key.length in 1..100 && cache.through <= latestDate && cache.rows.size <= 2000 &&
            cache.rows.map { it.id }.distinct().size == cache.rows.size &&
            cache.rows.all { it.date <= cache.through && validRow(it) }
    }) { "Некорректные записи расходов" }
    require(state.mutations.size <= 10000 &&
        state.mutations.map { it.row.id }.distinct().size == state.mutations.size &&
        state.mutations.all { mutation ->
            mutation.category.length in 1..100 && validRow(mutation.row) &&
                (mutation.expectedRevision == null && !mutation.deleted && mutation.row.revision == 0L ||
                    mutation.expectedRevision != null && mutation.expectedRevision == mutation.row.revision)
        }) { "Некорректная очередь расходов" }
    return state
}

internal data class ExpenseRestoreResult(val state: ExpenseLocalState, val restoredCategories: Int,
    val restoredMutations: Int, val conflicts: Int)

/** Confirmed rows from a file are offline history only, never queued for
 * server insert. Current cache and current pending operations always win.
 * Imported pending writes still need a server CAS and current ACL check. */
internal fun restoreExpenseBackup(current: ExpenseLocalState, backup: ExpenseLocalState,
    allowedCategories: Set<String>): ExpenseRestoreResult {
    val caches = backup.categories.filterKeys { it in allowedCategories && it !in current.categories }
    val existing = current.mutations.associateBy { it.row.id }
    val candidates = backup.mutations.filter { it.category in allowedCategories }
    val restored = candidates.filter { it.row.id !in existing }
    val conflicts = candidates.count { existing[it.row.id]?.let { previous -> previous != it } == true }
    return ExpenseRestoreResult(current.copy(categories = current.categories + caches,
        mutations = current.mutations + restored), caches.size, restored.size, conflicts)
}
