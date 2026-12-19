package com.mok.buylist.data

import androidx.room.withTransaction
import com.mok.buylist.sync.SyncTomb
import com.mok.buylist.sync.TombKind

/** Снимок на одно подключение к базе. Не хранит цены конкретного филиала Магнита
 * или историю покупок другого списка. */
internal class CatalogReadCache(private val db: AppDatabase, private val dao: ShoppingDao) {
    private var cached: Pair<String, CatalogReadModel>? = null

    suspend fun read(): CatalogReadModel = db.withTransaction {
        val token = revision()
        cached?.takeIf { it.first == token }?.let { return@withTransaction it.second }
        val model = CatalogReadModel(
            dao.getLentaProducts().map { it.toProduct() }, dao.getCustomProducts(),
            dao.getProductBarcodes(), dao.getCustomProductBarcodes(),
            catalogRedirects(dao.getTombstones().mapNotNull { row ->
                TombKind.fromCode(row.kind)?.let { SyncTomb(it, row.target, row.deletedAt) }
            }), dao.getStoreProducts(), dao.getStores()
        )
        cached = token to model
        model
    }

    // Читаем только внутри транзакции на пишущем подключении Room.
    // TEMP-объекты исчезают при переподключении. При откате возвращается
    // прежняя метка, а следующая запись получает другую, даже после rollback.
    private fun revision(): String {
        val sql = db.openHelper.writableDatabase
        check(sql.inTransaction())
        val installed = sql.query("SELECT 1 FROM sqlite_temp_master WHERE type='table' AND name='buylist_catalog_token'")
            .use { it.moveToFirst() }
        if (!installed) {
            sql.execSQL("CREATE TEMP TABLE buylist_catalog_token (token TEXT NOT NULL)")
            sql.execSQL("INSERT INTO buylist_catalog_token VALUES(hex(randomblob(16)))")
            for (table in listOf("lenta_products", "custom_products", "product_barcodes",
                "custom_product_barcodes", "stores", "store_products", "tombstones")) {
                for (operation in listOf("INSERT", "DELETE", "UPDATE")) {
                    sql.execSQL("CREATE TEMP TRIGGER buylist_token_${table}_$operation AFTER $operation ON main.$table " +
                        "BEGIN UPDATE buylist_catalog_token SET token=hex(randomblob(16)); END")
                }
            }
        }
        val external = sql.query("PRAGMA data_version").use { it.moveToFirst(); it.getLong(0) }
        return sql.query("SELECT token FROM temp.buylist_catalog_token").use {
            check(it.moveToFirst())
            "$external:${it.getString(0)}"
        }
    }
}

internal class CatalogReadModel(
    val products: List<LentaProduct>,
    val custom: List<CustomProduct>,
    lentaCodes: List<StoredProductBarcode>,
    customCodes: List<CustomProductBarcode>,
    val redirects: Map<String, String>,
    val links: List<StoreProduct>,
    val stores: List<ShoppingStore>,
) {
    val activeCustom by lazy { custom.filterNot { it.deleted } }
    val byNormalizedName by lazy { activeCustom.groupBy { nameKeyOf(it.name) } }
    val receiptAliases by lazy {
        sharedCatalogIdentities(products, activeCustom, lentaCodes, customCodes, redirects)
    }
    val receiptCodes by lazy { CatalogBarcodeIndex(activeCustom, products, customCodes, lentaCodes) }
    val aliases = receiptAwareCatalogIdentities(products, custom, lentaCodes, customCodes,
        redirects, links, standardStoreDirectory(stores, links))
    fun canonical(key: String) = aliases[key] ?: key
    fun store(id: String) = redirects["store:$id"]?.removePrefix("store:") ?: id
    val activeStores = stores.filterNot { it.deleted }.associateBy { it.id }
    val productsByKey = products.groupBy { canonical("lenta:${it.id}") }
    val customByKey = custom.filterNot { it.deleted }.groupBy { canonical(customKey(it.id)) }
    val memberships = links.filterNot { it.deleted }.groupBy { canonical(it.productKey) to store(it.storeId) }
}
