package com.mok.buylist.data

import androidx.room.withTransaction
import com.mok.buylist.sync.SyncTomb
import com.mok.buylist.sync.TombKind

/** Снимок на одно подключение к базе. Не хранит цены конкретного филиала Магнита
 * или историю покупок другого списка. */
internal class CatalogReadCache(private val db: AppDatabase, private val dao: ShoppingDao) {
    private val sources = listOf("lenta_products", "custom_products", "product_barcodes",
        "custom_product_barcodes", "stores", "store_products", "tombstones")
    private val identityFields = mapOf(
        "lenta_products" to listOf("id", "name", "ean", "isWeighted", "pack"),
        "custom_products" to listOf("id", "name", "barcode", "isWeighted", "deleted"),
        "store_products" to listOf("storeId", "productKey", "deleted")
    )

    private data class Revision(val external: Long, val versions: Map<String, String>)
    private var cached: Pair<Revision, CatalogReadModel>? = null

    suspend fun read(): CatalogReadModel = db.withTransaction {
        val token = revision()
        val previous = cached
        if (previous != null && previous.first == token) return@withTransaction previous.second
        fun retained(table: String): CatalogReadModel? = previous?.takeIf {
            it.first.external == token.external && it.first.versions[table] == token.versions.getValue(table)
        }?.second
        val model = CatalogReadModel(
            retained("lenta_products")?.products ?: dao.getLentaProducts().map { it.toProduct() },
            retained("custom_products")?.custom ?: dao.getCustomProducts(),
            retained("product_barcodes")?.lentaCodes ?: dao.getProductBarcodes(),
            retained("custom_product_barcodes")?.customCodes ?: dao.getCustomProductBarcodes(),
            retained("tombstones")?.redirects ?: catalogRedirects(dao.getTombstones().mapNotNull { row ->
                TombKind.fromCode(row.kind)?.let { SyncTomb(it, row.target, row.deletedAt) }
            }),
            retained("store_products")?.links ?: dao.getStoreProducts(),
            retained("stores")?.stores ?: dao.getStores(),
            retained("identity")?.aliases
        )
        cached = token to model
        model
    }

    private fun revision(): Revision {
        val sql = db.openHelper.writableDatabase
        check(sql.inTransaction())
        val installed = sql.query("SELECT 1 FROM sqlite_temp_master WHERE type='table' AND name='buylist_source_versions'")
            .use { it.moveToFirst() }
        if (!installed) {
            sql.execSQL("CREATE TEMP TABLE buylist_source_versions (source TEXT PRIMARY KEY, token TEXT NOT NULL)")
            sql.execSQL("INSERT INTO buylist_source_versions VALUES('identity',hex(randomblob(16)))")
            for (table in sources) {
                val columns = mutableSetOf<String>()
                sql.query("PRAGMA table_info($table)").use {
                    while (it.moveToNext()) columns.add(it.getString(1))
                }
                val fields = identityFields[table]
                val price = when (table) {
                    "custom_products" -> "estimatedPriceKopecks"
                    "store_products" -> "priceKopecks"
                    else -> null
                }
                val condition = if (fields == null || !columns.containsAll(fields) ||
                    (price != null && price !in columns)) "1" else buildList<String> {
                    for (field in fields) add("OLD.[$field] IS NOT NEW.[$field]")
                    if (price != null) add("(OLD.[$price] IS NULL) != (NEW.[$price] IS NULL)")
                }.joinToString(" OR ")
                sql.execSQL("INSERT INTO buylist_source_versions VALUES('$table',hex(randomblob(16)))")
                for (operation in listOf("INSERT", "DELETE", "UPDATE")) {
                    val guard = if (operation == "UPDATE") " WHEN $condition" else ""
                    sql.execSQL("CREATE TEMP TRIGGER buylist_identity_${table}_$operation AFTER $operation ON main.$table$guard " +
                        "BEGIN UPDATE buylist_source_versions SET token=hex(randomblob(16)) WHERE source='identity'; END")
                    sql.execSQL("CREATE TEMP TRIGGER buylist_source_${table}_$operation AFTER $operation ON main.$table " +
                        "BEGIN UPDATE buylist_source_versions SET token=hex(randomblob(16)) WHERE source='$table'; END")
                }
            }
        }
        val external = sql.query("PRAGMA data_version").use { it.moveToFirst(); it.getLong(0) }
        val versions = mutableMapOf<String, String>()
        sql.query("SELECT source, token FROM temp.buylist_source_versions").use {
            while (it.moveToNext()) versions[it.getString(0)] = it.getString(1)
        }
        return Revision(external, versions)
    }
}

internal class CatalogReadModel(
    val products: List<LentaProduct>,
    val custom: List<CustomProduct>,
    val lentaCodes: List<StoredProductBarcode>,
    val customCodes: List<CustomProductBarcode>,
    val redirects: Map<String, String>,
    val links: List<StoreProduct>,
    val stores: List<ShoppingStore>,
    retainedAliases: Map<String, String>? = null,
) {
    val activeCustom by lazy { custom.filterNot { it.deleted } }
    val byNormalizedName by lazy { activeCustom.groupBy { nameKeyOf(it.name) } }
    val receiptAliases by lazy {
        sharedCatalogIdentities(products, activeCustom, lentaCodes, customCodes, redirects)
    }
    val receiptCodes by lazy { CatalogBarcodeIndex(activeCustom, products, customCodes, lentaCodes) }
    val aliases = retainedAliases ?: receiptAwareCatalogIdentities(products, custom, lentaCodes, customCodes,
        redirects, links, standardStoreDirectory(stores, links))
    fun canonical(key: String) = aliases[key] ?: key
    fun store(id: String) = redirects["store:$id"]?.removePrefix("store:") ?: id
    val activeStores = stores.filterNot { it.deleted }.associateBy { it.id }
    val productsByKey = products.groupBy { canonical("lenta:${it.id}") }
    val customByKey = custom.filterNot { it.deleted }.groupBy { canonical(customKey(it.id)) }
    val memberships = links.filterNot { it.deleted }.groupBy { canonical(it.productKey) to store(it.storeId) }
}
