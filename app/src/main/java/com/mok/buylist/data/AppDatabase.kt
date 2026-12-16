package com.mok.buylist.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ShoppingItem::class,
        ArchivedList::class,
        Tombstone::class,
        AppUser::class,
        StoredLentaProduct::class,
        StoredProductBarcode::class,
        CustomProduct::class,
        ShoppingStore::class,
        CustomProductBarcode::class,
        StoreProduct::class,
        StoredReceipt::class,
        StoredReceiptLink::class,
        OutletPriceObservation::class,
        CatalogIdentityMapping::class,
        TripProjection::class,
        PurchaseProjection::class,
        FiscalLineProjection::class,
        ArchitectureProjectionIssue::class,
        ArchitectureProjectionState::class,
        NormalizationJob::class,
        ListOutboxChange::class,
        ListOutboxScope::class,
        CatalogReferenceRow::class,
        HistoryRevision::class,
        NormalizationEvidence::class,
    ],
    version = 35,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun roomShoppingDao(): RoomShoppingDao
    fun shoppingDao(scopeId: String = ""): ShoppingDao = ShoppingDao(roomShoppingDao(), scopeId)

    companion object {
        /** Добавляем поля: время изменения и отметку об удалении. */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE items ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE items ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE items SET updatedAt = createdAt")
            }
        }

        /** Архив завершённых списков. */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS archived_lists (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "completedAt INTEGER NOT NULL, " +
                        "itemCount INTEGER NOT NULL, " +
                        "items TEXT NOT NULL)"
                )
            }
        }

        /** Время похода в архиве. У старых записей оно неизвестно (0). */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE archived_lists ADD COLUMN tripMillis INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE archived_lists ADD COLUMN visits INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** Цены и количество купленного, введённые после похода. */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS purchases (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "nameKey TEXT NOT NULL, " +
                        "name TEXT NOT NULL, " +
                        "priceKopecks INTEGER NOT NULL, " +
                        "quantity REAL NOT NULL, " +
                        "unit TEXT NOT NULL, " +
                        "boughtAt INTEGER NOT NULL, " +
                        "archivedListId INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_purchases_nameKey ON purchases (nameKey)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_purchases_archivedListId ON purchases (archivedListId)")
            }
        }

        /** База продуктов: текущая цена продукта и дата её изменения. */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS product_prices (" +
                        "nameKey TEXT NOT NULL PRIMARY KEY, " +
                        "name TEXT NOT NULL, " +
                        "priceKopecks INTEGER NOT NULL, " +
                        "unit TEXT NOT NULL, " +
                        "updatedAt INTEGER NOT NULL)"
                )
                // Уже введённые цены не пропадают: последняя цена каждого продукта становится его ценой в базе.
                // Дата изменения — день той покупки, точнее старая версия не знала.
                db.execSQL(
                    "INSERT INTO product_prices (nameKey, name, priceKopecks, unit, updatedAt) " +
                        "SELECT p.nameKey, p.name, p.priceKopecks, p.unit, p.boughtAt FROM purchases p " +
                        "WHERE p.id = (SELECT q.id FROM purchases q WHERE q.nameKey = p.nameKey " +
                        "ORDER BY q.boughtAt DESC, q.id DESC LIMIT 1)"
                )
            }
        }

        /** Продукты, удалённые пользователем из базы продуктов. */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS hidden_products (nameKey TEXT NOT NULL PRIMARY KEY)")
            }
        }

        /**
         * Синхронизация по QR: автор действий, глобальный идентификатор записей архива, «надгробия» удалений
         * и список пользователей.
         */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE items ADD COLUMN authorId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE archived_lists ADD COLUMN uid TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE archived_lists ADD COLUMN buyers TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE archived_lists ADD COLUMN pricesAt INTEGER NOT NULL DEFAULT 0")
                // Старые записи получают случайный uid (randomblob вычисляется для каждой строки отдельно).
                db.execSQL("UPDATE archived_lists SET uid = lower(hex(randomblob(16)))")
                db.execSQL(
                    "UPDATE archived_lists SET pricesAt = completedAt " +
                        "WHERE id IN (SELECT DISTINCT archivedListId FROM purchases)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_archived_lists_uid ON archived_lists (uid)")
                db.execSQL("ALTER TABLE hidden_products ADD COLUMN hiddenAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS tombstones (" +
                        "kind INTEGER NOT NULL, " +
                        "target TEXT NOT NULL, " +
                        "deletedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(kind, target))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS users (" +
                        "id TEXT NOT NULL, " +
                        "name TEXT NOT NULL, " +
                        "updatedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(id))"
                )
            }
        }

        /** Удаляет отключённый учёт цен, сохраняя архив покупок. */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE archived_lists_new (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "completedAt INTEGER NOT NULL, itemCount INTEGER NOT NULL, items TEXT NOT NULL, " +
                        "tripMillis INTEGER NOT NULL DEFAULT 0, visits INTEGER NOT NULL DEFAULT 0, " +
                        "uid TEXT NOT NULL DEFAULT '', buyers TEXT NOT NULL DEFAULT '')"
                )
                db.execSQL(
                    "INSERT INTO archived_lists_new (id, completedAt, itemCount, items, tripMillis, visits, uid, buyers) " +
                        "SELECT id, completedAt, itemCount, items, tripMillis, visits, uid, buyers FROM archived_lists"
                )
                db.execSQL("DROP TABLE archived_lists")
                db.execSQL("ALTER TABLE archived_lists_new RENAME TO archived_lists")
                db.execSQL("CREATE UNIQUE INDEX index_archived_lists_uid ON archived_lists (uid)")
                db.execSQL("DROP TABLE IF EXISTS purchases")
                db.execSQL("DROP TABLE IF EXISTS product_prices")
                db.execSQL("DELETE FROM tombstones WHERE kind = 2")
            }
        }

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE items ADD COLUMN quantity INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE archived_lists ADD COLUMN quantities TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE items ADD COLUMN purchaseEvent TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE archived_lists ADD COLUMN purchaseEvents TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS lenta_products (id INTEGER NOT NULL PRIMARY KEY, name TEXT NOT NULL, image TEXT NOT NULL, pack TEXT NOT NULL, priceKopecks INTEGER, priceType TEXT NOT NULL, ean TEXT NOT NULL, address TEXT NOT NULL, storeId INTEGER NOT NULL, channel TEXT NOT NULL, fetchedAt INTEGER NOT NULL)")
            }
        }

        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE items ADD COLUMN productId INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE lenta_products ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS history")
                db.execSQL("DROP TABLE IF EXISTS hidden_products")
                db.execSQL("DELETE FROM tombstones WHERE kind IN (1, 3)")
            }
        }

        private val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE archived_lists ADD COLUMN remainingEvents TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE items ADD COLUMN weightGrams INTEGER")
            }
        }

        private val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS product_barcodes (productId INTEGER NOT NULL, code TEXT NOT NULL, PRIMARY KEY(productId, code))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_product_barcodes_code ON product_barcodes (code)")
                db.execSQL("INSERT OR IGNORE INTO product_barcodes (productId, code) SELECT id, TRIM(ean) FROM lenta_products WHERE LENGTH(TRIM(ean)) IN (8, 12, 13) AND TRIM(ean) NOT GLOB '*[^0-9]*'")
            }
        }

        private val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE product_barcodes ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE product_barcodes ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS custom_products (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, barcode TEXT NOT NULL, updatedAt INTEGER NOT NULL, deleted INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS stores (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, nameKey TEXT NOT NULL, updatedAt INTEGER NOT NULL, deleted INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_stores_nameKey ON stores (nameKey)")
                db.execSQL("ALTER TABLE items ADD COLUMN customProductId TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS custom_product_barcodes (productId TEXT NOT NULL, code TEXT NOT NULL, updatedAt INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(productId, code))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_custom_product_barcodes_code ON custom_product_barcodes (code)")
                db.execSQL("INSERT OR IGNORE INTO custom_product_barcodes (productId, code, updatedAt, deleted) SELECT id, TRIM(barcode), updatedAt, 0 FROM custom_products WHERE LENGTH(TRIM(barcode)) IN (8, 12, 13) AND TRIM(barcode) NOT GLOB '*[^0-9]*' AND deleted = 0")
            }
        }

        private val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE custom_products ADD COLUMN estimatedPriceKopecks INTEGER")
            }
        }

        private val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE custom_products ADD COLUMN isWeighted INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS store_products (storeId TEXT NOT NULL, productKey TEXT NOT NULL, priceKopecks INTEGER, updatedAt INTEGER NOT NULL, deleted INTEGER NOT NULL, PRIMARY KEY(storeId, productKey))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_store_products_productKey ON store_products (productKey)")
            }
        }

        private val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE lenta_products ADD COLUMN isWeighted INTEGER")
            }
        }

        private val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS archive_receipts (`key` TEXT NOT NULL PRIMARY KEY, archiveUid TEXT NOT NULL, storeId TEXT NOT NULL, json TEXT NOT NULL, updatedAt INTEGER NOT NULL, deleted INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_archive_receipts_archiveUid ON archive_receipts (archiveUid)")
                db.execSQL("CREATE TABLE IF NOT EXISTS receipt_links (receiptKey TEXT NOT NULL, lineIndex INTEGER NOT NULL, eventIds TEXT NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(receiptKey, lineIndex))")
            }
        }

        private val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE items ADD COLUMN plannedStoreId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE items ADD COLUMN plannedStoreAt INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS outlet_price_observations (provider TEXT NOT NULL, outletId TEXT NOT NULL, productKey TEXT NOT NULL, observedAt INTEGER NOT NULL, priceKopecks INTEGER NOT NULL, weighted INTEGER NOT NULL, priceType TEXT NOT NULL, synced INTEGER NOT NULL, PRIMARY KEY(provider,outletId,productKey,observedAt))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_outlet_price_observations_synced ON outlet_price_observations (synced)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_outlet_price_observations_provider_outletId_productKey ON outlet_price_observations (provider,outletId,productKey)")
                db.execSQL("INSERT OR IGNORE INTO outlet_price_observations (provider,outletId,productKey,observedAt,priceKopecks,weighted,priceType,synced) SELECT 'lenta',CAST(storeId AS TEXT),'lenta:'||id,fetchedAt,priceKopecks,isWeighted,SUBSTR(priceType,1,40),0 FROM lenta_products WHERE storeId>0 AND channel='locc' AND fetchedAt>0 AND isWeighted IS NOT NULL AND priceKopecks BETWEEN 0 AND 1000000000")
            }
        }

        // Additive migration. The existing tables remain the write authority.
        private val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS catalog_identity_map (legacyKey TEXT NOT NULL PRIMARY KEY, productUuid TEXT NOT NULL)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_catalog_identity_map_productUuid ON catalog_identity_map (productUuid)")
                db.execSQL("CREATE TABLE IF NOT EXISTS trip_projection (uid TEXT NOT NULL PRIMARY KEY, completedAt INTEGER NOT NULL, itemCount INTEGER NOT NULL, tripMillis INTEGER NOT NULL, visits INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS purchase_projection (archiveUid TEXT NOT NULL, kind TEXT NOT NULL, lineIndex INTEGER NOT NULL, eventId TEXT, legacyProductKey TEXT, productUuid TEXT, name TEXT NOT NULL, buyer TEXT NOT NULL, storeId TEXT NOT NULL, quantity INTEGER, weightGrams INTEGER, unitPriceKopecks INTEGER, paidKopecks INTEGER, boughtAt INTEGER, rawEvent TEXT NOT NULL, PRIMARY KEY(archiveUid,kind,lineIndex))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_purchase_projection_eventId ON purchase_projection (eventId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_purchase_projection_productUuid ON purchase_projection (productUuid)")
                db.execSQL("CREATE TABLE IF NOT EXISTS fiscal_line_projection (receiptKey TEXT NOT NULL, lineIndex INTEGER NOT NULL, groupedIndex INTEGER NOT NULL, name TEXT NOT NULL, unit INTEGER NOT NULL, quantity TEXT NOT NULL, unitPriceKopecks INTEGER NOT NULL, sumKopecks INTEGER NOT NULL, barcode TEXT NOT NULL, PRIMARY KEY(receiptKey,lineIndex))")
                db.execSQL("CREATE TABLE IF NOT EXISTS architecture_projection_issues (issue TEXT NOT NULL PRIMARY KEY)")
                db.execSQL("CREATE TABLE IF NOT EXISTS architecture_projection_state (id INTEGER NOT NULL PRIMARY KEY, dirty INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS normalization_jobs (jobKey TEXT NOT NULL PRIMARY KEY, failures INTEGER NOT NULL, nextAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_normalization_jobs_nextAt ON normalization_jobs (nextAt)")
            }
        }

        private val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS list_outbox_changes (sequence INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, entityType TEXT NOT NULL, entityKey TEXT NOT NULL, operation TEXT NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS list_outbox_scope (id INTEGER NOT NULL PRIMARY KEY, accountId TEXT NOT NULL, listId TEXT NOT NULL, acknowledgedRevision INTEGER NOT NULL, acknowledgedSequence INTEGER NOT NULL)")
            }
        }

        private val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS catalog_references (ownerType TEXT NOT NULL, ownerKey TEXT NOT NULL, role TEXT NOT NULL, legacyKey TEXT, productUuid TEXT, resolvedUuid TEXT, status TEXT NOT NULL, PRIMARY KEY(ownerType,ownerKey,role), FOREIGN KEY(productUuid) REFERENCES catalog_identity_map(productUuid) ON UPDATE NO ACTION ON DELETE NO ACTION, FOREIGN KEY(resolvedUuid) REFERENCES catalog_identity_map(productUuid) ON UPDATE NO ACTION ON DELETE NO ACTION)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_catalog_references_productUuid ON catalog_references (productUuid)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_catalog_references_resolvedUuid ON catalog_references (resolvedUuid)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_catalog_references_legacyKey ON catalog_references (legacyKey)")
                db.execSQL("UPDATE architecture_projection_state SET dirty=1")
            }
        }

        private val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(HistoryRevisionTracking.CREATE_TABLE)
                db.execSQL(HistoryRevisionTracking.CREATE_INDEX)
                db.execSQL("CREATE TABLE IF NOT EXISTS normalization_evidence (jobKey TEXT NOT NULL PRIMARY KEY, sourceKey TEXT NOT NULL, sourceUpdatedAt INTEGER NOT NULL, provider TEXT NOT NULL, status TEXT NOT NULL, targetKey TEXT, candidateKeys TEXT NOT NULL, checkedAt INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_normalization_evidence_sourceKey_sourceUpdatedAt ON normalization_evidence(sourceKey,sourceUpdatedAt)")
                HistoryRevisionTracking.install(db, backfill = true)
                db.execSQL("UPDATE architecture_projection_state SET dirty=1")
            }
        }

        // Refresh derived reference rows once after the new UUID reconciliation
        // rules are installed. Never rewrite the source facts or reservations.
        private val MIGRATION_32_33 = object : Migration(32, 33) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE architecture_projection_state SET dirty=1")
            }
        }

        /** A07: preserve existing rows while introducing an explicit list scope.
         * Blank scope is the standalone guest database or account-wide catalog. */
        private val MIGRATION_34_35 = object : Migration(34, 35) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE items ADD COLUMN plannedPriceKopecks INTEGER")
                db.execSQL("ALTER TABLE items ADD COLUMN plannedPriceStoreId TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_33_34 = object : Migration(33, 34) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // AUTOINCREMENT watermarks survive pruning and rebuilding.
                // Reusing a sequence below a previously acknowledged value
                // would make a new offline mutation look already confirmed.
                val sequences = db.query("SELECT name,seq FROM sqlite_sequence WHERE name IN ('archived_lists','history_revisions','list_outbox_changes')").use { cursor ->
                    buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getLong(1)) }
                }
                val obsolete = db.query("SELECT name FROM sqlite_master WHERE type='trigger' AND (name LIKE 'history_%' OR name LIKE 'architecture_dirty_%' OR name LIKE 'list_outbox_%')").use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                }
                for (name in obsolete) db.execSQL("DROP TRIGGER IF EXISTS `" + name.replace("`", "``") + "`")
                db.execSQL("""ALTER TABLE `items` RENAME TO `a07_old_items`""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `items` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `nameKey` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL DEFAULT 0, `deleted` INTEGER NOT NULL DEFAULT 0, `authorId` TEXT NOT NULL DEFAULT '', `quantity` INTEGER NOT NULL DEFAULT 1, `purchaseEvent` TEXT NOT NULL DEFAULT '', `productId` INTEGER NOT NULL DEFAULT 0, `weightGrams` INTEGER, `customProductId` TEXT NOT NULL DEFAULT '', `plannedStoreId` TEXT NOT NULL DEFAULT '', `plannedStoreAt` INTEGER NOT NULL DEFAULT 0, `scopeId` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`scopeId`, `id`))""")
                db.execSQL("""INSERT INTO `items` (`id`,`name`,`nameKey`,`createdAt`,`updatedAt`,`deleted`,`authorId`,`quantity`,`purchaseEvent`,`productId`,`weightGrams`,`customProductId`,`plannedStoreId`,`plannedStoreAt`) SELECT `id`,`name`,`nameKey`,`createdAt`,`updatedAt`,`deleted`,`authorId`,`quantity`,`purchaseEvent`,`productId`,`weightGrams`,`customProductId`,`plannedStoreId`,`plannedStoreAt` FROM `a07_old_items`""")
                db.execSQL("""DROP TABLE `a07_old_items`""")
                db.execSQL("""CREATE UNIQUE INDEX IF NOT EXISTS `index_items_scopeId_nameKey` ON `items` (`scopeId`, `nameKey`)""")
                db.execSQL("""ALTER TABLE `archived_lists` RENAME TO `a07_old_archived_lists`""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `archived_lists` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `completedAt` INTEGER NOT NULL, `itemCount` INTEGER NOT NULL, `items` TEXT NOT NULL, `tripMillis` INTEGER NOT NULL DEFAULT 0, `visits` INTEGER NOT NULL DEFAULT 0, `uid` TEXT NOT NULL DEFAULT '', `buyers` TEXT NOT NULL DEFAULT '', `quantities` TEXT NOT NULL DEFAULT '', `purchaseEvents` TEXT NOT NULL DEFAULT '', `remainingEvents` TEXT NOT NULL DEFAULT '', `scopeId` TEXT NOT NULL DEFAULT '')""")
                db.execSQL("""INSERT INTO `archived_lists` (`id`,`completedAt`,`itemCount`,`items`,`tripMillis`,`visits`,`uid`,`buyers`,`quantities`,`purchaseEvents`,`remainingEvents`) SELECT `id`,`completedAt`,`itemCount`,`items`,`tripMillis`,`visits`,`uid`,`buyers`,`quantities`,`purchaseEvents`,`remainingEvents` FROM `a07_old_archived_lists`""")
                db.execSQL("""DROP TABLE `a07_old_archived_lists`""")
                db.execSQL("""CREATE UNIQUE INDEX IF NOT EXISTS `index_archived_lists_scopeId_uid` ON `archived_lists` (`scopeId`, `uid`)""")
                db.execSQL("""ALTER TABLE `tombstones` RENAME TO `a07_old_tombstones`""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `tombstones` (`kind` INTEGER NOT NULL, `target` TEXT NOT NULL, `deletedAt` INTEGER NOT NULL, `scopeId` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`scopeId`, `kind`, `target`))""")
                db.execSQL("""INSERT INTO `tombstones` (`kind`,`target`,`deletedAt`) SELECT `kind`,`target`,`deletedAt` FROM `a07_old_tombstones`""")
                db.execSQL("""DROP TABLE `a07_old_tombstones`""")
                db.execSQL("""ALTER TABLE `users` RENAME TO `a07_old_users`""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `users` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `scopeId` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`scopeId`, `id`))""")
                db.execSQL("""INSERT INTO `users` (`id`,`name`,`updatedAt`) SELECT `id`,`name`,`updatedAt` FROM `a07_old_users`""")
                db.execSQL("""DROP TABLE `a07_old_users`""")
                db.execSQL("""ALTER TABLE `archive_receipts` RENAME TO `a07_old_archive_receipts`""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `archive_receipts` (`key` TEXT NOT NULL, `archiveUid` TEXT NOT NULL, `storeId` TEXT NOT NULL, `json` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, `scopeId` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`scopeId`, `key`))""")
                db.execSQL("""INSERT INTO `archive_receipts` (`key`,`archiveUid`,`storeId`,`json`,`updatedAt`,`deleted`) SELECT `key`,`archiveUid`,`storeId`,`json`,`updatedAt`,`deleted` FROM `a07_old_archive_receipts`""")
                db.execSQL("""DROP TABLE `a07_old_archive_receipts`""")
                db.execSQL("""CREATE INDEX IF NOT EXISTS `index_archive_receipts_scopeId_archiveUid` ON `archive_receipts` (`scopeId`, `archiveUid`)""")
                db.execSQL("""ALTER TABLE `receipt_links` RENAME TO `a07_old_receipt_links`""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `receipt_links` (`receiptKey` TEXT NOT NULL, `lineIndex` INTEGER NOT NULL, `eventIds` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `scopeId` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`scopeId`, `receiptKey`, `lineIndex`))""")
                db.execSQL("""INSERT INTO `receipt_links` (`receiptKey`,`lineIndex`,`eventIds`,`updatedAt`) SELECT `receiptKey`,`lineIndex`,`eventIds`,`updatedAt` FROM `a07_old_receipt_links`""")
                db.execSQL("""DROP TABLE `a07_old_receipt_links`""")
                db.execSQL("""ALTER TABLE `trip_projection` RENAME TO `a07_old_trip_projection`""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `trip_projection` (`uid` TEXT NOT NULL, `completedAt` INTEGER NOT NULL, `itemCount` INTEGER NOT NULL, `tripMillis` INTEGER NOT NULL, `visits` INTEGER NOT NULL, `scopeId` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`scopeId`, `uid`))""")
                db.execSQL("""INSERT INTO `trip_projection` (`uid`,`completedAt`,`itemCount`,`tripMillis`,`visits`) SELECT `uid`,`completedAt`,`itemCount`,`tripMillis`,`visits` FROM `a07_old_trip_projection`""")
                db.execSQL("""DROP TABLE `a07_old_trip_projection`""")
                db.execSQL("""ALTER TABLE `purchase_projection` RENAME TO `a07_old_purchase_projection`""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `purchase_projection` (`archiveUid` TEXT NOT NULL, `kind` TEXT NOT NULL, `lineIndex` INTEGER NOT NULL, `eventId` TEXT, `legacyProductKey` TEXT, `productUuid` TEXT, `name` TEXT NOT NULL, `buyer` TEXT NOT NULL, `storeId` TEXT NOT NULL, `quantity` INTEGER, `weightGrams` INTEGER, `unitPriceKopecks` INTEGER, `paidKopecks` INTEGER, `boughtAt` INTEGER, `rawEvent` TEXT NOT NULL, `scopeId` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`scopeId`, `archiveUid`, `kind`, `lineIndex`))""")
                db.execSQL("""INSERT INTO `purchase_projection` (`archiveUid`,`kind`,`lineIndex`,`eventId`,`legacyProductKey`,`productUuid`,`name`,`buyer`,`storeId`,`quantity`,`weightGrams`,`unitPriceKopecks`,`paidKopecks`,`boughtAt`,`rawEvent`) SELECT `archiveUid`,`kind`,`lineIndex`,`eventId`,`legacyProductKey`,`productUuid`,`name`,`buyer`,`storeId`,`quantity`,`weightGrams`,`unitPriceKopecks`,`paidKopecks`,`boughtAt`,`rawEvent` FROM `a07_old_purchase_projection`""")
                db.execSQL("""DROP TABLE `a07_old_purchase_projection`""")
                db.execSQL("""CREATE INDEX IF NOT EXISTS `index_purchase_projection_eventId` ON `purchase_projection` (`eventId`)""")
                db.execSQL("""CREATE INDEX IF NOT EXISTS `index_purchase_projection_productUuid` ON `purchase_projection` (`productUuid`)""")
                db.execSQL("""ALTER TABLE `fiscal_line_projection` RENAME TO `a07_old_fiscal_line_projection`""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `fiscal_line_projection` (`receiptKey` TEXT NOT NULL, `lineIndex` INTEGER NOT NULL, `groupedIndex` INTEGER NOT NULL, `name` TEXT NOT NULL, `unit` INTEGER NOT NULL, `quantity` TEXT NOT NULL, `unitPriceKopecks` INTEGER NOT NULL, `sumKopecks` INTEGER NOT NULL, `barcode` TEXT NOT NULL, `scopeId` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`scopeId`, `receiptKey`, `lineIndex`))""")
                db.execSQL("""INSERT INTO `fiscal_line_projection` (`receiptKey`,`lineIndex`,`groupedIndex`,`name`,`unit`,`quantity`,`unitPriceKopecks`,`sumKopecks`,`barcode`) SELECT `receiptKey`,`lineIndex`,`groupedIndex`,`name`,`unit`,`quantity`,`unitPriceKopecks`,`sumKopecks`,`barcode` FROM `a07_old_fiscal_line_projection`""")
                db.execSQL("""DROP TABLE `a07_old_fiscal_line_projection`""")
                db.execSQL("""ALTER TABLE `architecture_projection_issues` RENAME TO `a07_old_architecture_projection_issues`""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `architecture_projection_issues` (`issue` TEXT NOT NULL, `scopeId` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`scopeId`, `issue`))""")
                db.execSQL("""INSERT INTO `architecture_projection_issues` (`issue`) SELECT `issue` FROM `a07_old_architecture_projection_issues`""")
                db.execSQL("""DROP TABLE `a07_old_architecture_projection_issues`""")
                db.execSQL("""ALTER TABLE `architecture_projection_state` RENAME TO `a07_old_architecture_projection_state`""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `architecture_projection_state` (`id` INTEGER NOT NULL, `dirty` INTEGER NOT NULL, `scopeId` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`scopeId`, `id`))""")
                db.execSQL("""INSERT INTO `architecture_projection_state` (`id`,`dirty`) SELECT `id`,`dirty` FROM `a07_old_architecture_projection_state`""")
                db.execSQL("""DROP TABLE `a07_old_architecture_projection_state`""")
                db.execSQL("""ALTER TABLE `list_outbox_changes` RENAME TO `a07_old_list_outbox_changes`""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `list_outbox_changes` (`sequence` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `entityType` TEXT NOT NULL, `entityKey` TEXT NOT NULL, `operation` TEXT NOT NULL, `scopeId` TEXT NOT NULL DEFAULT '')""")
                db.execSQL("""INSERT INTO `list_outbox_changes` (`sequence`,`entityType`,`entityKey`,`operation`) SELECT `sequence`,`entityType`,`entityKey`,`operation` FROM `a07_old_list_outbox_changes`""")
                db.execSQL("""DROP TABLE `a07_old_list_outbox_changes`""")
                db.execSQL("""CREATE INDEX IF NOT EXISTS `index_list_outbox_changes_scopeId_sequence` ON `list_outbox_changes` (`scopeId`, `sequence`)""")
                db.execSQL("""ALTER TABLE `list_outbox_scope` RENAME TO `a07_old_list_outbox_scope`""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `list_outbox_scope` (`id` INTEGER NOT NULL, `accountId` TEXT NOT NULL, `listId` TEXT NOT NULL, `acknowledgedRevision` INTEGER NOT NULL, `acknowledgedSequence` INTEGER NOT NULL, `scopeId` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`scopeId`, `id`))""")
                db.execSQL("""INSERT INTO `list_outbox_scope` (`id`,`accountId`,`listId`,`acknowledgedRevision`,`acknowledgedSequence`) SELECT `id`,`accountId`,`listId`,`acknowledgedRevision`,`acknowledgedSequence` FROM `a07_old_list_outbox_scope`""")
                db.execSQL("""DROP TABLE `a07_old_list_outbox_scope`""")
                db.execSQL("""ALTER TABLE `catalog_references` RENAME TO `a07_old_catalog_references`""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `catalog_references` (`ownerType` TEXT NOT NULL, `ownerKey` TEXT NOT NULL, `role` TEXT NOT NULL, `legacyKey` TEXT, `productUuid` TEXT, `resolvedUuid` TEXT, `status` TEXT NOT NULL, `scopeId` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`scopeId`, `ownerType`, `ownerKey`, `role`), FOREIGN KEY(`productUuid`) REFERENCES `catalog_identity_map`(`productUuid`) ON UPDATE NO ACTION ON DELETE NO ACTION , FOREIGN KEY(`resolvedUuid`) REFERENCES `catalog_identity_map`(`productUuid`) ON UPDATE NO ACTION ON DELETE NO ACTION )""")
                db.execSQL("""INSERT INTO `catalog_references` (`ownerType`,`ownerKey`,`role`,`legacyKey`,`productUuid`,`resolvedUuid`,`status`) SELECT `ownerType`,`ownerKey`,`role`,`legacyKey`,`productUuid`,`resolvedUuid`,`status` FROM `a07_old_catalog_references`""")
                db.execSQL("""DROP TABLE `a07_old_catalog_references`""")
                db.execSQL("""CREATE INDEX IF NOT EXISTS `index_catalog_references_productUuid` ON `catalog_references` (`productUuid`)""")
                db.execSQL("""CREATE INDEX IF NOT EXISTS `index_catalog_references_resolvedUuid` ON `catalog_references` (`resolvedUuid`)""")
                db.execSQL("""CREATE INDEX IF NOT EXISTS `index_catalog_references_legacyKey` ON `catalog_references` (`legacyKey`)""")
                db.execSQL("""ALTER TABLE `history_revisions` RENAME TO `a07_old_history_revisions`""")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `history_revisions` (`sequence` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `entityType` TEXT NOT NULL, `entityKey` TEXT NOT NULL, `operation` TEXT NOT NULL, `archiveUid` TEXT NOT NULL, `storeId` TEXT NOT NULL, `payload` TEXT NOT NULL, `names` TEXT NOT NULL, `buyers` TEXT NOT NULL, `quantities` TEXT NOT NULL, `remaining` TEXT NOT NULL, `itemCount` INTEGER, `tripMillis` INTEGER, `visits` INTEGER, `sourceAt` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, `recordedAt` INTEGER NOT NULL, `fiscalDigest` TEXT, `scopeId` TEXT NOT NULL DEFAULT '')""")
                db.execSQL("""INSERT INTO `history_revisions` (`sequence`,`entityType`,`entityKey`,`operation`,`archiveUid`,`storeId`,`payload`,`names`,`buyers`,`quantities`,`remaining`,`itemCount`,`tripMillis`,`visits`,`sourceAt`,`deleted`,`recordedAt`,`fiscalDigest`) SELECT `sequence`,`entityType`,`entityKey`,`operation`,`archiveUid`,`storeId`,`payload`,`names`,`buyers`,`quantities`,`remaining`,`itemCount`,`tripMillis`,`visits`,`sourceAt`,`deleted`,`recordedAt`,`fiscalDigest` FROM `a07_old_history_revisions`""")
                db.execSQL("""DROP TABLE `a07_old_history_revisions`""")
                db.execSQL("""CREATE INDEX IF NOT EXISTS `index_history_revisions_scopeId_entityType_entityKey_sequence` ON `history_revisions` (`scopeId`, `entityType`, `entityKey`, `sequence`)""")
                val acknowledged = db.query("SELECT COALESCE(MAX(acknowledgedSequence),0) FROM list_outbox_scope").use { cursor ->
                    check(cursor.moveToFirst())
                    cursor.getLong(0)
                }
                val watermarks = sequences + ("list_outbox_changes" to maxOf(acknowledged, sequences["list_outbox_changes"] ?: 0L))
                for ((table, watermark) in watermarks) {
                    db.execSQL("UPDATE sqlite_sequence SET seq=MAX(seq,?) WHERE name=?", arrayOf(watermark, table))
                    db.execSQL("INSERT INTO sqlite_sequence(name,seq) SELECT ?,? WHERE NOT EXISTS(SELECT 1 FROM sqlite_sequence WHERE name=?)",
                        arrayOf(table, watermark, table))
                }
                db.execSQL("UPDATE architecture_projection_state SET dirty=1")
                HistoryRevisionTracking.install(db, backfill = false, scoped = true)
            }
        }

        fun create(context: Context, name: String = "shopping.db"): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, name)
                .addMigrations(
                    MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7,
                    MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26, MIGRATION_26_27, MIGRATION_27_28, MIGRATION_28_29, MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32, MIGRATION_32_33, MIGRATION_33_34, MIGRATION_34_35,
                )
                .addCallback(object : RoomDatabase.Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        super.onCreate(db)
                        HistoryRevisionTracking.install(db, backfill = false, scoped = true)
                    }
                })
                .build()
    }
}
