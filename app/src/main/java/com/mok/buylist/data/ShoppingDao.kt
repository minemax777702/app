package com.mok.buylist.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

import kotlinx.coroutines.flow.map

@Dao
interface RoomShoppingDao {
    @Query("SELECT * FROM history_revisions WHERE entityType=:type AND entityKey=:key AND scopeId=:scopeId ORDER BY sequence")
    suspend fun getHistoryRevisions(type: String, key: String, scopeId: String): List<HistoryRevision>

    @Query("SELECT * FROM history_revisions WHERE entityType='receipt' AND fiscalDigest IS NULL AND scopeId=:scopeId ORDER BY sequence LIMIT :limit")
    suspend fun pendingFiscalDigests(limit: Int, scopeId: String): List<HistoryRevision>

    @Query("UPDATE history_revisions SET fiscalDigest=:digest WHERE sequence=:sequence AND fiscalDigest IS NULL AND scopeId=:scopeId")
    suspend fun setFiscalDigest(sequence: Long, digest: String, scopeId: String)

    @Query("SELECT * FROM normalization_evidence WHERE jobKey=:key")
    suspend fun getNormalizationEvidence(key: String): NormalizationEvidence?

    @Query("SELECT * FROM normalization_evidence ORDER BY checkedAt DESC")
    fun observeNormalizationEvidence(): Flow<List<NormalizationEvidence>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNormalizationEvidence(row: NormalizationEvidence)

    @Query("SELECT * FROM catalog_references WHERE scopeId=:scopeId OR (scopeId='' AND ownerType IN ('card','barcode','store-product','outlet-price','redirect','tombstone')) ORDER BY ownerType,ownerKey,role")
    suspend fun getCatalogReferences(scopeId: String): List<CatalogReferenceRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCatalogReferences(rows: List<CatalogReferenceRow>)

    @Delete
    suspend fun deleteCatalogReferences(rows: List<CatalogReferenceRow>)

    @Query("SELECT * FROM catalog_identity_map WHERE productUuid=:uuid")
    suspend fun findCatalogIdentityByUuid(uuid: String): CatalogIdentityMapping?

    @Query("SELECT * FROM catalog_identity_map WHERE legacyKey=:key")
    suspend fun findCatalogIdentityByKey(key: String): CatalogIdentityMapping?

    @Delete
    suspend fun deleteCatalogProductRows(rows: List<StoredLentaProduct>)

