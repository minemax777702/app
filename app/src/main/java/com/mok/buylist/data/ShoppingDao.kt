package com.mok.buylist.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface ShoppingDao {
    @Query("SELECT * FROM history_revisions WHERE entityType=:type AND entityKey=:key ORDER BY sequence")
    suspend fun getHistoryRevisions(type: String, key: String): List<HistoryRevision>
    @Query("SELECT * FROM history_revisions WHERE entityType='receipt' AND fiscalDigest IS NULL ORDER BY sequence LIMIT :limit")
    suspend fun pendingFiscalDigests(limit: Int): List<HistoryRevision>
    @Query("UPDATE history_revisions SET fiscalDigest=:digest WHERE sequence=:sequence AND fiscalDigest IS NULL")
    suspend fun setFiscalDigest(sequence: Long, digest: String)
    @Query("SELECT * FROM normalization_evidence WHERE jobKey=:key")
    suspend fun getNormalizationEvidence(key: String): NormalizationEvidence?
    @Query("SELECT * FROM normalization_evidence ORDER BY checkedAt DESC")
    fun observeNormalizationEvidence(): Flow<List<NormalizationEvidence>>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNormalizationEvidence(row: NormalizationEvidence)

    @Query("SELECT * FROM catalog_references ORDER BY ownerType,ownerKey,role")
    suspend fun getCatalogReferences(): List<CatalogReferenceRow>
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

    @Query("SELECT * FROM list_outbox_scope WHERE id=1")
    suspend fun getListOutboxScope(): ListOutboxScope?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putListOutboxScope(scope: ListOutboxScope)
    @Insert
    suspend fun appendListOutboxChange(change: ListOutboxChange)
    @Query("SELECT max(sequence) FROM list_outbox_changes")
    suspend fun listOutboxWatermark(): Long?
    // Include bootstrap and tombstones. Acknowledged sequence is checked
    // separately so pruning the outbox cannot hide an intervening catalog edit.
    @Query("SELECT max(sequence) FROM list_outbox_changes WHERE entityType IN ('snapshot','lenta_products','product_barcodes','custom_products','stores','custom_product_barcodes','store_products','tombstones')")
    suspend fun catalogOutboxWatermark(): Long?
    @Query("SELECT * FROM list_outbox_changes ORDER BY sequence")
    suspend fun getListOutboxChanges(): List<ListOutboxChange>
    @Query("DELETE FROM list_outbox_changes WHERE sequence <= :watermark")
    suspend fun acknowledgeListOutbox(watermark: Long)

    @Query("SELECT * FROM catalog_identity_map ORDER BY legacyKey")
    suspend fun getIdentityMappings(): List<CatalogIdentityMapping>
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIdentityMappings(rows: List<CatalogIdentityMapping>)

    @Query("SELECT * FROM trip_projection ORDER BY uid")
    suspend fun getTripProjection(): List<TripProjection>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTripProjection(rows: List<TripProjection>)
    @Delete
    suspend fun deleteTripProjectionRows(rows: List<TripProjection>)
    @Query("DELETE FROM trip_projection")
    suspend fun clearTripProjection()

    @Query("SELECT * FROM purchase_projection ORDER BY archiveUid,kind,lineIndex")
    suspend fun getPurchaseProjection(): List<PurchaseProjection>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPurchaseProjection(rows: List<PurchaseProjection>)
    @Delete
    suspend fun deletePurchaseProjectionRows(rows: List<PurchaseProjection>)
    @Query("DELETE FROM purchase_projection")
    suspend fun clearPurchaseProjection()

    @Query("SELECT * FROM fiscal_line_projection ORDER BY receiptKey,lineIndex")
    suspend fun getFiscalLineProjection(): List<FiscalLineProjection>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFiscalLineProjection(rows: List<FiscalLineProjection>)
    @Delete
    suspend fun deleteFiscalLineProjectionRows(rows: List<FiscalLineProjection>)
    @Query("DELETE FROM fiscal_line_projection")
    suspend fun clearFiscalLineProjection()

    @Query("SELECT * FROM architecture_projection_issues ORDER BY issue")
    suspend fun getArchitectureIssues(): List<ArchitectureProjectionIssue>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertArchitectureIssues(rows: List<ArchitectureProjectionIssue>)
    @Delete
    suspend fun deleteArchitectureIssuesRows(rows: List<ArchitectureProjectionIssue>)
    @Query("DELETE FROM architecture_projection_issues")
    suspend fun clearArchitectureIssues()
    @Query("SELECT dirty FROM architecture_projection_state WHERE id=1")
    suspend fun architectureProjectionDirty(): Boolean?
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
    @Delete
    suspend fun deleteOutletPriceRows(rows: List<OutletPriceObservation>)

    @Query("SELECT * FROM archive_receipts")
    suspend fun getReceipts(): List<StoredReceipt>
    @Query("SELECT * FROM archive_receipts")
    fun observeReceipts(): Flow<List<StoredReceipt>>
    // REPLACE удаляет старую строку и создаёт ложную ревизию удаления чека.
    @Upsert
    suspend fun upsertReceipts(rows: List<StoredReceipt>)
    @Query("DELETE FROM archive_receipts")
    suspend fun clearReceipts()
    @Query("SELECT * FROM receipt_links")
    suspend fun getReceiptLinks(): List<StoredReceiptLink>
    @Query("SELECT * FROM receipt_links")
    fun observeReceiptLinks(): Flow<List<StoredReceiptLink>>
    @Upsert
    suspend fun upsertReceiptLinks(rows: List<StoredReceiptLink>)
    @Query("DELETE FROM receipt_links")
    suspend fun clearReceiptLinks()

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

    @Query("SELECT * FROM items WHERE deleted = 0 ORDER BY createdAt DESC")
    fun observeItems(): Flow<List<ShoppingItem>>

    @Query("SELECT * FROM items ORDER BY createdAt DESC")
    fun observeAllItems(): Flow<List<ShoppingItem>>

    @Query("SELECT * FROM items WHERE deleted = 0 ORDER BY createdAt DESC")
    suspend fun getItems(): List<ShoppingItem>

    @Query("SELECT * FROM items WHERE nameKey = :nameKey")
    suspend fun findByKey(nameKey: String): ShoppingItem?

    @Insert
    suspend fun insertItem(item: ShoppingItem)

    @Query("SELECT * FROM items WHERE id = :id")
    suspend fun findById(id: String): ShoppingItem?

    @Query("SELECT * FROM items")
    suspend fun getAllItems(): List<ShoppingItem>

    @Update
    suspend fun updateItem(item: ShoppingItem)

    @Query("UPDATE items SET quantity = :quantity, updatedAt = :now, authorId = :author WHERE id = :id AND deleted = 0")
    suspend fun setQuantity(id: String, quantity: Int, now: Long, author: String)

    @Query("UPDATE items SET weightGrams = :weight, quantity = 1, updatedAt = :now, authorId = :author WHERE id = :id AND deleted = 0")
    suspend fun setWeight(id: String, weight: Int?, now: Long, author: String)

    /** @return сколько строк обновлено; 0 — товар уже стёрт из базы. */
    @Query("UPDATE items SET deleted = 0, updatedAt = :now, authorId = :author, purchaseEvent = '' WHERE id = :id")
    suspend fun markRestored(id: String, now: Long, author: String): Int

    @Query("DELETE FROM items WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM items WHERE id IN (:ids)")
    suspend fun deleteItemsByIds(ids: List<String>)

    /** Данные, созданные до регистрации, принадлежат тому, кто зарегистрировался. */
    @Query("UPDATE items SET authorId = :author WHERE authorId = ''")
    suspend fun claimItems(author: String)

    /** Смена идентичности при восстановлении копии: действия прежнего id становятся действиями [new]. */
    @Query("UPDATE items SET authorId = :new WHERE authorId = :old")
    suspend fun reassignItems(old: String, new: String)

    @Query("SELECT COUNT(*) FROM items WHERE deleted = 1")
    fun observeBoughtCount(): Flow<Int>

    @Query("SELECT * FROM items WHERE deleted = 1 ORDER BY updatedAt ASC")
    fun observeBought(): Flow<List<ShoppingItem>>

    @Query("SELECT COUNT(*) FROM items WHERE deleted = 0")
    suspend fun countActive(): Int

    /** Купленные товары в порядке покупки. */
    @Query("SELECT * FROM items WHERE deleted = 1 ORDER BY updatedAt ASC")
    suspend fun getBought(): List<ShoppingItem>

    /** @return id новой записи архива. */
    @Insert
    suspend fun insertArchived(list: ArchivedList): Long

    @Query("SELECT * FROM archived_lists ORDER BY completedAt DESC")
    fun observeArchive(): Flow<List<ArchivedList>>

    @Query("SELECT * FROM archived_lists")
    suspend fun getArchives(): List<ArchivedList>

    @Query("SELECT * FROM archived_lists WHERE buyers = ''")
    suspend fun getArchivesWithoutBuyers(): List<ArchivedList>

    @Query("SELECT id FROM archived_lists WHERE uid = :uid")
    suspend fun archiveIdByUid(uid: String): Long?

    @Query("SELECT uid FROM archived_lists WHERE id = :id")
    suspend fun archiveUid(id: Long): String?

    @Update
    suspend fun updateArchived(list: ArchivedList)

    @Query("SELECT * FROM tombstones")
    suspend fun getTombstones(): List<Tombstone>

    @Query("SELECT * FROM tombstones")
    fun observeTombstones(): Flow<List<Tombstone>>

    @Query("DELETE FROM tombstones")
    suspend fun clearTombstones()

    @Query("DELETE FROM tombstones WHERE kind = :kind")
    suspend fun clearTombstonesByKind(kind: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTombstone(tombstone: Tombstone)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTombstones(tombstones: List<Tombstone>)

    @Query("SELECT * FROM users")
    fun observeUsers(): Flow<List<AppUser>>

    @Query("SELECT * FROM users")
    suspend fun getUsers(): List<AppUser>

    @Query("DELETE FROM users")
    suspend fun clearUsers()

    @Query("DELETE FROM users WHERE id = :id")
    suspend fun deleteUser(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUser(user: AppUser)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUsers(users: List<AppUser>)

    @Query("DELETE FROM archived_lists WHERE id = :id")
    suspend fun deleteArchived(id: Long)

    /** Новый «поход в магазин»: купленные товары прошлого списка больше не нужны. */
    @Query("DELETE FROM items WHERE deleted = 1")
    suspend fun purgeBought()

    /** Товар снова добавлен после покупки: оживляем ту же строку, он снова наверху списка. */
    @Query("UPDATE items SET name = :name, createdAt = :now, updatedAt = :now, deleted = 0, authorId = :author, quantity = :quantity, weightGrams = NULL, purchaseEvent = '', plannedStoreId = '', plannedStoreAt = 0 WHERE id = :id")
    suspend fun revive(id: String, name: String, now: Long, author: String, quantity: Int)

    @Query("UPDATE items SET plannedStoreId = :storeId, plannedStoreAt = :at WHERE id = :id")
    suspend fun setPlannedStore(id: String, storeId: String, at: Long)

}
