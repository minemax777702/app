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

private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

private fun decodeRow(key: ListWireKey, payload: String): Snapshot {
    require(payload.length <= 8_388_608)
    val decoded = SyncCodec.decodeCurrent(Base64.getDecoder().decode(payload))
    require(decoded.wireRecords().singleOrNull()?.first == key) { "List row identity mismatch" }
    return decoded
}

internal class ListWireManifest private constructor(val rows: Map<ListWireKey, String>) {
    val digest: String by lazy {
        hash(rows.entries.map { (key, payload) -> hash(key.section) + hash(key.key) + hash(payload) }.sorted().joinToString(""))
    }

    fun changesTo(next: ListWireManifest): List<ListWireChange> =
        rows.keys.filter { it !in next.rows }.map { ListWireChange(it, null) } +
            next.rows.entries.filter { (key, value) -> rows[key] != value }.map { ListWireChange(it.key, it.value) }

    fun apply(changes: List<ListWireChange>, expectedDigest: String): ListWireManifest {
        require(changes.map { it.identity }.distinct().size == changes.size) { "Duplicate list row changes" }
        val next = rows.toMutableMap()
        for (change in changes) {
            if (change.payload == null) next.remove(change.identity)
            else {
                decodeRow(change.identity, change.payload)
                next[change.identity] = change.payload
            }
        }
        return ListWireManifest(next.toMap()).also {
            require(it.digest == expectedDigest) { "List row digest mismatch" }
        }
    }

    /** Original decoded rows, without LWW normalization. Used for lossless
     * cutover/rollback verification rather than ordinary conflict resolution.
     */
    private fun rawSnapshot(): Snapshot {
        val records = rows.entries.map { (key, payload) -> decodeRow(key, payload) }
        return Snapshot(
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

    fun snapshot(): Snapshot = rawSnapshot().let { SyncMerge.merge(it, it) }

    fun verifiedLegacySnapshot(): Snapshot {
        val source = rawSnapshot()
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
            require(records.map { it.first }.distinct().size == records.size)
            val rows = records.associate { (key, record) ->
                val old = previous?.rows?.get(key)
                key to if (old != null && decodeRow(key, old) == record) old
                else Base64.getEncoder().encodeToString(SyncCodec.encodeCurrent(record))
            }
            return ListWireManifest(rows)
        }

        fun fromRows(rows: List<ListWireChange>, expectedDigest: String): ListWireManifest {
            require(rows.all { it.payload != null })
            return ListWireManifest(emptyMap()).apply(rows, expectedDigest)
        }
    }
}