    @Delete
    suspend fun deleteCatalogBarcodeRows(rows: List<StoredProductBarcode>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun replaceCatalogBarcodeRows(rows: List<StoredProductBarcode>)

    @Delete
    suspend fun deleteCustomProductRows(rows: List<CustomProduct>)

    @Delete
    suspend fun deleteCustomBarcodeRows(rows: List<CustomProductBarcode>)

    @Delete
    suspend fun deleteStoreRows(rows: List<ShoppingStore>)

    @Delete
    suspend fun deleteStoreProductRows(rows: List<StoreProduct>)

    @Delete
    suspend fun deleteReceiptRows(rows: List<StoredReceipt>)

    @Delete
    suspend fun deleteReceiptLinkRows(rows: List<StoredReceiptLink>)

    @Delete
    suspend fun deleteUserRows(rows: List<AppUser>)

    @Delete
    suspend fun deleteTombstoneRows(rows: List<Tombstone>)

    @Query("SELECT * FROM list_outbox_scope WHERE id=1 AND scopeId=:scopeId")
    suspend fun getListOutboxScope(scopeId: String): ListOutboxScope?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putListOutboxScope(scope: ListOutboxScope)

    @Insert
    suspend fun appendListOutboxChange(change: ListOutboxChange)

    @Query("SELECT max(sequence) FROM list_outbox_changes WHERE scopeId=:scopeId")
    suspend fun listOutboxWatermark(scopeId: String): Long?

    @Query("SELECT max(sequence) FROM list_outbox_changes WHERE entityType IN ('snapshot','lenta_products','product_barcodes','custom_products','stores','custom_product_barcodes','store_products','tombstones') AND scopeId=''")
    suspend fun catalogOutboxWatermark(): Long?

    @Query("SELECT * FROM list_outbox_changes WHERE scopeId=:scopeId ORDER BY sequence")
    suspend fun getListOutboxChanges(scopeId: String): List<ListOutboxChange>

    @Query("DELETE FROM list_outbox_changes WHERE sequence <= :watermark AND scopeId=:scopeId")
    suspend fun acknowledgeListOutbox(watermark: Long, scopeId: String)

    @Query("SELECT * FROM catalog_identity_map ORDER BY legacyKey")
    suspend fun getIdentityMappings(): List<CatalogIdentityMapping>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIdentityMappings(rows: List<CatalogIdentityMapping>)

    @Query("SELECT * FROM trip_projection WHERE scopeId=:scopeId ORDER BY uid")
    suspend fun getTripProjection(scopeId: String): List<TripProjection>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTripProjection(rows: List<TripProjection>)

    @Delete
    suspend fun deleteTripProjectionRows(rows: List<TripProjection>)

    @Query("DELETE FROM trip_projection WHERE scopeId=:scopeId")
    suspend fun clearTripProjection(scopeId: String)

    @Query("SELECT * FROM purchase_projection WHERE scopeId=:scopeId ORDER BY archiveUid,kind,lineIndex")
    suspend fun getPurchaseProjection(scopeId: String): List<PurchaseProjection>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPurchaseProjection(rows: List<PurchaseProjection>)

    @Delete
    suspend fun deletePurchaseProjectionRows(rows: List<PurchaseProjection>)

    @Query("DELETE FROM purchase_projection WHERE scopeId=:scopeId")
    suspend fun clearPurchaseProjection(scopeId: String)

    @Query("SELECT * FROM fiscal_line_projection WHERE scopeId=:scopeId ORDER BY receiptKey,lineIndex")
    suspend fun getFiscalLineProjection(scopeId: String): List<FiscalLineProjection>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFiscalLineProjection(rows: List<FiscalLineProjection>)

    @Delete
    suspend fun deleteFiscalLineProjectionRows(rows: List<FiscalLineProjection>)

    @Query("DELETE FROM fiscal_line_projection WHERE scopeId=:scopeId")
    suspend fun clearFiscalLineProjection(scopeId: String)

    @Query("SELECT * FROM architecture_projection_issues WHERE scopeId=:scopeId ORDER BY issue")
    suspend fun getArchitectureIssues(scopeId: String): List<ArchitectureProjectionIssue>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertArchitectureIssues(rows: List<ArchitectureProjectionIssue>)

    @Delete
    suspend fun deleteArchitectureIssuesRows(rows: List<ArchitectureProjectionIssue>)

    @Query("DELETE FROM architecture_projection_issues WHERE scopeId=:scopeId")
    suspend fun clearArchitectureIssues(scopeId: String)

    @Query("SELECT dirty FROM architecture_projection_state WHERE id=1 AND scopeId=:scopeId")
    suspend fun architectureProjectionDirty(scopeId: String): Boolean?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setArchitectureProjectionState(row: ArchitectureProjectionState)

    @Query("SELECT * FROM normalization_jobs WHERE jobKey=:key")
    suspend fun getNormalizationJob(key: String): NormalizationJob?

    @Query("SELECT * FROM normalization_jobs")
    suspend fun getNormalizationJobs(): List<NormalizationJob>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun importNormalizationJobs(rows: List<NormalizationJob>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNormalizationJob(row: NormalizationJob)

    @Query("DELETE FROM normalization_jobs WHERE updatedAt < :cutoff AND updatedAt <= :now")
    suspend fun pruneNormalizationJobs(cutoff: Long, now: Long)

    @Query("""
        SELECT observation.* FROM outlet_price_observations AS observation
        WHERE observation.provider = :provider AND observation.outletId = :outletId
          AND NOT EXISTS (
            SELECT 1 FROM outlet_price_observations AS newer
            WHERE newer.provider = observation.provider
              AND newer.outletId = observation.outletId
              AND newer.productKey = observation.productKey
              AND newer.weighted = observation.weighted
              AND newer.observedAt > observation.observedAt
          )
        ORDER BY observation.productKey
    """)
    fun observeLatestOutletPrices(provider: String, outletId: String): Flow<List<OutletPriceObservation>>

    @Query("SELECT COUNT(*) FROM outlet_price_observations WHERE synced=0")
    suspend fun pendingOutletCount(): Int

    @Query("SELECT * FROM outlet_price_observations")
    suspend fun getAllOutletPrices(): List<OutletPriceObservation>

    @Query("SELECT * FROM outlet_price_observations WHERE synced=0 ORDER BY observedAt,provider,outletId,productKey LIMIT :limit OFFSET :offset")
    suspend fun pendingOutletPrices(limit: Int, offset: Int = 0): List<OutletPriceObservation>

    @Query("SELECT * FROM outlet_price_observations WHERE provider=:provider AND outletId=:outletId AND productKey=:productKey AND observedAt=:observedAt LIMIT 1")
    suspend fun getOutletObservation(provider: String, outletId: String, productKey: String, observedAt: Long): OutletPriceObservation?

    @Query("SELECT * FROM outlet_price_observations WHERE provider=:provider AND outletId=:outletId")
    suspend fun getOutletPrices(provider: String, outletId: String): List<OutletPriceObservation>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOutletPrice(row: OutletPriceObservation)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOutletPrices(rows: List<OutletPriceObservation>)


    @Query("SELECT * FROM archive_receipts WHERE scopeId=:scopeId")
    suspend fun getReceipts(scopeId: String): List<StoredReceipt>

    @Query("SELECT * FROM archive_receipts WHERE scopeId=:scopeId")
    fun observeReceipts(scopeId: String): Flow<List<StoredReceipt>>

    @Upsert
    suspend fun upsertReceipts(rows: List<StoredReceipt>)

    @Query("DELETE FROM archive_receipts WHERE scopeId=:scopeId")
    suspend fun clearReceipts(scopeId: String)

    @Query("SELECT * FROM receipt_links WHERE scopeId=:scopeId")
    suspend fun getReceiptLinks(scopeId: String): List<StoredReceiptLink>

    @Query("SELECT * FROM receipt_links WHERE scopeId=:scopeId")
    fun observeReceiptLinks(scopeId: String): Flow<List<StoredReceiptLink>>

    @Upsert
    suspend fun upsertReceiptLinks(rows: List<StoredReceiptLink>)

    @Query("DELETE FROM receipt_links WHERE scopeId=:scopeId")
    suspend fun clearReceiptLinks(scopeId: String)

    @Query("SELECT * FROM store_products ORDER BY storeId, productKey")
    fun observeStoreProducts(): Flow<List<StoreProduct>>

    @Query("SELECT * FROM store_products ORDER BY storeId, productKey")
    suspend fun getStoreProducts(): List<StoreProduct>

    @Query("SELECT * FROM store_products WHERE storeId = :storeId AND deleted = 0 AND priceKopecks IS NOT NULL")
    suspend fun getPricedStoreProducts(storeId: String): List<StoreProduct>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStoreProduct(row: StoreProduct)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStoreProducts(rows: List<StoreProduct>)

    @Query("DELETE FROM store_products")
    suspend fun clearStoreProducts()

    @Query("SELECT * FROM custom_product_barcodes ORDER BY productId, code")
    fun observeCustomProductBarcodes(): Flow<List<CustomProductBarcode>>

    @Query("SELECT * FROM custom_product_barcodes ORDER BY productId, code")
    suspend fun getCustomProductBarcodes(): List<CustomProductBarcode>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCustomProductBarcode(row: CustomProductBarcode)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCustomProductBarcodes(rows: List<CustomProductBarcode>)

    @Query("DELETE FROM custom_product_barcodes")
    suspend fun clearCustomProductBarcodes()

    @Query("SELECT * FROM custom_products ORDER BY name, id")
    fun observeCustomProducts(): Flow<List<CustomProduct>>

    @Query("SELECT * FROM custom_products")
    suspend fun getCustomProducts(): List<CustomProduct>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCustomProducts(rows: List<CustomProduct>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCustomProduct(row: CustomProduct)

    @Query("DELETE FROM custom_products")
    suspend fun clearCustomProducts()

    @Query("SELECT * FROM stores ORDER BY name, id")
    fun observeStores(): Flow<List<ShoppingStore>>

    @Query("SELECT * FROM stores")
    suspend fun getStores(): List<ShoppingStore>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStores(rows: List<ShoppingStore>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStore(row: ShoppingStore)

    @Query("DELETE FROM stores")
    suspend fun clearStores()

    @Query("SELECT * FROM lenta_products ORDER BY name, id")
    fun observeLentaProducts(): Flow<List<StoredLentaProduct>>

    @Query("SELECT * FROM lenta_products")
    suspend fun getLentaProducts(): List<StoredLentaProduct>

    @Query("SELECT * FROM lenta_products WHERE id IN (:ids)")
    suspend fun lentaByIds(ids: List<Long>): List<StoredLentaProduct>

    @Query("SELECT DISTINCT storeId FROM lenta_products WHERE address = :address AND channel = 'locc' AND storeId > 0")
    suspend fun lentaOutletIds(address: String): List<Long>

    @Query("SELECT * FROM lenta_products ORDER BY id LIMIT 1")
    suspend fun firstLentaForOutlet(): StoredLentaProduct?

    @Query("SELECT * FROM lenta_products WHERE id = :id LIMIT 1")
    suspend fun findLentaProduct(id: Long): StoredLentaProduct?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLentaProduct(product: StoredLentaProduct)

    @Query("DELETE FROM lenta_products WHERE id = :id")
    suspend fun deleteLentaProduct(id: Long)

    @Query("DELETE FROM lenta_products")
    suspend fun clearLentaProducts()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLentaProducts(products: List<StoredLentaProduct>)

    @Query("SELECT * FROM product_barcodes ORDER BY productId, code")
    fun observeProductBarcodes(): Flow<List<StoredProductBarcode>>

    @Query("SELECT * FROM product_barcodes ORDER BY productId, code")
    suspend fun getProductBarcodes(): List<StoredProductBarcode>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertProductBarcode(row: StoredProductBarcode)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProductBarcode(row: StoredProductBarcode)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertProductBarcodes(rows: List<StoredProductBarcode>)

    @Query("DELETE FROM product_barcodes WHERE productId = :id")
    suspend fun deleteProductBarcodes(id: Long)

    @Query("DELETE FROM product_barcodes")
    suspend fun clearProductBarcodes()

    @Query("SELECT * FROM items WHERE deleted = 0 AND scopeId=:scopeId ORDER BY createdAt DESC")
    fun observeItems(scopeId: String): Flow<List<ShoppingItem>>

    @Query("SELECT * FROM items WHERE scopeId=:scopeId ORDER BY createdAt DESC")
    fun observeAllItems(scopeId: String): Flow<List<ShoppingItem>>

    @Query("SELECT * FROM items WHERE deleted = 0 AND scopeId=:scopeId ORDER BY createdAt DESC")
    suspend fun getItems(scopeId: String): List<ShoppingItem>

    @Query("SELECT * FROM items WHERE nameKey = :nameKey AND scopeId=:scopeId")
    suspend fun findByKey(nameKey: String, scopeId: String): ShoppingItem?

    @Insert
    suspend fun insertItem(item: ShoppingItem)

    @Insert
    suspend fun insertItems(items: List<ShoppingItem>)

    @Query("SELECT * FROM custom_products WHERE id = :id LIMIT 1")
    suspend fun customById(id: String): CustomProduct?

    @Query("SELECT * FROM store_products WHERE storeId=:store AND productKey=:key LIMIT 1")
    suspend fun membershipByKey(store: String, key: String): StoreProduct?

    @Query("SELECT * FROM lenta_products WHERE ean=:code OR id IN (SELECT productId FROM product_barcodes WHERE code=:code AND deleted=0)")
    suspend fun lentaByBarcode(code: String): List<StoredLentaProduct>

    @Query("""SELECT * FROM custom_products AS p WHERE p.deleted=0 AND
        (p.id IN (SELECT productId FROM custom_product_barcodes WHERE code=:code AND deleted=0)
        OR (p.barcode=:code AND NOT EXISTS (SELECT 1 FROM custom_product_barcodes AS b
            WHERE b.productId=p.id AND b.code=:code AND b.deleted=1)))""")
    suspend fun customByBarcode(code: String): List<CustomProduct>

    @Query("SELECT * FROM items WHERE id = :id AND scopeId=:scopeId")
    suspend fun findById(id: String, scopeId: String): ShoppingItem?

    @Query("SELECT * FROM items WHERE scopeId=:scopeId")
    suspend fun getAllItems(scopeId: String): List<ShoppingItem>

    @Update
    suspend fun updateItem(item: ShoppingItem)

    @Query("UPDATE items SET quantity = :quantity, updatedAt = :now, authorId = :author WHERE id = :id AND deleted = 0 AND scopeId=:scopeId")
    suspend fun setQuantity(id: String, quantity: Int, now: Long, author: String, scopeId: String)

    @Query("UPDATE items SET weightGrams = :weight, quantity = 1, updatedAt = :now, authorId = :author WHERE id = :id AND deleted = 0 AND scopeId=:scopeId")
    suspend fun setWeight(id: String, weight: Int?, now: Long, author: String, scopeId: String)

    @Query("UPDATE items SET deleted = 0, updatedAt = :now, authorId = :author, purchaseEvent = '' WHERE id = :id AND scopeId=:scopeId")
    suspend fun markRestored(id: String, now: Long, author: String, scopeId: String): Int

    @Query("DELETE FROM items WHERE id = :id AND scopeId=:scopeId")
    suspend fun deleteById(id: String, scopeId: String)

    @Query("DELETE FROM items WHERE id IN (:ids) AND scopeId=:scopeId")
    suspend fun deleteItemsByIds(ids: List<String>, scopeId: String)

    @Query("UPDATE items SET authorId = :author WHERE authorId = '' AND scopeId=:scopeId")
    suspend fun claimItems(author: String, scopeId: String)

    @Query("UPDATE items SET authorId = :new WHERE authorId = :old AND scopeId=:scopeId")
    suspend fun reassignItems(old: String, new: String, scopeId: String)

    @Query("SELECT COUNT(*) FROM items WHERE deleted = 1 AND scopeId=:scopeId")
    fun observeBoughtCount(scopeId: String): Flow<Int>

    @Query("SELECT * FROM items WHERE deleted = 1 AND scopeId=:scopeId ORDER BY updatedAt ASC")
    fun observeBought(scopeId: String): Flow<List<ShoppingItem>>

    @Query("SELECT COUNT(*) FROM items WHERE deleted = 0 AND scopeId=:scopeId")
    suspend fun countActive(scopeId: String): Int

    @Query("SELECT * FROM items WHERE deleted = 1 AND scopeId=:scopeId ORDER BY updatedAt ASC")
    suspend fun getBought(scopeId: String): List<ShoppingItem>

    @Insert
    suspend fun insertArchived(list: ArchivedList): Long

    @Query("SELECT * FROM archived_lists WHERE scopeId=:scopeId ORDER BY completedAt DESC")
    fun observeArchive(scopeId: String): Flow<List<ArchivedList>>

    @Query("SELECT * FROM archived_lists WHERE scopeId=:scopeId")
    suspend fun getArchives(scopeId: String): List<ArchivedList>

    @Query("SELECT * FROM archived_lists WHERE buyers = '' AND scopeId=:scopeId")
    suspend fun getArchivesWithoutBuyers(scopeId: String): List<ArchivedList>

    @Query("SELECT id FROM archived_lists WHERE uid = :uid AND scopeId=:scopeId")
    suspend fun archiveIdByUid(uid: String, scopeId: String): Long?

    @Query("SELECT uid FROM archived_lists WHERE id = :id AND scopeId=:scopeId")
    suspend fun archiveUid(id: Long, scopeId: String): String?

    @Query("UPDATE archived_lists SET completedAt=:completedAt,itemCount=:itemCount,items=:items,tripMillis=:tripMillis,visits=:visits,uid=:uid,buyers=:buyers,quantities=:quantities,purchaseEvents=:purchaseEvents,remainingEvents=:remainingEvents WHERE id=:id AND scopeId=:scopeId")
    suspend fun updateArchived(id: Long, completedAt: Long, itemCount: Int, items: String, tripMillis: Long,
        visits: Int, uid: String, buyers: String, quantities: String, purchaseEvents: String, remainingEvents: String, scopeId: String)

    @Query("SELECT * FROM tombstones WHERE ((scopeId=:scopeId AND kind<>5) OR (scopeId='' AND kind=5))")
    suspend fun getTombstones(scopeId: String): List<Tombstone>

    @Query("SELECT * FROM tombstones WHERE ((scopeId=:scopeId AND kind<>5) OR (scopeId='' AND kind=5))")
    fun observeTombstones(scopeId: String): Flow<List<Tombstone>>

    @Query("DELETE FROM tombstones WHERE scopeId=:scopeId AND (kind<>5 OR :scopeId='')")
    suspend fun clearTombstones(scopeId: String)

    @Query("DELETE FROM tombstones WHERE kind = :kind AND scopeId=CASE WHEN :kind=5 THEN '' ELSE :scopeId END")
    suspend fun clearTombstonesByKind(kind: Int, scopeId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTombstone(tombstone: Tombstone)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTombstones(tombstones: List<Tombstone>)

    @Query("SELECT * FROM users WHERE scopeId=:scopeId")
    fun observeUsers(scopeId: String): Flow<List<AppUser>>

    @Query("SELECT * FROM users WHERE scopeId=:scopeId")
    suspend fun getUsers(scopeId: String): List<AppUser>

    @Query("DELETE FROM users WHERE scopeId=:scopeId")
    suspend fun clearUsers(scopeId: String)

    @Query("DELETE FROM users WHERE id = :id AND scopeId=:scopeId")
    suspend fun deleteUser(id: String, scopeId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUser(user: AppUser)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUsers(users: List<AppUser>)

    @Query("DELETE FROM archived_lists WHERE id = :id AND scopeId=:scopeId")
    suspend fun deleteArchived(id: Long, scopeId: String)

    @Query("DELETE FROM items WHERE deleted = 1 AND scopeId=:scopeId")
    suspend fun purgeBought(scopeId: String)

    @Query("UPDATE items SET name = :name, createdAt = :now, updatedAt = :now, deleted = 0, authorId = :author, quantity = :quantity, weightGrams = NULL, purchaseEvent = '', plannedStoreId = '', plannedStoreAt = 0, plannedPriceKopecks = NULL, plannedPriceStoreId = '' WHERE id = :id AND scopeId=:scopeId")
    suspend fun revive(id: String, name: String, now: Long, author: String, quantity: Int, scopeId: String)

    @Query("UPDATE items SET plannedStoreId = :storeId, plannedStoreAt = :at WHERE id = :id AND scopeId=:scopeId")
    suspend fun setPlannedStore(id: String, storeId: String, at: Long, scopeId: String)

    @Query("SELECT * FROM history_revisions WHERE scopeId=:scopeId ORDER BY sequence")
    suspend fun getAllHistoryRevisions(scopeId: String): List<HistoryRevision>

    @Insert
    suspend fun insertHistoryRevisions(rows: List<HistoryRevision>)

    @Query("SELECT * FROM normalization_evidence")
    suspend fun getAllNormalizationEvidence(): List<NormalizationEvidence>
}

/** Scope is applied at the Room boundary, never accepted from a UI row. */
class ShoppingDao internal constructor(private val raw: RoomShoppingDao, private val scopeId: String) {
    suspend fun getHistoryRevisions(type: String, key: String): List<HistoryRevision> = raw.getHistoryRevisions(type, key, scopeId).map { it.copy(scopeId = "") }

    suspend fun pendingFiscalDigests(limit: Int): List<HistoryRevision> = raw.pendingFiscalDigests(limit, scopeId).map { it.copy(scopeId = "") }

    suspend fun setFiscalDigest(sequence: Long, digest: String): Unit = raw.setFiscalDigest(sequence, digest, scopeId)

    suspend fun getNormalizationEvidence(key: String): NormalizationEvidence? = raw.getNormalizationEvidence(key)

    fun observeNormalizationEvidence(): Flow<List<NormalizationEvidence>> = raw.observeNormalizationEvidence()

    suspend fun upsertNormalizationEvidence(row: NormalizationEvidence): Unit = raw.upsertNormalizationEvidence(row)

    suspend fun getCatalogReferences(): List<CatalogReferenceRow> = raw.getCatalogReferences(scopeId).map { it.copy(scopeId = "") }

    // Catalog-owned references are stored once. Only private item, purchase,
    // receipt and list-removal references belong to an individual list.
    private fun scopedReference(row: CatalogReferenceRow): CatalogReferenceRow {
        val ownerScope = when (row.ownerType) {
            "card", "barcode", "store-product", "outlet-price", "redirect", "tombstone" -> ""
            else -> scopeId
        }
        return row.copy(scopeId = ownerScope)
    }

    suspend fun upsertCatalogReferences(rows: List<CatalogReferenceRow>): Unit =
        raw.upsertCatalogReferences(rows.map(::scopedReference))

    suspend fun deleteCatalogReferences(rows: List<CatalogReferenceRow>): Unit =
        raw.deleteCatalogReferences(rows.map(::scopedReference))

    suspend fun findCatalogIdentityByUuid(uuid: String): CatalogIdentityMapping? = raw.findCatalogIdentityByUuid(uuid)

    suspend fun findCatalogIdentityByKey(key: String): CatalogIdentityMapping? = raw.findCatalogIdentityByKey(key)

    suspend fun deleteCatalogProductRows(rows: List<StoredLentaProduct>): Unit = raw.deleteCatalogProductRows(rows)

    suspend fun deleteCatalogBarcodeRows(rows: List<StoredProductBarcode>): Unit = raw.deleteCatalogBarcodeRows(rows)

    suspend fun replaceCatalogBarcodeRows(rows: List<StoredProductBarcode>): Unit = raw.replaceCatalogBarcodeRows(rows)

    suspend fun deleteCustomProductRows(rows: List<CustomProduct>): Unit = raw.deleteCustomProductRows(rows)

    suspend fun deleteCustomBarcodeRows(rows: List<CustomProductBarcode>): Unit = raw.deleteCustomBarcodeRows(rows)

    suspend fun deleteStoreRows(rows: List<ShoppingStore>): Unit = raw.deleteStoreRows(rows)

    suspend fun deleteStoreProductRows(rows: List<StoreProduct>): Unit = raw.deleteStoreProductRows(rows)

    suspend fun deleteReceiptRows(rows: List<StoredReceipt>): Unit = raw.deleteReceiptRows(rows.map { it.copy(scopeId = scopeId) })

    suspend fun deleteReceiptLinkRows(rows: List<StoredReceiptLink>): Unit = raw.deleteReceiptLinkRows(rows.map { it.copy(scopeId = scopeId) })

    suspend fun deleteUserRows(rows: List<AppUser>): Unit = raw.deleteUserRows(rows.map { it.copy(scopeId = scopeId) })

    suspend fun deleteTombstoneRows(rows: List<Tombstone>): Unit = raw.deleteTombstoneRows(rows.map { it.copy(scopeId = if (it.kind == 5) "" else scopeId) })

    suspend fun getListOutboxScope(): ListOutboxScope? = raw.getListOutboxScope(scopeId)?.copy(scopeId = "")

    suspend fun putListOutboxScope(scope: ListOutboxScope): Unit = raw.putListOutboxScope(scope.let { it.copy(scopeId = scopeId) })

    suspend fun appendListOutboxChange(change: ListOutboxChange): Unit = raw.appendListOutboxChange(change.let { it.copy(scopeId = scopeId) })

    suspend fun listOutboxWatermark(): Long? = raw.listOutboxWatermark(scopeId)

    suspend fun catalogOutboxWatermark(): Long? = raw.catalogOutboxWatermark()

    suspend fun getListOutboxChanges(): List<ListOutboxChange> = raw.getListOutboxChanges(scopeId).map { it.copy(scopeId = "") }

    suspend fun acknowledgeListOutbox(watermark: Long): Unit = raw.acknowledgeListOutbox(watermark, scopeId)

    suspend fun getIdentityMappings(): List<CatalogIdentityMapping> = raw.getIdentityMappings()

    suspend fun insertIdentityMappings(rows: List<CatalogIdentityMapping>): Unit = raw.insertIdentityMappings(rows)

    suspend fun getTripProjection(): List<TripProjection> = raw.getTripProjection(scopeId).map { it.copy(scopeId = "") }

    suspend fun insertTripProjection(rows: List<TripProjection>): Unit = raw.insertTripProjection(rows.map { it.copy(scopeId = scopeId) })

    suspend fun deleteTripProjectionRows(rows: List<TripProjection>): Unit = raw.deleteTripProjectionRows(rows.map { it.copy(scopeId = scopeId) })

    suspend fun clearTripProjection(): Unit = raw.clearTripProjection(scopeId)

    suspend fun getPurchaseProjection(): List<PurchaseProjection> = raw.getPurchaseProjection(scopeId).map { it.copy(scopeId = "") }

    suspend fun insertPurchaseProjection(rows: List<PurchaseProjection>): Unit = raw.insertPurchaseProjection(rows.map { it.copy(scopeId = scopeId) })

    suspend fun deletePurchaseProjectionRows(rows: List<PurchaseProjection>): Unit = raw.deletePurchaseProjectionRows(rows.map { it.copy(scopeId = scopeId) })

    suspend fun clearPurchaseProjection(): Unit = raw.clearPurchaseProjection(scopeId)

    suspend fun getFiscalLineProjection(): List<FiscalLineProjection> = raw.getFiscalLineProjection(scopeId).map { it.copy(scopeId = "") }

    suspend fun insertFiscalLineProjection(rows: List<FiscalLineProjection>): Unit = raw.insertFiscalLineProjection(rows.map { it.copy(scopeId = scopeId) })

    suspend fun deleteFiscalLineProjectionRows(rows: List<FiscalLineProjection>): Unit = raw.deleteFiscalLineProjectionRows(rows.map { it.copy(scopeId = scopeId) })

    suspend fun clearFiscalLineProjection(): Unit = raw.clearFiscalLineProjection(scopeId)

    suspend fun getArchitectureIssues(): List<ArchitectureProjectionIssue> = raw.getArchitectureIssues(scopeId).map { it.copy(scopeId = "") }

    suspend fun insertArchitectureIssues(rows: List<ArchitectureProjectionIssue>): Unit = raw.insertArchitectureIssues(rows.map { it.copy(scopeId = scopeId) })

    suspend fun deleteArchitectureIssuesRows(rows: List<ArchitectureProjectionIssue>): Unit = raw.deleteArchitectureIssuesRows(rows.map { it.copy(scopeId = scopeId) })

    suspend fun clearArchitectureIssues(): Unit = raw.clearArchitectureIssues(scopeId)

    suspend fun architectureProjectionDirty(): Boolean? = raw.architectureProjectionDirty(scopeId)

    suspend fun setArchitectureProjectionState(row: ArchitectureProjectionState): Unit = raw.setArchitectureProjectionState(row.let { it.copy(scopeId = scopeId) })

    suspend fun getNormalizationJob(key: String): NormalizationJob? = raw.getNormalizationJob(key)

    suspend fun getNormalizationJobs(): List<NormalizationJob> = raw.getNormalizationJobs()

    suspend fun importNormalizationJobs(rows: List<NormalizationJob>): Unit = raw.importNormalizationJobs(rows)

    suspend fun upsertNormalizationJob(row: NormalizationJob): Unit = raw.upsertNormalizationJob(row)

    suspend fun pruneNormalizationJobs(cutoff: Long, now: Long): Unit = raw.pruneNormalizationJobs(cutoff, now)

    fun observeLatestOutletPrices(provider: String, outletId: String): Flow<List<OutletPriceObservation>> = raw.observeLatestOutletPrices(provider, outletId)

    suspend fun pendingOutletCount(): Int = raw.pendingOutletCount()

    suspend fun getAllOutletPrices(): List<OutletPriceObservation> = raw.getAllOutletPrices()

    suspend fun pendingOutletPrices(limit: Int, offset: Int = 0): List<OutletPriceObservation> = raw.pendingOutletPrices(limit, offset)

    suspend fun getOutletObservation(provider: String, outletId: String, productKey: String, observedAt: Long): OutletPriceObservation? = raw.getOutletObservation(provider, outletId, productKey, observedAt)

    suspend fun getOutletPrices(provider: String, outletId: String): List<OutletPriceObservation> = raw.getOutletPrices(provider, outletId)

    suspend fun insertOutletPrice(row: OutletPriceObservation): Unit = raw.insertOutletPrice(row)

    suspend fun upsertOutletPrices(rows: List<OutletPriceObservation>): Unit = raw.upsertOutletPrices(rows)


    suspend fun getReceipts(): List<StoredReceipt> = raw.getReceipts(scopeId).map { it.copy(scopeId = "") }

    fun observeReceipts(): Flow<List<StoredReceipt>> = raw.observeReceipts(scopeId).map { rows -> rows.map { it.copy(scopeId = "") } }

    suspend fun upsertReceipts(rows: List<StoredReceipt>): Unit = raw.upsertReceipts(rows.map { it.copy(scopeId = scopeId) })

    suspend fun clearReceipts(): Unit = raw.clearReceipts(scopeId)

    suspend fun getReceiptLinks(): List<StoredReceiptLink> = raw.getReceiptLinks(scopeId).map { it.copy(scopeId = "") }

    fun observeReceiptLinks(): Flow<List<StoredReceiptLink>> = raw.observeReceiptLinks(scopeId).map { rows -> rows.map { it.copy(scopeId = "") } }

    suspend fun upsertReceiptLinks(rows: List<StoredReceiptLink>): Unit = raw.upsertReceiptLinks(rows.map { it.copy(scopeId = scopeId) })

    suspend fun clearReceiptLinks(): Unit = raw.clearReceiptLinks(scopeId)

    fun observeStoreProducts(): Flow<List<StoreProduct>> = raw.observeStoreProducts()

    suspend fun getStoreProducts(): List<StoreProduct> = raw.getStoreProducts()

    suspend fun getPricedStoreProducts(storeId: String): List<StoreProduct> = raw.getPricedStoreProducts(storeId)

    suspend fun upsertStoreProduct(row: StoreProduct): Unit = raw.upsertStoreProduct(row)

    suspend fun upsertStoreProducts(rows: List<StoreProduct>): Unit = raw.upsertStoreProducts(rows)

    suspend fun clearStoreProducts(): Unit = raw.clearStoreProducts()

    fun observeCustomProductBarcodes(): Flow<List<CustomProductBarcode>> = raw.observeCustomProductBarcodes()

    suspend fun getCustomProductBarcodes(): List<CustomProductBarcode> = raw.getCustomProductBarcodes()

    suspend fun upsertCustomProductBarcode(row: CustomProductBarcode): Unit = raw.upsertCustomProductBarcode(row)

    suspend fun upsertCustomProductBarcodes(rows: List<CustomProductBarcode>): Unit = raw.upsertCustomProductBarcodes(rows)

    suspend fun clearCustomProductBarcodes(): Unit = raw.clearCustomProductBarcodes()

    fun observeCustomProducts(): Flow<List<CustomProduct>> = raw.observeCustomProducts()

    suspend fun getCustomProducts(): List<CustomProduct> = raw.getCustomProducts()

    suspend fun upsertCustomProducts(rows: List<CustomProduct>): Unit = raw.upsertCustomProducts(rows)

    suspend fun upsertCustomProduct(row: CustomProduct): Unit = raw.upsertCustomProduct(row)

    suspend fun clearCustomProducts(): Unit = raw.clearCustomProducts()

    fun observeStores(): Flow<List<ShoppingStore>> = raw.observeStores()

    suspend fun getStores(): List<ShoppingStore> = raw.getStores()

    suspend fun upsertStores(rows: List<ShoppingStore>): Unit = raw.upsertStores(rows)

    suspend fun upsertStore(row: ShoppingStore): Unit = raw.upsertStore(row)

    suspend fun clearStores(): Unit = raw.clearStores()

    fun observeLentaProducts(): Flow<List<StoredLentaProduct>> = raw.observeLentaProducts()

    suspend fun lentaByIds(ids: List<Long>) = raw.lentaByIds(ids)
    suspend fun lentaOutletIds(address: String) = raw.lentaOutletIds(address)
    suspend fun firstLentaForOutlet() = raw.firstLentaForOutlet()
    suspend fun getLentaProducts(): List<StoredLentaProduct> = raw.getLentaProducts()

    suspend fun findLentaProduct(id: Long): StoredLentaProduct? = raw.findLentaProduct(id)

    suspend fun upsertLentaProduct(product: StoredLentaProduct): Unit = raw.upsertLentaProduct(product)

    suspend fun deleteLentaProduct(id: Long): Unit = raw.deleteLentaProduct(id)

    suspend fun clearLentaProducts(): Unit = raw.clearLentaProducts()

    suspend fun upsertLentaProducts(products: List<StoredLentaProduct>): Unit = raw.upsertLentaProducts(products)

    fun observeProductBarcodes(): Flow<List<StoredProductBarcode>> = raw.observeProductBarcodes()

    suspend fun getProductBarcodes(): List<StoredProductBarcode> = raw.getProductBarcodes()

    suspend fun insertProductBarcode(row: StoredProductBarcode): Unit = raw.insertProductBarcode(row)

    suspend fun upsertProductBarcode(row: StoredProductBarcode): Unit = raw.upsertProductBarcode(row)

    suspend fun insertProductBarcodes(rows: List<StoredProductBarcode>): Unit = raw.insertProductBarcodes(rows)

    suspend fun deleteProductBarcodes(id: Long): Unit = raw.deleteProductBarcodes(id)

    suspend fun clearProductBarcodes(): Unit = raw.clearProductBarcodes()

    fun observeItems(): Flow<List<ShoppingItem>> = raw.observeItems(scopeId).map { rows -> rows.map { it.copy(scopeId = "") } }

    fun observeAllItems(): Flow<List<ShoppingItem>> = raw.observeAllItems(scopeId).map { rows -> rows.map { it.copy(scopeId = "") } }

    suspend fun getItems(): List<ShoppingItem> = raw.getItems(scopeId).map { it.copy(scopeId = "") }

    suspend fun findByKey(nameKey: String): ShoppingItem? = raw.findByKey(nameKey, scopeId)?.copy(scopeId = "")

    suspend fun insertItem(item: ShoppingItem): Unit = raw.insertItem(item.let { it.copy(scopeId = scopeId) })

    suspend fun insertItems(items: List<ShoppingItem>) = raw.insertItems(items.map { it.copy(scopeId = scopeId) })
    suspend fun customById(id: String) = raw.customById(id)
    suspend fun membershipByKey(store: String, key: String) = raw.membershipByKey(store, key)
    suspend fun lentaByBarcode(code: String) = raw.lentaByBarcode(code)
    suspend fun customByBarcode(code: String) = raw.customByBarcode(code)

    suspend fun findById(id: String): ShoppingItem? = raw.findById(id, scopeId)?.copy(scopeId = "")

    suspend fun getAllItems(): List<ShoppingItem> = raw.getAllItems(scopeId).map { it.copy(scopeId = "") }

    suspend fun updateItem(item: ShoppingItem): Unit = raw.updateItem(item.let { it.copy(scopeId = scopeId) })

    suspend fun setQuantity(id: String, quantity: Int, now: Long, author: String): Unit = raw.setQuantity(id, quantity, now, author, scopeId)

    suspend fun setWeight(id: String, weight: Int?, now: Long, author: String): Unit = raw.setWeight(id, weight, now, author, scopeId)

    suspend fun markRestored(id: String, now: Long, author: String): Int = raw.markRestored(id, now, author, scopeId)

    suspend fun deleteById(id: String): Unit = raw.deleteById(id, scopeId)

    suspend fun deleteItemsByIds(ids: List<String>): Unit = raw.deleteItemsByIds(ids, scopeId)

    suspend fun claimItems(author: String): Unit = raw.claimItems(author, scopeId)

    suspend fun reassignItems(old: String, new: String): Unit = raw.reassignItems(old, new, scopeId)

    fun observeBoughtCount(): Flow<Int> = raw.observeBoughtCount(scopeId)

    fun observeBought(): Flow<List<ShoppingItem>> = raw.observeBought(scopeId).map { rows -> rows.map { it.copy(scopeId = "") } }

    suspend fun countActive(): Int = raw.countActive(scopeId)

    suspend fun getBought(): List<ShoppingItem> = raw.getBought(scopeId).map { it.copy(scopeId = "") }

    suspend fun insertArchived(list: ArchivedList): Long = raw.insertArchived(list.let { it.copy(scopeId = scopeId) })

    fun observeArchive(): Flow<List<ArchivedList>> = raw.observeArchive(scopeId).map { rows -> rows.map { it.copy(scopeId = "") } }

    suspend fun getArchives(): List<ArchivedList> = raw.getArchives(scopeId).map { it.copy(scopeId = "") }

    suspend fun getArchivesWithoutBuyers(): List<ArchivedList> = raw.getArchivesWithoutBuyers(scopeId).map { it.copy(scopeId = "") }

    suspend fun archiveIdByUid(uid: String): Long? = raw.archiveIdByUid(uid, scopeId)

    suspend fun archiveUid(id: Long): String? = raw.archiveUid(id, scopeId)

    suspend fun updateArchived(list: ArchivedList): Unit = raw.updateArchived(list.id, list.completedAt,
        list.itemCount, list.items, list.tripMillis, list.visits, list.uid, list.buyers, list.quantities,
        list.purchaseEvents, list.remainingEvents, scopeId)

    suspend fun getTombstones(): List<Tombstone> = raw.getTombstones(scopeId).map { it.copy(scopeId = "") }

    fun observeTombstones(): Flow<List<Tombstone>> = raw.observeTombstones(scopeId).map { rows -> rows.map { it.copy(scopeId = "") } }

    suspend fun clearTombstones(): Unit = raw.clearTombstones(scopeId)

    suspend fun clearTombstonesByKind(kind: Int): Unit = raw.clearTombstonesByKind(kind, scopeId)

    suspend fun upsertTombstone(tombstone: Tombstone): Unit = raw.upsertTombstone(tombstone.let { it.copy(scopeId = if (it.kind == 5) "" else scopeId) })

    suspend fun upsertTombstones(tombstones: List<Tombstone>): Unit = raw.upsertTombstones(tombstones.map { it.copy(scopeId = if (it.kind == 5) "" else scopeId) })

    fun observeUsers(): Flow<List<AppUser>> = raw.observeUsers(scopeId).map { rows -> rows.map { it.copy(scopeId = "") } }

    suspend fun getUsers(): List<AppUser> = raw.getUsers(scopeId).map { it.copy(scopeId = "") }

    suspend fun clearUsers(): Unit = raw.clearUsers(scopeId)

    suspend fun deleteUser(id: String): Unit = raw.deleteUser(id, scopeId)

    suspend fun upsertUser(user: AppUser): Unit = raw.upsertUser(user.let { it.copy(scopeId = scopeId) })

    suspend fun insertUsers(users: List<AppUser>): Unit = raw.insertUsers(users.map { it.copy(scopeId = scopeId) })

    suspend fun deleteArchived(id: Long): Unit = raw.deleteArchived(id, scopeId)

    suspend fun purgeBought(): Unit = raw.purgeBought(scopeId)

    suspend fun revive(id: String, name: String, now: Long, author: String, quantity: Int): Unit = raw.revive(id, name, now, author, quantity, scopeId)

    suspend fun setPlannedStore(id: String, storeId: String, at: Long): Unit = raw.setPlannedStore(id, storeId, at, scopeId)

    suspend fun getAllHistoryRevisions(): List<HistoryRevision> = raw.getAllHistoryRevisions(scopeId).map { it.copy(scopeId = "") }

    suspend fun insertHistoryRevisions(rows: List<HistoryRevision>): Unit = raw.insertHistoryRevisions(rows.map { it.copy(scopeId = scopeId) })

    suspend fun getAllNormalizationEvidence(): List<NormalizationEvidence> = raw.getAllNormalizationEvidence()
}
