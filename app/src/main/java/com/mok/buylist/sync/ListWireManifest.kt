package com.mok.buylist.sync

import java.security.MessageDigest
import java.util.Base64

/** V3 rows contain one current-codec record. Keep the old binary snapshot
 * format for backup and migration, but never send all rows on a V3 edit.
 */
internal data class ListWireKey(val section: String, val key: String)
internal data class ListWireChange(val identity: ListWireKey, val payload: String?)

private fun tuple(vararg values: String): String = values.joinToString("") { "${it.length}:$it" }

private fun Snapshot.wireRecords(): List<Pair<ListWireKey, Snapshot>> = buildList {
    users.forEach { add(ListWireKey("users", it.id) to Snapshot(users = listOf(it))) }
    items.forEach { add(ListWireKey("items", it.key) to Snapshot(items = listOf(it))) }
    history.forEach { add(ListWireKey("history", it.key) to Snapshot(history = listOf(it))) }
    hidden.forEach { add(ListWireKey("hidden", it.key) to Snapshot(hidden = listOf(it))) }
    archives.forEach { add(ListWireKey("archives", it.uid) to Snapshot(archives = listOf(it))) }
    tombs.forEach { add(ListWireKey("tombs", tuple(it.kind.code.toString(), it.key)) to Snapshot(tombs = listOf(it))) }
    products.forEach { add(ListWireKey("products", it.id.toString()) to Snapshot(products = listOf(it))) }
    productBarcodes.forEach {
        add(ListWireKey("product_barcodes", tuple(it.productId.toString(), it.code)) to Snapshot(productBarcodes = listOf(it)))
    }
    customProducts.forEach { add(ListWireKey("custom_products", it.id) to Snapshot(customProducts = listOf(it))) }
    stores.forEach { add(ListWireKey("stores", it.id) to Snapshot(stores = listOf(it))) }
    customProductBarcodes.forEach {
        add(ListWireKey("custom_barcodes", tuple(it.productId, it.code)) to Snapshot(customProductBarcodes = listOf(it)))
    }
    storeProducts.forEach {
        add(ListWireKey("store_products", tuple(it.storeId, it.productKey)) to Snapshot(storeProducts = listOf(it)))
    }
    receipts.forEach { add(ListWireKey("receipts", it.key) to Snapshot(receipts = listOf(it))) }
    receiptLinks.forEach {
        add(ListWireKey("receipt_links", tuple(it.receiptKey, it.lineIndex.toString())) to Snapshot(receiptLinks = listOf(it)))
    }
}

private const val HEX_DIGITS = "0123456789abcdef"

private fun hash(value: String): String {
    val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    val hex = CharArray(bytes.size * 2)
    bytes.forEachIndexed { index, byte ->
        val unsigned = byte.toInt() and 0xff
        hex[index * 2] = HEX_DIGITS[unsigned ushr 4]
        hex[index * 2 + 1] = HEX_DIGITS[unsigned and 0x0f]
    }
    return String(hex)
}

private const val MAX_ROWS = 20_000
private const val MAX_WIRE_BYTES = 16 * 1024 * 1024L
private const val MAX_ROW_BYTES = 8 * 1024 * 1024
private val catalogSections = setOf("products", "product_barcodes", "custom_products",
    "stores", "custom_barcodes", "store_products")
private val sections = setOf("users", "items", "history", "hidden", "archives", "tombs",
    "products", "product_barcodes", "custom_products", "stores", "custom_barcodes",
    "store_products", "receipts", "receipt_links")

private data class DecodedListRow(val snapshot: Snapshot, val unpackedBytes: Int)

private fun validateKey(key: ListWireKey) {
    require(key.section in sections && key.key.toByteArray(Charsets.UTF_8).size in 1..2048) {
        "Invalid list row identity"
    }
}

private fun validateRows(rows: Map<ListWireKey, String>) {
    require(rows.size <= MAX_ROWS) { "Too many list rows" }
    var bytes = 0L
    for ((key, payload) in rows) {
        validateKey(key)
        require(payload.length in 4..MAX_ROW_BYTES && payload.length % 4 == 0) { "Invalid list row size" }
        bytes += key.section.length + key.key.toByteArray(Charsets.UTF_8).size + payload.length + 64L
        require(bytes <= MAX_WIRE_BYTES) { "List row storage limit exceeded" }
    }
}

private fun decodeRow(key: ListWireKey, payload: String, remaining: Int): DecodedListRow {
    val (decoded, size) = SyncCodec.decodeCurrentMeasured(Base64.getDecoder().decode(payload), remaining)
    require(decoded.wireRecords().singleOrNull()?.first == key) { "List row identity mismatch" }
    return DecodedListRow(decoded, size)
}

private fun wireDigest(rows: Map<ListWireKey, String>): String =
    hash(rows.entries.map { (key, payload) -> hash(key.section) + hash(key.key) + hash(payload) }.sorted().joinToString(""))

