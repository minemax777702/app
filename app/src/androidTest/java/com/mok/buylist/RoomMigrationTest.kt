package com.mok.buylist

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mok.buylist.data.AppDatabase
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Исторические экспорты Room и явно реконструированные SQLite fixtures. */
@RunWith(AndroidJUnit4::class)
class RoomMigrationTest {
    @Test fun accountCatalogSurvivesReopenAndLateAcknowledgement() = kotlinx.coroutines.runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val account = "account-catalog-test-a"
        val otherAccount = "account-catalog-test-b"
        val names = listOf(account, otherAccount).map {
            com.mok.buylist.data.AccountCatalogStore.databaseName(it)
        }
        names.forEach { context.deleteDatabase(it) }
        try {
            val product = com.mok.buylist.data.CustomProduct("test-product", "Хлеб", "", 100L)
            val snapshot = com.mok.buylist.sync.Snapshot(
                customProducts = listOf(product),
                users = listOf(com.mok.buylist.sync.SyncUser("private-user", "Private name", 100)),
                items = listOf(com.mok.buylist.sync.SyncItem("Private item", 10, 100, false, "private-user")),
            )
            val first = com.mok.buylist.data.AccountCatalogStore(context).capture(account, listOf(snapshot))
            assertEquals(listOf(product), first.snapshot.customProducts)
            assertTrue(first.snapshot.users.isEmpty())
            assertTrue(first.snapshot.items.isEmpty())

            val reopened = com.mok.buylist.data.AccountCatalogStore(context)
            val repeated = reopened.capture(account, emptyList())
            assertEquals(first, repeated)
            val updated = product.copy(name = "Хлеб новый", updatedAt = 200L)
            val second = reopened.capture(account, listOf(snapshot.copy(customProducts = listOf(updated))))
            assertTrue(second.watermark > first.watermark)
            reopened.acknowledge(account, 1, first.watermark)

            val afterAck = com.mok.buylist.data.AccountCatalogStore(context).capture(account, emptyList())
            assertEquals(second, afterAck)
            val database = AppDatabase.create(context, names.first())
            try {
                assertEquals(first.watermark, database.shoppingDao().getListOutboxScope()?.acknowledgedSequence)
                assertEquals(second.watermark, database.shoppingDao().listOutboxWatermark())
            } finally { database.close() }
            val isolated = reopened.capture(otherAccount, emptyList())
            assertEquals(com.mok.buylist.sync.Snapshot(), isolated.snapshot)
        } finally { names.forEach { context.deleteDatabase(it) } }
    }

    @Test fun outboxEnableIsIdempotentAndRepairsMissingTrigger() = kotlinx.coroutines.runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "outbox-trigger-repair-test.db"
        context.deleteDatabase(name)
        val database = AppDatabase.create(context, name)
        try {
            val outbox = com.mok.buylist.data.ListChangeOutbox(database, "test-account", "test-list")
            val dao = database.shoppingDao()
            outbox.enable()
            val initial = checkNotNull(dao.listOutboxWatermark())
            outbox.enable()
            assertEquals(initial, dao.listOutboxWatermark())

            database.openHelper.writableDatabase.execSQL("DROP TRIGGER list_outbox_custom_products_update")
            outbox.enable()
            val repaired = checkNotNull(dao.listOutboxWatermark())
            assertTrue(repaired > initial)
            database.openHelper.writableDatabase.query(
                "SELECT name FROM sqlite_master WHERE type='trigger' AND name='list_outbox_custom_products_update'"
            ).use { assertEquals(1, it.count) }
            outbox.enable()
            assertEquals(repaired, dao.listOutboxWatermark())
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun accountOutletHistoryIsSharedAndSurvivesOfflineReopen() = kotlinx.coroutines.runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val account = "outlet-history-test"
        val name = com.mok.buylist.data.AccountCatalogStore.databaseName(account)
        context.deleteDatabase(name)
        try {
            val old = com.mok.buylist.data.OutletPriceObservation("magnit", "50", "custom:test", 100, 1000, false, "storefront", true)
            val pending = old.copy(observedAt = 200, priceKopecks = 2000, synced = false)
            val database = AppDatabase.create(context, name)
            try {
                val first = database.shoppingDao("first")
                val second = database.shoppingDao("second")
                first.upsertOutletPrices(listOf(old, pending))
                assertEquals(setOf(old, pending), second.getAllOutletPrices().toSet())
                assertEquals(listOf(pending), second.pendingOutletPrices(200))
            } finally { database.close() }
            val reopened = com.mok.buylist.data.AccountCatalogStore(context)
            assertEquals(listOf(pending), reopened.captureOutletPrices(account, emptyList()).pending)
            reopened.confirmOutletPrices(account, listOf(pending))
            assertTrue(reopened.captureOutletPrices(account, emptyList()).pending.isEmpty())
            val stored = AppDatabase.create(context, name)
            try {
                val first = stored.shoppingDao("first")
                val second = stored.shoppingDao("second")
                assertEquals(setOf(old, pending.copy(synced = true)), first.getAllOutletPrices().toSet())
                assertEquals(first.getAllOutletPrices(), second.getAllOutletPrices())
                stored.openHelper.writableDatabase.query("SELECT COUNT(*) FROM outlet_price_observations").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(2, it.getInt(0))
                }
            } finally { stored.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun accountDatabaseScopesPrivateRowsButSharesCatalog() = kotlinx.coroutines.runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "account-scopes-test.db"
        context.deleteDatabase(name)
        val database = AppDatabase.create(context, name)
        try {
            val first = database.shoppingDao("first")
            val second = database.shoppingDao("second")
            val catalog = database.shoppingDao()
            val item = com.mok.buylist.data.ShoppingItem(id = "same", name = "Молоко")
            first.insertItem(item)
            second.insertItem(item.copy(name = "Хлеб"))
            first.upsertCustomProduct(com.mok.buylist.data.CustomProduct("shared", "Общий товар", "", 100))
            assertEquals("Молоко", first.getAllItems().single().name)
            assertEquals("Хлеб", second.getAllItems().single().name)
            assertTrue(catalog.getAllItems().isEmpty())
            assertEquals(first.getCustomProducts(), second.getCustomProducts())
            first.upsertTombstone(com.mok.buylist.data.Tombstone(0, "private", 100))
            first.upsertTombstone(com.mok.buylist.data.Tombstone(5, "shared", 100))
            assertEquals(setOf("private", "shared"), first.getTombstones().map { it.target }.toSet())
            assertEquals(listOf("shared"), second.getTombstones().map { it.target })
            val firstOutbox = com.mok.buylist.data.ListChangeOutbox(database, "account", "first", "first")
            val secondOutbox = com.mok.buylist.data.ListChangeOutbox(database, "account", "second", "second")
            firstOutbox.enable()
            secondOutbox.enable()
            val before = second.listOutboxWatermark()
            first.setQuantity("same", 2, 200, "buyer")
            assertEquals(before, second.listOutboxWatermark())
            assertEquals(2, first.getAllItems().single().quantity)
            assertEquals(1, second.getAllItems().single().quantity)
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun catalogReferencesHaveOneSharedPhysicalRowAndPrivateOwnersStayIsolated() = kotlinx.coroutines.runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "a07-shared-references.db"
        context.deleteDatabase(name)
        val database = AppDatabase.create(context, name)
        try {
            val first = database.shoppingDao("first")
            val second = database.shoppingDao("second")
            val common = com.mok.buylist.data.CatalogReferenceRow(
                "card", "custom:shared", "product", "custom:shared", null, null, "unmapped")
            val privateFirst = common.copy(ownerType = "item", ownerKey = "same", status = "first")
            val privateSecond = privateFirst.copy(status = "second")
            first.upsertCatalogReferences(listOf(common, privateFirst))
            second.upsertCatalogReferences(listOf(common, privateSecond))
            assertEquals(setOf(common, privateFirst), first.getCatalogReferences().toSet())
            assertEquals(setOf(common, privateSecond), second.getCatalogReferences().toSet())
            assertEquals(listOf(common), database.shoppingDao().getCatalogReferences())
            database.openHelper.writableDatabase.query("SELECT COUNT(*) FROM catalog_references").use {
                assertTrue(it.moveToFirst())
                assertEquals(3, it.getInt(0))
            }
            first.deleteCatalogReferences(listOf(privateFirst))
            assertEquals(listOf(common), first.getCatalogReferences())
            assertEquals(setOf(common, privateSecond), second.getCatalogReferences().toSet())
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun v33WorkspaceImportPreservesRawHistoryAndIsIdempotentAcrossLists() = kotlinx.coroutines.runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val firstName = "a07-legacy-first.db"
        val secondName = "a07-legacy-second.db"
        val targetName = "a07-target.db"
        val names = listOf(firstName, secondName, targetName)
        names.forEach { context.deleteDatabase(it) }

        fun fixture(name: String, listId: String, title: String, stamp: Long) {
            val file = context.getDatabasePath(name)
            file.parentFile?.mkdirs()
            SQLiteDatabase.openOrCreateDatabase(file, null).use { sql ->
                createHistoricalSchema(sql, 33)
                sql.execSQL("INSERT INTO items(id,name,nameKey,createdAt,updatedAt,customProductId) VALUES('same-item',?, 'custom:shared',100,100,'shared')",
                    arrayOf(title))
                sql.execSQL("INSERT INTO custom_products(id,name,barcode,updatedAt,deleted) VALUES('shared',?,'',?,0)",
                    arrayOf<Any>(title, stamp))
                sql.execSQL("INSERT INTO archived_lists(id,completedAt,itemCount,items,uid,buyers,quantities,purchaseEvents) VALUES(7,100,1,?,'same-archive','buyer','1','raw-purchase')",
                    arrayOf(title))
                sql.execSQL("INSERT INTO users VALUES('buyer',?,100)", arrayOf(title))
                sql.execSQL("INSERT INTO archive_receipts VALUES('same-receipt','same-archive','store',?,100,0)",
                    arrayOf("original-fiscal-$listId"))
                sql.execSQL("INSERT INTO receipt_links VALUES('same-receipt',0,?,100)", arrayOf("event-$listId"))
                sql.execSQL("INSERT INTO tombstones VALUES(0,?,100)", arrayOf("private-$listId"))
                sql.execSQL("INSERT INTO history_revisions(entityType,entityKey,operation,archiveUid,storeId,payload,names,buyers,quantities,remaining,itemCount,tripMillis,visits,sourceAt,deleted,recordedAt,fiscalDigest) VALUES('receipt','same-receipt','snapshot','same-archive','store',?,'','','','',NULL,NULL,NULL,100,0,101,'digest')",
                    arrayOf("historical-fiscal-$listId"))
                sql.execSQL("INSERT INTO list_outbox_scope VALUES(1,'account',?,3,500)", arrayOf(listId))
                sql.version = 33
            }
        }

        try {
            fixture(firstName, "first", "Молоко", 100)
            fixture(secondName, "second", "Молоко новое", 200)
            val firstSource = context.getDatabasePath(firstName).readBytes()
            val secondSource = context.getDatabasePath(secondName).readBytes()
            val database = AppDatabase.create(context, targetName)
            try {
                com.mok.buylist.data.AccountWorkspaceMigration.importIfNeeded(context, database, "account", "first", firstName, "")
                com.mok.buylist.data.AccountWorkspaceMigration.importIfNeeded(context, database, "account", "second", secondName, "")
                val first = database.shoppingDao("first")
                val second = database.shoppingDao("second")
                val global = database.shoppingDao()
                assertEquals("Молоко", first.getAllItems().single().name)
                assertEquals("Молоко новое", second.getAllItems().single().name)
                assertEquals("original-fiscal-first", first.getReceipts().single().json)
                assertEquals("original-fiscal-second", second.getReceipts().single().json)
                assertEquals("event-first", first.getReceiptLinks().single().eventIds)
                assertEquals("event-second", second.getReceiptLinks().single().eventIds)
                assertTrue(first.getHistoryRevisions("receipt", "same-receipt").any {
                    it.payload == "historical-fiscal-first" && it.fiscalDigest == "digest"
                })
                assertTrue(second.getHistoryRevisions("receipt", "same-receipt").none {
                    it.payload == "historical-fiscal-first"
                })
                assertTrue(global.getAllItems().isEmpty())
                assertTrue(global.getReceipts().isEmpty())
                assertEquals("Молоко новое", global.getCustomProducts().single().name)
                assertEquals(first.getCustomProducts(), second.getCustomProducts())
                assertEquals("private-first", first.getTombstones().single().target)
                assertEquals("private-second", second.getTombstones().single().target)
                val otherArchive = second.getArchives().single()
                first.updateArchived(otherArchive.copy(items = "foreign"))
                assertEquals("Молоко новое", second.getArchives().single().items)
                first.setQuantity("same-item", 3, 300, "buyer")
                com.mok.buylist.data.AccountWorkspaceMigration.importIfNeeded(context, database, "account", "first", firstName, "")
                assertEquals(3, first.getAllItems().single().quantity)
                assertEquals(1, second.getAllItems().single().quantity)
                assertArrayEquals(firstSource, context.getDatabasePath(firstName).readBytes())
                assertArrayEquals(secondSource, context.getDatabasePath(secondName).readBytes())
                val firstOutbox = com.mok.buylist.data.ListChangeOutbox(database, "account", "first", "first")
                val before = second.listOutboxWatermark()
                firstOutbox.acknowledge(4, checkNotNull(first.listOutboxWatermark()))
                assertEquals(before, second.listOutboxWatermark())
                database.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
            } finally { database.close() }
            val reopened = AppDatabase.create(context, targetName)
            try {
                assertEquals(3, reopened.shoppingDao("first").getAllItems().single().quantity)
                assertEquals("original-fiscal-second", reopened.shoppingDao("second").getReceipts().single().json)
                assertEquals(1, reopened.shoppingDao().getCustomProducts().size)
            } finally { reopened.close() }
        } finally { names.forEach { context.deleteDatabase(it) } }
    }

    @Test fun v33OutboxSequenceNeverReusesAcknowledgedWatermark() = kotlinx.coroutines.runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "a07-outbox-watermark.db"
        context.deleteDatabase(name)
        try {
            val file = context.getDatabasePath(name)
            file.parentFile?.mkdirs()
            SQLiteDatabase.openOrCreateDatabase(file, null).use { sql ->
                createHistoricalSchema(sql, 33)
                sql.execSQL("INSERT INTO list_outbox_scope VALUES(1,'account','account-catalog',5,900)")
                sql.execSQL("INSERT INTO list_outbox_changes VALUES(900,'snapshot','bootstrap','upsert')")
                sql.execSQL("DELETE FROM list_outbox_changes")
                sql.version = 33
            }
            val database = AppDatabase.create(context, name)
            try {
                val outbox = com.mok.buylist.data.ListChangeOutbox(database, "account", "account-catalog")
                outbox.enable()
                assertTrue(checkNotNull(database.shoppingDao().listOutboxWatermark()) > 900)
            } finally { database.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun v3ScopedListWriteCannotRemoveSharedCatalogOrOtherList() = kotlinx.coroutines.runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "a07-list-only-write.db"
        context.deleteDatabase(name)
        val database = AppDatabase.create(context, name)
        try {
            val first = database.shoppingDao("first")
            val second = database.shoppingDao("second")
            val global = database.shoppingDao()
            val product = com.mok.buylist.data.CustomProduct("shared", "Общий товар", "", 100)
            global.upsertCustomProduct(product)
            global.upsertTombstone(com.mok.buylist.data.Tombstone(5, "old-card", 100))
            second.insertItem(com.mok.buylist.data.ShoppingItem(id = "other", name = "Чужой список"))
            val repository = com.mok.buylist.data.ShoppingRepository(context, database,
                com.mok.buylist.data.UserProfile(context, "profile-$name"), accountId = "account", scopeId = "first")
            val remote = com.mok.buylist.sync.Snapshot(
                items = listOf(com.mok.buylist.sync.SyncItem("Общий товар", 100, 100, false, "buyer", customProductId = "shared")),
                customProducts = listOf(product.copy(name = "Не относится к списку", updatedAt = 200)),
            )
            repository.applyRemoteList(remote, refreshProjection = false)
            assertEquals("Общий товар", first.getAllItems().single().name)
            assertEquals("Чужой список", second.getAllItems().single().name)
            assertEquals(listOf(product), global.getCustomProducts())
            assertEquals(listOf("old-card"), global.getTombstones().map { it.target })
            val wire = repository.exportListSyncSnapshot()
            assertTrue(wire.customProducts.isEmpty())
            assertTrue(wire.tombs.none { it.kind == com.mok.buylist.sync.TombKind.PRODUCT })
            assertEquals(listOf(product), repository.exportSyncSnapshot().customProducts)
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun v24PreservesCatalogPricesAndArchive() = checkUpgrade(24)
    @Test fun simulatedV25PreservesWeightedFlag() = checkUpgrade(25)
    @Test fun simulatedV26PreservesReceipts() = checkUpgrade(26)
    @Test fun simulatedV27PreservesPlannedStore() = checkUpgrade(27)
    @Test fun simulatedV28PreservesOutletObservations() = checkUpgrade(28)
    @Test fun simulatedV29PreservesIdentityReservationsAndJobs() = checkUpgrade(29)
    @Test fun simulatedV30PreservesOutboxAndInvalidatesReferenceProjection() = checkUpgrade(30)
    @Test fun simulatedV31BackfillsExactHistoricalRows() = checkUpgrade(31)

    @Test fun exportedV32InvalidatesProjectionWithoutRekeyingReservations() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-test-v32-identity.db"
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                createHistoricalSchema(db, 32)
                db.execSQL("INSERT INTO catalog_identity_map VALUES ('lenta:123','68722525-1885-3fb1-a66c-885e754eb23d')")
                db.execSQL("INSERT INTO architecture_projection_state VALUES (1,0)")
                db.execSQL("INSERT INTO catalog_references VALUES ('card','lenta:123','product','lenta:123','68722525-1885-3fb1-a66c-885e754eb23d','68722525-1885-3fb1-a66c-885e754eb23d','mapped')")
                db.version = 32
            }
            val migrated = AppDatabase.create(context, name)
            try {
                val db = migrated.openHelper.writableDatabase
                assertEquals(35, db.version)
                db.query("SELECT dirty FROM architecture_projection_state WHERE id=1").use {
                    assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0))
                }
                db.query("SELECT productUuid FROM catalog_identity_map WHERE legacyKey='lenta:123'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("68722525-1885-3fb1-a66c-885e754eb23d", it.getString(0))
                }
                db.query("SELECT resolvedUuid FROM catalog_references WHERE ownerKey='lenta:123'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("68722525-1885-3fb1-a66c-885e754eb23d", it.getString(0))
                }
                db.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
            } finally { migrated.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun historicalVersionsPreserveListItem() {
        for (version in 1..23) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val name = "migration-test-$version.db"
            context.deleteDatabase(name)
            val file = context.getDatabasePath(name)
            file.parentFile?.mkdirs()
            try {
                SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                    createHistoricalSchema(db, if (version == 13) 12 else version)
                    // v13 is reconstructed from the committed v12 export and migration 12→13.
                    if (version == 13) {
                        db.execSQL("ALTER TABLE items ADD COLUMN productId INTEGER NOT NULL DEFAULT 0")
                    }
                    db.execSQL("INSERT INTO items (id,name,nameKey,createdAt) VALUES ('item-fixture','Молоко','молоко',100)")
                    db.version = version
                }
                val migrated = AppDatabase.create(context, name)
                try {
                    val db = migrated.openHelper.writableDatabase
                    assertEquals("Migration from v$version", 35, db.version)
                    db.query("SELECT name,createdAt FROM items WHERE id='item-fixture'").use {
                        assertTrue("Item from v$version", it.moveToFirst())
                        assertEquals("Молоко", it.getString(0))
                        assertEquals(100L, it.getLong(1))
                    }
                    db.query("PRAGMA integrity_check").use {
                        assertTrue(it.moveToFirst())
                        assertEquals("v$version", "ok", it.getString(0))
                    }
                } finally {
                    migrated.close()
                }
            } catch (failure: Exception) {
                throw AssertionError("Migration from v$version failed", failure)
            } finally {
                context.deleteDatabase(name)
            }
        }
    }

    @Test fun exportedV34PreservesListAndAddsNullableSharedPrice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-test-v34-shared-price.db"
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                createHistoricalSchema(db, 34)
                db.execSQL("INSERT INTO items (id,name,nameKey,createdAt,plannedStoreId,plannedStoreAt,scopeId) VALUES ('price-fixture','Молоко','молоко',100,'store-fixture',101,'list-fixture')")
                db.version = 34
            }
            val migrated = AppDatabase.create(context, name)
            try {
                val db = migrated.openHelper.writableDatabase
                assertEquals(35, db.version)
                db.query("SELECT name,plannedStoreId,plannedStoreAt,scopeId,plannedPriceKopecks,plannedPriceStoreId FROM items WHERE id='price-fixture'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("Молоко", it.getString(0))
                    assertEquals("store-fixture", it.getString(1))
                    assertEquals(101L, it.getLong(2))
                    assertEquals("list-fixture", it.getString(3))
                    assertTrue(it.isNull(4))
                    assertEquals("", it.getString(5))
                }
                db.execSQL("UPDATE items SET plannedPriceKopecks=8499, plannedPriceStoreId='store-fixture' WHERE id='price-fixture'")
                db.query("SELECT plannedPriceKopecks,plannedPriceStoreId FROM items WHERE id='price-fixture'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(8499L, it.getLong(0))
                    assertEquals("store-fixture", it.getString(1))
                }
                db.query("PRAGMA integrity_check").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("ok", it.getString(0))
                }
            } finally { migrated.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun cleanInstallHasCurrentSchema() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-test-clean.db"
        context.deleteDatabase(name)
        try {
            val migrated = AppDatabase.create(context, name)
            try {
                val db = migrated.openHelper.writableDatabase
                assertEquals(35, db.version)
                for (table in listOf("catalog_identity_map", "trip_projection", "purchase_projection", "fiscal_line_projection", "architecture_projection_issues", "normalization_jobs", "list_outbox_changes", "list_outbox_scope", "catalog_references", "history_revisions", "normalization_evidence")) {
                    db.query("SELECT count(*) FROM $table").use {
                        assertTrue(it.moveToFirst())
                        assertEquals(0, it.getInt(0))
                    }
                }
                db.query("SELECT count(*) FROM outlet_price_observations").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(0, it.getInt(0))
                }
                db.query("PRAGMA integrity_check").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("ok", it.getString(0))
                }
            } finally {
                migrated.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private fun checkUpgrade(version: Int) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val name = "migration-test-$version.db"
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                createHistoricalSchema(db, 24)
                db.execSQL("INSERT INTO items (id,name,nameKey,createdAt) VALUES ('item-fixture','Молоко','молоко',100)")
                db.execSQL("INSERT INTO custom_products (id,name,barcode,updatedAt,deleted,estimatedPriceKopecks,isWeighted) VALUES ('custom-fixture','Молоко','4607078115610',100,0,12999,0)")
                db.execSQL("INSERT INTO stores (id,name,nameKey,updatedAt,deleted) VALUES ('store-fixture','Магазин','магазин',100,0)")
                db.execSQL("INSERT INTO store_products (storeId,productKey,priceKopecks,updatedAt,deleted) VALUES ('store-fixture','custom:custom-fixture',12999,100,0)")
                db.execSQL("INSERT INTO custom_product_barcodes (productId,code,updatedAt,deleted) VALUES ('custom-fixture','4607078115627',101,0)")
                db.execSQL("INSERT INTO lenta_products (id,name,image,pack,priceKopecks,priceType,ean,address,storeId,channel,fetchedAt,updatedAt) VALUES (10,'Яблоки','','1 кг',9999,'card','','',50,'locc',100,101)")
                db.execSQL("INSERT INTO archived_lists (id,completedAt,itemCount,items,uid) VALUES (1,100,1,'Молоко','archive-fixture')")
                db.execSQL("INSERT INTO tombstones (kind,target,deletedAt) VALUES (1,'deleted-fixture',102)")
                // v25–27 are reconstructed fixtures, not historical KSP exports.
                if (version >= 25) {
                    db.execSQL("ALTER TABLE lenta_products ADD COLUMN isWeighted INTEGER")
                    db.execSQL("UPDATE lenta_products SET isWeighted=1 WHERE id=10")
                    db.execSQL("INSERT INTO lenta_products (id,name,image,pack,priceKopecks,priceType,ean,address,storeId,channel,fetchedAt,updatedAt,isWeighted) VALUES (11,'Unknown unit','','',200,'card','','',50,'locc',100,101,NULL), (12,'Wrong outlet','','',300,'card','','',0,'locc',100,101,0), (13,'Wrong channel','','',400,'card','','',50,'delivery',100,101,0), (14,'Unknown time','','',500,'card','','',50,'locc',0,101,0), (15,'Invalid price','','',-1,'card','','',50,'locc',100,101,0)")
                }
                if (version >= 26) {
                    db.execSQL("CREATE TABLE archive_receipts (`key` TEXT NOT NULL PRIMARY KEY, archiveUid TEXT NOT NULL, storeId TEXT NOT NULL, json TEXT NOT NULL, updatedAt INTEGER NOT NULL, deleted INTEGER NOT NULL)")
                    db.execSQL("CREATE INDEX index_archive_receipts_archiveUid ON archive_receipts (archiveUid)")
                    db.execSQL("CREATE TABLE receipt_links (receiptKey TEXT NOT NULL, lineIndex INTEGER NOT NULL, eventIds TEXT NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(receiptKey, lineIndex))")
                    db.execSQL("INSERT INTO archive_receipts VALUES ('receipt-fixture','archive-fixture','store-fixture','{}',103,0)")
                    db.execSQL("INSERT INTO receipt_links VALUES ('receipt-fixture',0,'event-fixture',104)")
                }
                if (version >= 27) {
                    db.execSQL("ALTER TABLE items ADD COLUMN plannedStoreId TEXT NOT NULL DEFAULT ''")
                    db.execSQL("ALTER TABLE items ADD COLUMN plannedStoreAt INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("UPDATE items SET plannedStoreId='store-fixture',plannedStoreAt=105")
                }
                // v28 reconstructed from v27 and migration 27→28, not a KSP export.
                if (version >= 28) {
                    db.execSQL("CREATE TABLE outlet_price_observations (provider TEXT NOT NULL, outletId TEXT NOT NULL, productKey TEXT NOT NULL, observedAt INTEGER NOT NULL, priceKopecks INTEGER NOT NULL, weighted INTEGER NOT NULL, priceType TEXT NOT NULL, synced INTEGER NOT NULL, PRIMARY KEY(provider,outletId,productKey,observedAt))")
                    db.execSQL("CREATE INDEX index_outlet_price_observations_synced ON outlet_price_observations (synced)")
                    db.execSQL("CREATE INDEX index_outlet_price_observations_provider_outletId_productKey ON outlet_price_observations (provider,outletId,productKey)")
                    db.execSQL("INSERT INTO outlet_price_observations VALUES ('lenta','50','lenta:10',100,9999,1,'card',0)")
                }
                // v29 reconstructed from v28 and migration 28→29, not an authentic export.
                if (version >= 29) {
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
                    db.execSQL("INSERT INTO catalog_identity_map VALUES ('lenta:123','68722525-1885-3fb1-a66c-885e754eb23d')")
                    db.execSQL("INSERT INTO normalization_jobs VALUES ('fixture',1,61000,1000)")
                }
                // v30 reconstructed from v29; preserve an actual pending outbox row.
                if (version >= 30) {
                    db.execSQL("CREATE TABLE list_outbox_changes (sequence INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, entityType TEXT NOT NULL, entityKey TEXT NOT NULL, operation TEXT NOT NULL)")
                    db.execSQL("CREATE TABLE list_outbox_scope (id INTEGER NOT NULL PRIMARY KEY, accountId TEXT NOT NULL, listId TEXT NOT NULL, acknowledgedRevision INTEGER NOT NULL, acknowledgedSequence INTEGER NOT NULL)")
                    db.execSQL("INSERT INTO list_outbox_changes VALUES (5,'items','item-fixture','upsert')")
                    db.execSQL("INSERT INTO list_outbox_scope VALUES (1,'account-fixture','list-fixture',2,4)")
                    db.execSQL("INSERT INTO architecture_projection_state VALUES (1,0)")
                }
                // v31 reconstructed from v30 and migration 30→31.
                if (version >= 31) {
                    db.execSQL("CREATE TABLE catalog_references (ownerType TEXT NOT NULL, ownerKey TEXT NOT NULL, role TEXT NOT NULL, legacyKey TEXT, productUuid TEXT, resolvedUuid TEXT, status TEXT NOT NULL, PRIMARY KEY(ownerType,ownerKey,role), FOREIGN KEY(productUuid) REFERENCES catalog_identity_map(productUuid) ON UPDATE NO ACTION ON DELETE NO ACTION, FOREIGN KEY(resolvedUuid) REFERENCES catalog_identity_map(productUuid) ON UPDATE NO ACTION ON DELETE NO ACTION)")
                    db.execSQL("CREATE INDEX index_catalog_references_productUuid ON catalog_references(productUuid)")
                    db.execSQL("CREATE INDEX index_catalog_references_resolvedUuid ON catalog_references(resolvedUuid)")
                    db.execSQL("CREATE INDEX index_catalog_references_legacyKey ON catalog_references(legacyKey)")
                }
                db.version = version
            }
            val migrated = AppDatabase.create(context, name)
            try {
                val db = migrated.openHelper.writableDatabase
                assertEquals(35, db.version)
                db.query("SELECT plannedStoreId,plannedStoreAt FROM items WHERE id='item-fixture'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(if (version >= 27) "store-fixture" else "", it.getString(0))
                    assertEquals(if (version >= 27) 105L else 0L, it.getLong(1))
                }
                db.query("SELECT name,estimatedPriceKopecks FROM custom_products WHERE id='custom-fixture'").use {
                    assertTrue(it.moveToFirst()); assertEquals("Молоко", it.getString(0)); assertEquals(12999L, it.getLong(1))
                }
                db.query("SELECT priceKopecks FROM store_products WHERE storeId='store-fixture' AND productKey='custom:custom-fixture'").use {
                    assertTrue(it.moveToFirst()); assertEquals(12999L, it.getLong(0))
                }
                db.query("SELECT code FROM custom_product_barcodes WHERE productId='custom-fixture'").use {
                    assertTrue(it.moveToFirst()); assertEquals("4607078115627", it.getString(0))
                }
                db.query("SELECT isWeighted FROM lenta_products WHERE id=10").use {
                    assertTrue(it.moveToFirst())
                    if (version >= 25) assertEquals(1, it.getInt(0)) else assertTrue(it.isNull(0))
                }
                db.query("SELECT items FROM archived_lists WHERE uid='archive-fixture'").use {
                    assertTrue(it.moveToFirst()); assertEquals("Молоко", it.getString(0))
                }
                for (table in listOf("archive_receipts", "receipt_links")) {
                    db.query("SELECT count(*) FROM " + table).use {
                        assertTrue(it.moveToFirst())
                        assertEquals(if (version >= 26) 1 else 0, it.getInt(0))
                    }
                }
                if (version >= 26) {
                    db.query("SELECT archiveUid,storeId,json,updatedAt,deleted FROM archive_receipts WHERE key='receipt-fixture'").use {
                        assertTrue(it.moveToFirst())
                        assertEquals("archive-fixture", it.getString(0))
                        assertEquals("store-fixture", it.getString(1))
                        assertEquals("{}", it.getString(2))
                        assertEquals(103L, it.getLong(3))
                        assertEquals(0, it.getInt(4))
                    }
                    db.query("SELECT eventIds,updatedAt FROM receipt_links WHERE receiptKey='receipt-fixture' AND lineIndex=0").use {
                        assertTrue(it.moveToFirst())
                        assertEquals("event-fixture", it.getString(0))
                        assertEquals(104L, it.getLong(1))
                    }
                }
                db.query("SELECT deletedAt FROM tombstones WHERE kind=1 AND target='deleted-fixture'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(102L, it.getLong(0))
                }
                db.query("SELECT provider,outletId,productKey,observedAt,priceKopecks,weighted,priceType,synced FROM outlet_price_observations").use {
                    assertEquals(if (version >= 25) 1 else 0, it.count)
                    if (version >= 25) {
                        assertTrue(it.moveToFirst())
                        assertEquals("lenta", it.getString(0))
                        assertEquals("50", it.getString(1))
                        assertEquals("lenta:10", it.getString(2))
                        assertEquals(100L, it.getLong(3))
                        assertEquals(9999L, it.getLong(4))
                        assertEquals(1, it.getInt(5))
                        assertEquals("card", it.getString(6))
                        assertEquals(0, it.getInt(7))
                    }
                }
                db.query("SELECT count(*) FROM list_outbox_changes").use {
                    assertTrue(it.moveToFirst()); assertEquals(if (version >= 30) 1 else 0, it.getInt(0))
                }
                db.query("SELECT count(*) FROM list_outbox_scope").use {
                    assertTrue(it.moveToFirst()); assertEquals(if (version >= 30) 1 else 0, it.getInt(0))
                }
                db.query("SELECT count(*) FROM catalog_references").use {
                    assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
                }
                db.query("SELECT count(*) FROM history_revisions WHERE operation='baseline'").use {
                    assertTrue(it.moveToFirst()); assertEquals(if (version >= 26) 3 else 1, it.getInt(0))
                }
                if (version >= 26) {
                    db.query("SELECT payload FROM history_revisions WHERE entityType='receipt' AND entityKey='receipt-fixture'").use {
                        assertTrue(it.moveToFirst()); assertEquals("{}", it.getString(0))
                    }
                }
                if (version >= 30) {
                    db.query("SELECT dirty FROM architecture_projection_state WHERE id=1").use {
                        assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0))
                    }
                    db.query("SELECT sequence,entityKey FROM list_outbox_changes").use {
                        assertTrue(it.moveToFirst()); assertEquals(5L, it.getLong(0))
                        assertEquals("item-fixture", it.getString(1))
                    }
                }
                if (version >= 29) {
                    db.query("SELECT productUuid FROM catalog_identity_map WHERE legacyKey='lenta:123'").use {
                        assertTrue(it.moveToFirst())
                        assertEquals("68722525-1885-3fb1-a66c-885e754eb23d", it.getString(0))
                    }
                    db.query("SELECT nextAt FROM normalization_jobs WHERE jobKey='fixture'").use {
                        assertTrue(it.moveToFirst()); assertEquals(61000L, it.getLong(0))
                    }
                }
                db.query("SELECT count(*) FROM lenta_products").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(if (version >= 25) 6 else 1, it.getInt(0))
                }
                db.query("PRAGMA integrity_check").use {
                    assertTrue(it.moveToFirst()); assertEquals("ok", it.getString(0))
                }
            } finally { migrated.close() }
        } finally { context.deleteDatabase(name) }
    }

    private fun createHistoricalSchema(db: SQLiteDatabase, version: Int) {
        val schema = InstrumentationRegistry.getInstrumentation().context.assets
            .open("com.mok.buylist.data.AppDatabase/$version.json").bufferedReader().use {
                JSONObject(it.readText()).getJSONObject("database")
            }
        assertEquals(version, schema.getInt("version"))
        val entities = schema.getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val table = entity.getString("tableName")
            val placeholder = "\$" + "{TABLE_NAME}"
            db.execSQL(entity.getString("createSql").replace(placeholder, table))
            // Room omits the indices property for tables without secondary indices.
            val indices = entity.optJSONArray("indices")
            if (indices != null) {
                for (j in 0 until indices.length()) {
                    db.execSQL(indices.getJSONObject(j).getString("createSql").replace(placeholder, table))
                }
            }
        }
        val setup = schema.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
    }
}