internal class ListWireManifest private constructor(val rows: Map<ListWireKey, String>,
    private val decoded: Map<ListWireKey, DecodedListRow>) {
    val digest: String by lazy { wireDigest(rows) }

    fun changesTo(next: ListWireManifest): List<ListWireChange> =
        rows.keys.filter { it !in next.rows }.map { ListWireChange(it, null) } +
            next.rows.entries.filter { (key, value) -> rows[key] != value }.map { ListWireChange(it.key, it.value) }

    fun apply(changes: List<ListWireChange>, expectedDigest: String): ListWireManifest {
        // Ответ feed может содержать удалённые и новые ключи одновременно.
        require(changes.size <= MAX_ROWS * 2 && changes.map { it.identity }.distinct().size == changes.size) {
            "Too many or duplicate list row changes"
        }
        val next = rows.toMutableMap()
        for (change in changes) {
            validateKey(change.identity)
            if (change.payload == null) next.remove(change.identity)
            else next[change.identity] = change.payload
        }
        validateRows(next)
        return withRows(next).also {
            require(it.digest == expectedDigest) { "List row digest mismatch" }
        }
    }

    /** Не распаковываем неизменённые записи при каждом инкрементальном чтении.
     * Лимит распространяется на весь список, а не только на одну строку.
     */
    private fun withRows(next: Map<ListWireKey, String>): ListWireManifest {
        validateRows(next)
        val records = decoded.filter { (key, _) -> next[key] == rows[key] }.toMutableMap()
        var remaining = SyncCodec.MAX_UNPACKED_BYTES - records.values.sumOf { it.unpackedBytes }
        for ((key, payload) in next) {
            if (key in records) continue
            val record = decodeRow(key, payload, remaining)
            records[key] = record
            remaining -= record.unpackedBytes
        }
        return ListWireManifest(next.toMap(), records.toMap())
    }

    /** Original decoded rows, without LWW normalization. Used for lossless
     * cutover/rollback verification rather than ordinary conflict resolution.
     */
    private val rawSnapshot: Snapshot by lazy {
        val records = rows.keys.map { decoded.getValue(it).snapshot }
        Snapshot(
            users = records.flatMap { it.users }, items = records.flatMap { it.items },
            history = records.flatMap { it.history }, hidden = records.flatMap { it.hidden },
            archives = records.flatMap { it.archives }, tombs = records.flatMap { it.tombs },
            products = records.flatMap { it.products }, productBarcodes = records.flatMap { it.productBarcodes },
            customProducts = records.flatMap { it.customProducts }, stores = records.flatMap { it.stores },
            customProductBarcodes = records.flatMap { it.customProductBarcodes },
            storeProducts = records.flatMap { it.storeProducts }, receipts = records.flatMap { it.receipts },
            receiptLinks = records.flatMap { it.receiptLinks },
        )
    }

    private val canonicalSnapshot: Snapshot by lazy { SyncMerge.merge(rawSnapshot, rawSnapshot) }

    fun snapshot(): Snapshot = canonicalSnapshot

    /** Current cloud writers publish only list-owned rows. Preserve the exact
     * legacy catalog bytes already present on the server: older readers can
     * still import them, and a list edit cannot delete an unimported card.
     * The caller must durably capture catalog changes in the account hub
     * before acknowledging the list's outbox. Backup/QR use fromSnapshot. */
    fun withListData(snapshot: Snapshot): ListWireManifest {
        val records = SharedCatalog.listOnly(snapshot).wireRecords()
        require(records.map { it.first }.distinct().size == records.size)
        val next = rows.filterKeys { key ->
            key.section in catalogSections || (key.section == "tombs" &&
                decoded.getValue(key).snapshot.tombs.single().kind == TombKind.PRODUCT)
        }.toMutableMap()
        for ((key, record) in records) {
            require(key !in next)
            validateKey(key)
            val previous = rows[key]
            next[key] = if (previous != null && decoded.getValue(key).snapshot == record) previous
                else Base64.getEncoder().encodeToString(SyncCodec.encodeCurrent(record))
        }
        if (next == rows) return this
        return withRows(next)
    }

    fun verifiedLegacySnapshot(): Snapshot {
        val source = rawSnapshot
        val canonical = snapshot()
        require(source.wireRecords().toMap() == canonical.wireRecords().toMap()) {
            "List rows require reconciliation before protocol conversion"
        }
        val encoded = SyncCodec.encodeCurrent(source)
        require(SyncCodec.decodeCurrent(encoded).wireRecords().toMap() == source.wireRecords().toMap()) {
            "Legacy codec cannot preserve every list row"
        }
        return source
    }

    companion object {
        fun verifiedForCutover(source: Snapshot): ListWireManifest {
            val manifest = fromSnapshot(source)
            require(manifest.verifiedLegacySnapshot().wireRecords().toMap() == source.wireRecords().toMap()) {
                "Protocol conversion would change list data"
            }
            return manifest
        }

        fun fromSnapshot(snapshot: Snapshot, previous: ListWireManifest? = null): ListWireManifest {
            val records = snapshot.wireRecords()
            require(records.size <= MAX_ROWS && records.map { it.first }.distinct().size == records.size)
            val rows = records.associate { (key, record) ->
                validateKey(key)
                val old = previous?.rows?.get(key)
                key to if (old != null && previous?.decoded?.get(key)?.snapshot == record) old
                else Base64.getEncoder().encodeToString(SyncCodec.encodeCurrent(record))
            }
            return (previous ?: ListWireManifest(emptyMap(), emptyMap())).withRows(rows)
        }

        fun fromRows(rows: List<ListWireChange>, expectedDigest: String): ListWireManifest {
            require(rows.size <= MAX_ROWS && rows.all { it.payload != null })
            return ListWireManifest(emptyMap(), emptyMap()).apply(rows, expectedDigest)
        }
    }
}
