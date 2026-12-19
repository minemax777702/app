package com.mok.buylist

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mok.buylist.data.AppDatabase
import com.mok.buylist.data.ShoppingRepository
import com.mok.buylist.data.UserProfile
import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.SyncMerge
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Два «телефона» — два репозитория на двух отдельных временных базах Room. Обмен идёт теми же снимками,
 * что передаются по QR: проверяем запись в БД, надгробия и сходимость списков, а не только чистое слияние.
 */
@RunWith(AndroidJUnit4::class)
class SyncRepositoryTest {
    private lateinit var context: Context
    private lateinit var dbA: AppDatabase
    private lateinit var dbB: AppDatabase
    private lateinit var profileA: UserProfile
    private lateinit var profileB: UserProfile
    private lateinit var a: ShoppingRepository
    private lateinit var b: ShoppingRepository

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        context.getSharedPreferences("test-profile-a", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("test-profile-b", Context.MODE_PRIVATE).edit().clear().commit()
        context.deleteDatabase("sync-repository-test-a.db")
        context.deleteDatabase("sync-repository-test-b.db")
        // Используем production-фабрику: она устанавливает триггеры истории и миграции.
        dbA = AppDatabase.create(context, "sync-repository-test-a.db")
        dbB = AppDatabase.create(context, "sync-repository-test-b.db")
        profileA = UserProfile(context, "test-profile-a")
        profileB = UserProfile(context, "test-profile-b")
        a = ShoppingRepository(context, dbA, profileA)
        b = ShoppingRepository(context, dbB, profileB)
        runBlocking {
            a.saveProfile("Аня")
            b.saveProfile("Борис")
        }
    }

    @After
    fun tearDown() {
        dbA.close()
        dbB.close()
        context.deleteDatabase("sync-repository-test-a.db")
        context.deleteDatabase("sync-repository-test-b.db")
        context.getSharedPreferences("test-profile-a", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("test-profile-b", Context.MODE_PRIVATE).edit().clear().commit()
    }

    /** Один обмен: каждый телефон применяет то, что вторая сторона показала до обмена. */
    private suspend fun sync() {
        val fromA = a.exportSnapshot()
        val fromB = b.exportSnapshot()
        a.applyRemote(fromB)
        b.applyRemote(fromA)
    }

    private suspend fun ShoppingRepository.addFixture(name: String) = addProduct(
        com.mok.buylist.data.LentaProduct(name.hashCode().toLong() and 0x7fffffff, name, "", "", "", "", "", "")
    )

    private fun tick() = Thread.sleep(5)

    @Test
    fun catalogSnapshotTracksCommitsAndRollbacks() = runBlocking {
        val dao = dbA.shoppingDao()
        val cache = com.mok.buylist.data.CatalogReadCache(dbA, dao)
        val before = cache.read()
        assertTrue(before === cache.read())
        val product = com.mok.buylist.data.CustomProduct("one", "Хлеб", updatedAt = 10L)
        val failed = runCatching {
            dbA.withTransaction {
                dao.upsertCustomProduct(product)
                assertEquals("Хлеб", cache.read().custom.single().name)
                error("Откат тестовой записи")
            }
        }
        assertEquals("Откат тестовой записи", failed.exceptionOrNull()?.message)
        assertTrue(cache.read().custom.isEmpty())
        dao.upsertCustomProduct(product.copy(name = "Молоко"))
        val after = cache.read()
        assertEquals("Молоко", after.custom.single().name)
        dao.insertItem(com.mok.buylist.data.ShoppingItem(name = "Молоко"))
        assertTrue(after === cache.read())
    }

    @Test
    fun repeatBatchRetainsStoreWeightAndPriceAcrossPhones() = runBlocking {
        val dao = dbA.shoppingDao()
        val shop = java.util.UUID.randomUUID().toString()
        dao.upsertStore(com.mok.buylist.data.ShoppingStore(shop, "Рынок", updatedAt = 10L))
        val goods = (1..50).map {
            com.mok.buylist.data.CustomProduct(java.util.UUID.randomUUID().toString(),
                "Товар $it", updatedAt = 10L, isWeighted = it == 1)
        }
        val events = goods.mapIndexed { i, product ->
            dao.upsertCustomProduct(product)
            val key = "custom:${product.id}"
            dao.upsertStoreProduct(com.mok.buylist.data.StoreProduct(shop, key, 1000L + i, 10L))
            val item = com.mok.buylist.data.ShoppingItem(name = product.name, nameKey = key,
                customProductId = product.id, quantity = if (i == 0) 1 else 2,
                weightGrams = if (i == 0) 350 else null)
            com.mok.buylist.data.purchaseEvent(item, null, 20L, profileA.id, 500L, storeId = shop)
        }
        val names = goods.map { it.name }
        val counts = List(names.size) { 2 }
        val start = System.nanoTime()
        val result = a.repeatItems(names, counts, events, refreshShoppingWidget = false)
        android.util.Log.i("BuyListTiming", "repeat50 ${(System.nanoTime() - start) / 1_000_000L}ms")
        assertEquals(50, result.added)
        assertEquals(50, a.repeatItems(names, counts, events, refreshShoppingWidget = false).skipped)
        sync()
        val rows = b.getItems().associateBy { it.customProductId }
        assertEquals(50, rows.size)
        goods.forEachIndexed { i, product ->
            val item = rows.getValue(product.id)
            assertEquals(shop, item.plannedStoreId)
            assertEquals(shop, item.plannedPriceStoreId)
            assertEquals(1000L + i, item.plannedPriceKopecks)
            assertEquals(if (i == 0) 1 else 2, item.quantity)
            assertEquals(if (i == 0) 350 else null, item.weightGrams)
        }
    }

    private suspend fun state(repo: ShoppingRepository): Snapshot = SyncMerge.merge(repo.exportSnapshot(), Snapshot())

    private suspend fun itemsOf(repo: ShoppingRepository) =
        repo.exportSnapshot().items.map { it.name to it.bought }.sortedBy { it.first }

    private suspend fun itemId(repo: ShoppingRepository, name: String) = repo.getItems().first { it.name == name }.id

    @Test
    fun weightSurvivesExchangeAndArchive() = runBlocking {
        val product = com.mok.buylist.data.LentaProduct(903, "Картофель", "", "", "30", "card", "", "")
        a.addProduct(product)
        val id = a.getItems().single().id
        a.setWeight(id, 2540)
        sync()
        assertEquals(2540, b.getItems().single().weightGrams)
        a.buy(id)
        val saved = a.exportSnapshot().items.single().purchaseEvent
        assertEquals(2540, com.mok.buylist.data.decodePurchaseEvent(saved)!!.weightGrams)
        a.finishTrip()
        assertEquals(2540, com.mok.buylist.data.decodePurchaseEvent(a.exportSnapshot().archives.single().purchaseEvents.single())!!.weightGrams)
    }

    @Test
    fun magnitImportRestoresSelectedStoreAndSyncsPriceWithoutBarcode() = runBlocking {
        val shops = a.observeStores().first()
        assertTrue(dbA.shoppingDao().getStores().isEmpty())
        for (name in listOf("Лента", "Магнит", "Пятёрочка", "Чижик", "Перекрёсток")) {
            assertEquals(1, shops.count { it.name == name && !it.deleted })
        }
        val magnet = shops.single { it.name == "Магнит" }
        assertEquals(null, a.deleteStore(magnet.id))
        assertTrue(a.observeStores().first().single { it.id == magnet.id }.deleted)
        val remote = com.mok.buylist.data.MagnitProduct(
            "1000334343", "Колбаса 350 г", 13999L, 22999L, false, "", 8,
            outletId = "992105", observedAt = 100L)
        val saved = a.saveMagnitProduct(remote)!!
        assertEquals(magnet.id, saved.storeId)
        val product = saved.custom!!
        assertEquals("", product.barcode)
        assertTrue(a.addCustomToList(product, plannedStoreId = saved.storeId))
        assertTrue(a.containsActiveProduct(saved.key))
        assertTrue(!a.addCustomToList(product, plannedStoreId = saved.storeId))
        val repeated = a.saveMagnitProduct(remote.copy(priceKopecks = 11999L, observedAt = 200L))!!
        assertEquals(saved.key, repeated.key)
        assertEquals(11999L, a.outletPrices("magnit", "992105").single().priceKopecks)
        assertEquals(null, a.latestStorePrice(saved.key, com.mok.buylist.data.lentaStoreId()))
        assertTrue(a.outletPrices("magnit", "992106").isEmpty())
        val incompatible = runCatching { a.saveMagnitProduct(remote.copy(isWeighted = true, observedAt = 300L)) }
        assertTrue(incompatible.isFailure)
        assertEquals(11999L, a.outletPrices("magnit", "992105").single().priceKopecks)
        // List snapshots carry identity and membership, not public outlet prices.
        sync()
        assertEquals(magnet.id, b.getItems().single().plannedStoreId)
        assertTrue(b.outletPrices("magnit", "992105").isEmpty())
        // Simulate the independent catalog outlet feed with a server-confirmed value.
        val localOffer = a.outletPrices("magnit", "992105").single()
        val serverOffer = localOffer.copy(priceKopecks = 11899L, synced = true)
        a.applyOutletPrices(listOf(serverOffer), listOf(serverOffer), "")
        b.applyOutletPrices(emptyList(), listOf(serverOffer), "")
        assertEquals(11899L, a.outletPrices("magnit", "992105").single().priceKopecks)
        assertEquals(11899L, b.outletPrices("magnit", "992105").single().priceKopecks)
        assertEquals(1, b.observeCustomProducts().first().count { !it.deleted && it.id == product.id })
        assertTrue(!b.observeStores().first().single { it.id == magnet.id }.deleted)
    }

    @Test
    fun standardDirectoryPrefersExistingStoreAndKeepsLinkedPrice() = runBlocking {
        val name = "Магнит"
        val id = java.util.UUID.randomUUID().toString()
        val stable = com.mok.buylist.data.stableStoreId(name)
        val product = com.mok.buylist.data.CustomProduct(java.util.UUID.randomUUID().toString(),
            "Тестовый хлеб", updatedAt = 10L)
        val dao = dbA.shoppingDao()
        dao.upsertCustomProduct(product)
        dao.upsertStore(com.mok.buylist.data.ShoppingStore(id, name, updatedAt = 10L))
        dao.upsertStore(com.mok.buylist.data.ShoppingStore(stable, name, updatedAt = 20L))
        dao.upsertStoreProduct(com.mok.buylist.data.StoreProduct(id,
            com.mok.buylist.data.customKey(product.id), 9900L, 10L))
        assertEquals(id, a.observeStores().first().single { !it.deleted && it.name == name }.id)
        val saved = a.saveMagnitProduct(com.mok.buylist.data.MagnitProduct(
            "1000334343", "Колбаса 350 г", 13999L, null, false, "", 8,
            outletId = "992105", observedAt = 100L))!!
        assertEquals(id, saved.storeId)
        assertTrue(a.addCustomToList(saved.custom!!, plannedStoreId = saved.storeId))
        assertEquals(13999L, a.outletPrices("magnit", "992105").single().priceKopecks)
        assertEquals(null, dao.getStoreProducts().single { it.storeId == id && it.productKey == saved.key }.priceKopecks)
        assertEquals(9900L, a.latestStorePrice(com.mok.buylist.data.customKey(product.id), id))
        assertTrue(dao.getStores().any { it.id == stable })
    }

    @Test
    fun plannedShopSyncAndArchiveCorrectionDoNotRestoreDeletedShop() = runBlocking {
        val firstShop = a.createStore("Магнит")!!
        val secondShop = a.createStore("Пятёрочка")!!
        val product = com.mok.buylist.data.LentaProduct(903, "Молоко", "", "", "", "", "", "")
        assertTrue(a.addProduct(product, plannedStoreId = firstShop.id))
        sync()
        val other = b.getItems().single()
        assertEquals(firstShop.id, other.plannedStoreId)
        assertTrue(other.plannedStoreAt > 0)
        assertTrue(b.buy(other.id, 7900L, storeName = secondShop.name))
        val bought = com.mok.buylist.data.decodePurchaseEvent(b.exportSnapshot().items.single().purchaseEvent)!!
        assertEquals(secondShop.id, bought.storeId)
        assertEquals(7900L, bought.unitPrice)
        assertEquals(903L, bought.productId)
        b.finishTrip()
        val archive = b.observeArchive().first().single()
        assertEquals(null, b.deleteStore(secondShop.id))
        assertTrue(b.editArchivePurchase(archive, bought.id, bought.name, "", secondShop.name, 7900L, 1, null) != null)
        assertEquals(null, b.editArchivePurchase(archive, bought.id, bought.name, "", firstShop.name, 8900L, 1, null))
        val amended = com.mok.buylist.data.decodePurchaseEvent(b.observeArchive().first().single().events.single())!!
        assertEquals(firstShop.id, amended.storeId)
        assertEquals(8900L, amended.unitPrice)
        assertTrue(b.observeStores().first().single { it.id == secondShop.id }.deleted)
    }

    @Test
    fun scannedPurchaseIsImpulsiveOnlyWhenProductIsNotInList() = runBlocking {
        val planned = com.mok.buylist.data.LentaProduct(901, "Хлеб", "", "", "", "", "", "")
        val extra = planned.copy(id = 902, name = "Сыр")
        a.addProduct(planned)
        val first = a.buyScanned(planned)!!
        val second = a.buyScanned(extra)!!
        assertTrue(!first.impulsive)
        assertTrue(second.impulsive)
        val purchases = a.exportSnapshot().items.associateBy { it.productId }
        assertTrue(!com.mok.buylist.data.decodePurchaseEvent(purchases.getValue(901).purchaseEvent)!!.impulsive)
        assertTrue(com.mok.buylist.data.decodePurchaseEvent(purchases.getValue(902).purchaseEvent)!!.impulsive)
        a.restore(first.item)
        a.restore(second.item)
        assertEquals(listOf(901L), a.getItems().map { it.productId })
        assertTrue(a.exportSnapshot().items.none { it.productId == 902L })
    }

    @Test
    fun sameNameWithDifferentIdsSurvivesExchange() = runBlocking {
        val first = com.mok.buylist.data.LentaProduct(101, "Молоко", "", "", "", "", "", "")
        val second = first.copy(id = 102)
        assertTrue(a.addProduct(first))
        assertTrue(a.addProduct(second))
        assertTrue(!a.addProduct(first))
        sync()
        assertEquals(setOf(101L, 102L), b.exportSnapshot().items.map { it.productId }.toSet())
    }

    @Test
    fun purchaseEventSurvivesExchangeArchiveAndUndoClearsIt() = runBlocking {
        a.addFixture("Тестовый товар"); a.addFixture("Другая позиция")
        val original = a.getItems().first { it.name == "Тестовый товар" }
        a.buy(original.id)
        val firstEvent = a.exportSnapshot().items.first { it.name == original.name }.purchaseEvent
        assertTrue(firstEvent.isNotBlank())
        sync()
        assertEquals(firstEvent, b.exportSnapshot().items.first { it.name == original.name }.purchaseEvent)
        a.restore(original)
        assertEquals("", a.exportSnapshot().items.first { it.name == original.name }.purchaseEvent)
        a.buy(original.id)
        val secondEvent = a.exportSnapshot().items.first { it.name == original.name }.purchaseEvent
        assertTrue(secondEvent.isNotBlank() && secondEvent != firstEvent)
        a.finishTrip()
        assertEquals(secondEvent, a.exportSnapshot().archives.single().purchaseEvents.single())
        sync()
        assertEquals(secondEvent, b.exportSnapshot().archives.single().purchaseEvents.single())
    }

    @Test
    fun finishPartialTripArchivesBoughtAndKeepsRemainingAcrossSync() = runBlocking {
        a.addFixture("Молоко"); tick()
        a.addFixture("Хлеб"); tick()
        sync()
        a.buy(itemId(a, "Молоко")); tick()
        a.finishTrip()
        assertEquals(listOf("Хлеб" to false), itemsOf(a))
        assertEquals(listOf("Молоко"), a.observeArchive().first().single().names)
        val remainingSnapshot = a.observeArchive().first().single().remainingEvents
        assertTrue(remainingSnapshot.startsWith("v1|") && remainingSnapshot.length > 3)
        sync()
        assertEquals(listOf("Хлеб" to false), itemsOf(b))
        assertEquals(listOf("Молоко"), b.observeArchive().first().single().names)
        assertEquals(remainingSnapshot, b.observeArchive().first().single().remainingEvents)
        a.finishTrip()
        assertEquals(1, a.observeArchive().first().size)
        a.buy(itemId(a, "Хлеб"))
        a.finishTripIfDone()
        assertEquals(2, a.observeArchive().first().size)
    }

    @Test
    fun listAndPurchasesReachTheOtherPhone() = runBlocking {
        a.addFixture("Молоко"); tick()
        a.addFixture("Хлеб"); tick()
        a.addFixture("Яйца"); tick()
        a.buy(itemId(a, "Яйца"))
        sync()
        assertEquals(listOf("Молоко" to false, "Хлеб" to false, "Яйца" to true), itemsOf(b))
        assertEquals(itemsOf(a), itemsOf(b))
        // Кто что купил: автор последнего действия виден на втором телефоне.
        val eggs = b.exportSnapshot().items.first { it.name == "Яйца" }
        assertEquals(profileA.id, eggs.author)
    }

    @Test
    fun removedItemDoesNotComeBackAndBothFinishSameTripOnce() = runBlocking {
        a.addFixture("Молоко"); tick()
        a.addFixture("Хлеб"); tick()
        a.addFixture("Сыр"); tick()
        sync()
        // Без связи: Борис убирает сыр и покупает хлеб, Аня покупает молоко.
        b.remove(itemId(b, "Сыр")); tick()
        b.buy(itemId(b, "Хлеб")); tick()
        a.buy(itemId(a, "Молоко")); tick()
        sync()
        // Сыр удалён у обоих (иначе он воскрес бы), всё остальное куплено — список ушёл в архив один раз.
        assertTrue(a.getItems().isEmpty())
        assertTrue(b.getItems().isEmpty())
        assertEquals(1, a.observeArchive().first().size)
        assertEquals(1, b.observeArchive().first().size)
        sync()
        sync()
        assertEquals(1, a.observeArchive().first().size)
        assertEquals(1, b.observeArchive().first().size)
        val archive = a.observeArchive().first().single()
        assertEquals(listOf("Хлеб", "Молоко").sorted(), archive.names.sorted())
        // Покупатели в архиве: кто что купил.
        val buyers = archive.names.zip(archive.buyerIds).toMap()
        assertEquals(profileB.id, buyers["Хлеб"])
        assertEquals(profileA.id, buyers["Молоко"])
        assertEquals(state(a), state(b))
    }

    @Test
    fun archiveDeletionPropagates() = runBlocking {
        a.addFixture("Молоко"); tick()
        a.buy(itemId(a, "Молоко")); tick()
        a.finishTripIfDone()
        sync()
        val onA = a.observeArchive().first().single()
        val onB = b.observeArchive().first().single()
        assertEquals(onA.uid, onB.uid)

        tick()
        b.deleteArchived(b.observeArchive().first().single().id)
        sync()
        assertTrue(a.observeArchive().first().isEmpty())
        assertEquals(state(a), state(b))
    }

    @Test
    fun repeatingLegacyArchiveRestoresOwnProductAndQuantity() = runBlocking {
        val result = a.repeatItems(listOf("Свой корм"), listOf(3), listOf(""))
        assertEquals(1, result.added)
        assertEquals(0, result.skipped)
        val restored = a.getItems().single()
        assertEquals("Свой корм", restored.name)
        assertEquals(3, restored.quantity)
        assertTrue(restored.customProductId.isNotBlank())
        val repeated = a.repeatItems(listOf("Свой корм"), listOf(3), listOf(""))
        assertEquals(0, repeated.added)
        assertEquals(1, repeated.skipped)
    }

    @Test
    fun receiptImportRollsBackPreparedCatalogOnInvalidSelection() = runBlocking {
        val receipt = com.mok.buylist.data.ReceiptDocument(
            "123", "456", "789", "2026-12-01T10:00:00", "Магнит", 13999L,
            listOf(com.mok.buylist.data.ReceiptLine("Колбаса 350 г", 0,
                java.math.BigDecimal.ONE, 13999L, 13999L))
        )
        val dao = dbA.shoppingDao()
        val beforeProducts = dao.getCustomProducts()
        val beforeLinks = dao.getStoreProducts()
        val beforeStores = dao.getStores()
        val beforeArchives = dao.getArchives()
        val beforeReceipts = dao.getReceipts()
        val beforeReceiptLinks = dao.getReceiptLinks()
        val beforePrices = a.outletPrices("magnit", "992105")
        var saved = false
        val failure = runCatching {
            a.createArchiveFromReceipt(receipt, "Магнит", emptyMap(), persistSelectedProducts = {
                val remote = com.mok.buylist.data.MagnitProduct(
                    "1000334343", "Колбаса 350 г", 13999L, null, false, "", 8,
                    outletId = "992105", observedAt = 100L)
                checkNotNull(a.saveMagnitProduct(remote))
                saved = true
                mapOf(0 to "custom:missing")
            })
        }
        assertTrue("Prepared catalog write must have been reached", saved)
        assertTrue(failure.isFailure)
        assertEquals(beforeProducts, dao.getCustomProducts())
        assertEquals(beforeLinks, dao.getStoreProducts())
        assertEquals(beforeStores, dao.getStores())
        assertEquals(beforeArchives, dao.getArchives())
        assertEquals(beforeReceipts, dao.getReceipts())
        assertEquals(beforeReceiptLinks, dao.getReceiptLinks())
        assertEquals(beforePrices, a.outletPrices("magnit", "992105"))
    }

    @Test
    fun syncUndoPointDoesNotCrossWorkspaceProfiles() = runBlocking {
        a.addFixture("Чай")
        a.saveUndoPoint()
        b.addFixture("Кофе")
        assertEquals(null, b.undoAvailableMinutes())
        assertTrue(!b.undoLastSync())
        assertEquals(listOf("Кофе"), b.getItems().map { it.name })
        a.addFixture("Молоко")
        assertTrue(a.undoLastSync())
        assertEquals(listOf("Чай"), a.getItems().map { it.name })
    }

    @Test
    fun rejectedArchiveMutationRollsBackPreparedCatalog() = runBlocking {
        val dao = dbA.shoppingDao()
        val before = dao.getCustomProducts()
        val message = a.commitArchiveMutation {
            checkNotNull(a.saveMagnitProduct(com.mok.buylist.data.MagnitProduct(
                "1000334343", "Колбаса 350 г", 13999L, null, false, "", 8)))
            "Архив изменился"
        }
        assertEquals("Архив изменился", message)
        assertEquals(before, dao.getCustomProducts())
    }

    @Test
    fun catalogPreflightAndOutletReadDoNotRewriteHistoricalData() = runBlocking {
        val remote = com.mok.buylist.data.MagnitProduct(
            "1000334343", "Колбаса 350 г", 13999L, null, false, "", 8,
            outletId = "992105", observedAt = 100L)
        val saved = a.saveMagnitProduct(remote)!!
        a.saveMagnitProduct(remote.copy(priceKopecks = 11999L, observedAt = 200L))
        a.saveMagnitProduct(remote.copy(outletId = "992106", priceKopecks = 14999L, observedAt = 300L))
        assertTrue(a.addCustomToList(saved.custom!!, plannedStoreId = saved.storeId))
        val before = a.exportSnapshot()
        val inventory = a.catalogIdentityPreflight()
        assertTrue(saved.key in inventory.ids)
        assertEquals(inventory, a.catalogIdentityPreflight())
        assertEquals(before, a.exportSnapshot())
        val first = a.observeLatestOutletPrices("magnit", "992105").first()
        val second = a.observeLatestOutletPrices("magnit", "992106").first()
        assertEquals(1, first.size)
        assertEquals(11999L, first.single().priceKopecks)
        assertEquals(14999L, second.single().priceKopecks)
        assertEquals(3, dbA.shoppingDao().getAllOutletPrices().size)
    }

    @Test
    fun receiptHistoryPreflightPreservesImportedFiscalFacts() = runBlocking {
        val receipt = com.mok.buylist.data.ReceiptDocument(
            "123", "456", "789", "2026-12-01T10:00:00", "Магнит", 13999L,
            listOf(com.mok.buylist.data.ReceiptLine("Колбаса 350 г", 0,
                java.math.BigDecimal.ONE, 13999L, 13999L))
        )
        a.createArchiveFromReceipt(receipt, "Магнит", emptyMap())
        val before = a.exportSnapshot()
        val inventory = a.purchaseHistoryPreflight()
        assertTrue(inventory.issues.toString(), inventory.issues.isEmpty())
        assertEquals(1, inventory.purchases.size)
        assertEquals(java.math.BigInteger.valueOf(13999), inventory.paidKopecks)
        assertEquals(1, inventory.receiptDigests.size)
        assertEquals(inventory, a.purchaseHistoryPreflight())
        assertEquals(before, a.exportSnapshot())
    }

    @Test
    fun cloudBackupCannotReplaceAuthenticatedProfile() = runBlocking {
        a.addFixture("Чай")
        b.addFixture("Кофе")
        val owner = profileA.id
        val cloud = ShoppingRepository(context, dbA, profileA, accountId = owner)
        val backup = com.mok.buylist.sync.BackupContents(
            profileB.id, "Борис", b.exportSnapshot())
        val before = cloud.exportSnapshot()
        val rejected = runCatching { cloud.restoreBackup(backup, asMe = true) }
        assertTrue(rejected.isFailure)
        assertEquals(owner, profileA.id)
        assertEquals(before, cloud.exportSnapshot())
        cloud.restoreBackup(backup, asMe = false)
        assertEquals(owner, profileA.id)
        assertEquals(setOf("Чай", "Кофе"), cloud.getItems().map { it.name }.toSet())
    }

    @Test
    fun parentDeletionRetiresOnlyItsMembershipsAndPreservesManualPrices() = runBlocking {
        val dao = dbA.shoppingDao()
        val remote = com.mok.buylist.data.MagnitProduct(
            "1000334343", "Колбаса 350 г", 13999L, null, false, "", 8)
        val saved = a.saveMagnitProduct(remote)!!
        val other = a.createStore("Другой магазин")!!
        assertEquals(null, a.saveStoreProduct(saved.storeId, saved.key, 10000))
        assertEquals(null, a.saveStoreProduct(other.id, saved.key, 11000))
        assertEquals(null, a.deleteStore(saved.storeId))
        val retired = dao.getStoreProducts().single { it.storeId == saved.storeId && it.productKey == saved.key }
        assertTrue(retired.deleted)
        assertEquals(10000L, retired.priceKopecks)
        assertTrue(!dao.getStoreProducts().single { it.storeId == other.id && it.productKey == saved.key }.deleted)
        a.saveMagnitProduct(remote)
        val restored = dao.getStoreProducts().single { it.storeId == saved.storeId && it.productKey == saved.key }
        assertTrue(!restored.deleted)
        assertEquals(10000L, restored.priceKopecks)
        assertTrue(a.deleteCustomProduct(saved.custom!!.id))
        assertTrue(dao.getStoreProducts().filter { it.productKey == saved.key }.all { it.deleted })
        assertEquals(setOf(10000L, 11000L), dao.getStoreProducts().filter { it.productKey == saved.key }.map { it.priceKopecks }.toSet())
        sync()
        assertTrue(dbB.shoppingDao().getStoreProducts().filter { it.productKey == saved.key }.all { it.deleted })
        assertEquals(2, dbB.shoppingDao().getStoreProducts().count { it.productKey == saved.key })
    }

    @Test
    fun durableArchitectureProjectionPreservesFiscalRowsAndStableKeys() = runBlocking {
        val document = com.mok.buylist.data.ReceiptDocument(
            "123", "456", "789", "2026-12-01T10:00:00", "Магнит", 200,
            listOf(com.mok.buylist.data.ReceiptLine("Молоко", 0, java.math.BigDecimal.ONE, 100, 100),
                com.mok.buylist.data.ReceiptLine("Молоко", 0, java.math.BigDecimal.ONE, 100, 100))
        )
        a.createArchiveFromReceipt(document, "Магнит", emptyMap())
        val dao = dbA.shoppingDao()
        // The import transaction itself must materialize the new rows.
        assertEquals(false, dao.architectureProjectionDirty())
        assertEquals(1, dao.getTripProjection().size)
        assertEquals(200L, dao.getPurchaseProjection().single().paidKopecks)
        assertEquals(2, dao.getFiscalLineProjection().size)
        val before = a.exportSnapshot()
        val purchases = dao.getPurchaseProjection()
        val fiscal = dao.getFiscalLineProjection()
        val identities = dao.getIdentityMappings()
        assertEquals(1, dao.getTripProjection().size)
        assertEquals(200L, purchases.single().paidKopecks)
        assertEquals(2, fiscal.size)
        assertTrue(fiscal.all { it.groupedIndex == 0 })
        assertEquals(200L, fiscal.sumOf { it.sumKopecks })
        assertTrue(identities.any { it.productUuid == purchases.single().productUuid })
        assertEquals(false, dao.architectureProjectionDirty())
        a.refreshArchitectureProjection()
        assertEquals(purchases, dao.getPurchaseProjection())
        assertEquals(before, a.exportSnapshot())
        a.addFixture("Чай")
        assertEquals(true, dao.architectureProjectionDirty())
        a.refreshArchitectureProjection()
        assertEquals(false, dao.architectureProjectionDirty())
        assertTrue(dao.getIdentityMappings().containsAll(identities))
        val eventId = checkNotNull(purchases.single().eventId)
        assertEquals(null, a.amendPurchase(eventId, 120L, "Магнит"))
        assertEquals(false, dao.architectureProjectionDirty())
        assertEquals(eventId, dao.getPurchaseProjection().single().eventId)
        assertEquals(240L, dao.getPurchaseProjection().single().paidKopecks)
        // Historical correction does not change fiscal source rows.
        assertEquals(fiscal, dao.getFiscalLineProjection())
        assertTrue(a.detachReceipt(before.archives.single().uid, document.key))
        assertEquals(fiscal, dao.getFiscalLineProjection())
    }

    @Test
    fun normalizationJobsAreTransactionalAndIsolated() = runBlocking {
        val namespace = "test-normalization-" + java.util.UUID.randomUUID()
        val queue = a.normalizationQueue(namespace)
        val other = b.normalizationQueue(namespace + "-other")
        queue.importLegacy()
        assertTrue(queue.begin("candidate", 1000))
        assertTrue(!queue.begin("candidate", 1001))
        assertTrue(other.isDue("candidate", 1001))
        val reopened = a.normalizationQueue(namespace)
        assertTrue(!reopened.isDue("candidate", 1001))
        assertTrue(reopened.isDue("candidate", 61000))
        reopened.markCompleted("candidate", 61000)
        assertTrue(!queue.isDue("candidate", 61001))
        assertEquals(1, dbA.shoppingDao().getNormalizationJobs().size)
        assertTrue(dbB.shoppingDao().getNormalizationJobs().isEmpty())
    }

    @Test
    fun listOutboxRetainsEditsAfterExportAndRejectsOtherWorkspace() = runBlocking {
        val cloud = ShoppingRepository(context, dbA, profileA, accountId = profileA.id)
        val outbox = cloud.listChangeOutbox(profileA.id, "list-a")
        outbox.enable()
        a.addFixture("Чай")
        val sent = outbox.capture { cloud.exportSnapshot() }
        a.addFixture("Молоко")
        val newer = outbox.capture { cloud.exportSnapshot() }
        assertTrue(newer.watermark > sent.watermark)
        assertEquals(listOf("Чай"), sent.snapshot.items.map { it.name })
        outbox.acknowledge(1, sent.watermark)
        val remaining = dbA.shoppingDao().getListOutboxChanges()
        assertTrue(remaining.isNotEmpty())
        assertTrue(remaining.all { it.sequence > sent.watermark })
        val reopened = cloud.listChangeOutbox(profileA.id, "list-a")
        reopened.enable()
        assertEquals(remaining, dbA.shoppingDao().getListOutboxChanges())
        val foreign = runCatching { cloud.listChangeOutbox(profileA.id, "other-list").enable() }
        assertTrue(foreign.isFailure)
        val otherAccount = runCatching { cloud.listChangeOutbox(profileB.id, "list-a") }
        assertTrue(otherAccount.isFailure)
        reopened.acknowledge(0, newer.watermark)
        assertEquals(remaining, dbA.shoppingDao().getListOutboxChanges())
        reopened.acknowledge(2, newer.watermark)
        assertTrue(dbA.shoppingDao().getListOutboxChanges().isEmpty())
        assertEquals(2L, dbA.shoppingDao().getListOutboxScope()!!.acknowledgedRevision)
        assertEquals(setOf("Чай", "Молоко"), cloud.getItems().map { it.name }.toSet())

        // Все строки каталога, экспортируемые в снимке, участвуют в watermark.
        val dao = dbA.shoppingDao()
        val product = cloud.saveMagnitProduct(com.mok.buylist.data.MagnitProduct(
            "1000334343", "Молоко 350 г", 13999L, null, false, "", 8, "992105", 100L))!!
        assertEquals(null, cloud.saveStoreProduct(product.storeId, product.key, 14000L))
        dao.upsertCustomProductBarcode(com.mok.buylist.data.CustomProductBarcode(
            product.custom!!.id, "4607078115610", 101L))
        val catalogSent = reopened.capture { cloud.exportSnapshot() }
        val catalogChanges = dao.getListOutboxChanges()
        assertTrue(catalogChanges.map { it.entityType }.containsAll(
            setOf("custom_products", "stores", "store_products", "custom_product_barcodes")))
        assertTrue(catalogChanges.all { it.sequence > newer.watermark })
        assertEquals(14000L, catalogSent.snapshot.storeProducts.single {
            it.storeId == product.storeId && it.productKey == product.key
        }.priceKopecks)

        // Изменение цены во время отправки предыдущего снимка не теряется.
        assertEquals(null, cloud.saveStoreProduct(product.storeId, product.key, 15000L))
        reopened.acknowledge(3, catalogSent.watermark)
        assertTrue(dao.getListOutboxChanges().any {
            it.entityType == "store_products" && it.sequence > catalogSent.watermark
        })
        val latest = reopened.capture { cloud.exportSnapshot() }
        reopened.acknowledge(4, latest.watermark)
        assertTrue(dao.getListOutboxChanges().isEmpty())

        // Обновление существующей установки восстанавливает недостающие
        // триггеры и требует ровно один повторный полный снимок.
        dbA.openHelper.writableDatabase.execSQL("DROP TRIGGER list_outbox_store_products_update")
        reopened.enable()
        val bootstrap = dao.getListOutboxChanges().single()
        assertEquals("snapshot", bootstrap.entityType)
        assertEquals("bootstrap", bootstrap.entityKey)
        reopened.enable()
        assertEquals(listOf(bootstrap), dao.getListOutboxChanges())
        val upgraded = reopened.capture { cloud.exportSnapshot() }
        reopened.acknowledge(5, upgraded.watermark)
        assertTrue(dao.getListOutboxChanges().isEmpty())
    }

    @Test
    fun outletUploadAcknowledgesOnlyExactServerRows() = runBlocking {
        val dao = dbA.shoppingDao()
        val remote = com.mok.buylist.data.MagnitProduct(
            "1000334343", "Колбаса 350 г", 13999L, null, false, "", 8,
            outletId = "992105", observedAt = 100L)
        a.saveMagnitProduct(remote)
        a.saveMagnitProduct(remote.copy(observedAt = 200L, priceKopecks = 11999))
        a.saveMagnitProduct(remote.copy(observedAt = 300L, outletId = "992106"))
        val pending = a.pendingOutletPrices()
        val confirmed = pending.first().copy(priceKopecks = 12500, synced = true)
        val latest = pending[1].copy(synced = true)
        a.applyOutletPrices(listOf(confirmed), listOf(latest), "")
        assertEquals(1, a.pendingOutletPrices().size)
        assertEquals("992106", a.pendingOutletPrices().single().outletId)
        assertEquals(12500L, dao.getAllOutletPrices().single { it.observedAt == 100L }.priceKopecks)
        assertEquals(11999L, a.outletPrices("magnit", "992105").single().priceKopecks)
        assertTrue(a.pendingOutletPrices(offset = 1).isEmpty())
    }

    @Test
    fun syncExportDoesNotRebuildMigrationProjections() = runBlocking {
        a.refreshArchitectureProjection()
        val dao = dbA.shoppingDao()
        val identities = dao.getIdentityMappings()
        a.addFixture("Экспорт без пересборки")
        assertEquals(true, dao.architectureProjectionDirty())
        val snapshot = a.exportSyncSnapshot()
        assertTrue(snapshot.items.any { it.name == "Экспорт без пересборки" })
        assertEquals(true, dao.architectureProjectionDirty())
        assertEquals(identities, dao.getIdentityMappings())
        a.refreshArchitectureProjection()
        assertEquals(false, dao.architectureProjectionDirty())
    }

    @Test
    fun unchangedRemoteSnapshotDoesNotChurnOutboxOrProjection() = runBlocking {
        val cloud = ShoppingRepository(context, dbA, profileA, accountId = profileA.id)
        val outbox = cloud.listChangeOutbox(profileA.id, "list-a")
        outbox.enable()
        val document = com.mok.buylist.data.ReceiptDocument(
            "123", "456", "789", "2026-12-01T10:00:00", "Магнит", 100,
            listOf(com.mok.buylist.data.ReceiptLine("Молоко", 0, java.math.BigDecimal.ONE, 100, 100))
        )
        cloud.createArchiveFromReceipt(document, "Магнит", emptyMap())
        val envelope = outbox.capture { cloud.exportSnapshot() }
        outbox.acknowledge(1, envelope.watermark)
        val dao = dbA.shoppingDao()
        val oldProjection = dao.getPurchaseProjection()
        cloud.applyRemote(envelope.snapshot, preserveLocalOutletPrices = true)
        assertTrue(dao.getListOutboxChanges().isEmpty())
        assertEquals(false, dao.architectureProjectionDirty())
        assertEquals(oldProjection, dao.getPurchaseProjection())
        assertEquals(envelope.snapshot, cloud.exportSnapshot())
    }

    @Test
    fun stableUuidReferencesCoverCatalogListReceiptAndOutletWithoutRewritingLegacyKeys() = runBlocking {
        val dao = dbA.shoppingDao()
        val remote = com.mok.buylist.data.MagnitProduct(
            "1000334343", "Молоко 350 г", 13999L, null, false, "", 8,
            outletId = "992105", observedAt = 100L)
        val saved = a.saveMagnitProduct(remote)!!
        assertEquals(null, a.saveStoreProduct(saved.storeId, saved.key, 14000L))
        assertTrue(a.addCustomToList(saved.custom!!, plannedStoreId = saved.storeId))
        val options = a.receiptCatalogOptions("Магнит", "")
        val option = options.single { it.key == saved.key }
        val uuid = checkNotNull(option.productUuid)
        val document = com.mok.buylist.data.ReceiptDocument(
            "123", "456", "789", "2026-12-01T10:00:00", "Магнит", 13999L,
            listOf(com.mok.buylist.data.ReceiptLine("Молоко 350 г", 0,
                java.math.BigDecimal.ONE, 13999L, 13999L))
        )
        a.createArchiveFromReceipt(document, "Магнит", emptyMap(), mapOf(0 to "uuid:$uuid"))
        val rows = dao.getCatalogReferences()
        assertTrue(rows.any { it.ownerType == "item" && it.resolvedUuid == uuid })
        assertTrue(rows.any { it.ownerType == "purchase" && it.resolvedUuid == uuid })
        assertTrue(rows.any { it.ownerType == "receipt-link" && it.resolvedUuid == uuid })
        assertTrue(rows.any { it.ownerType == "store-product" && it.role == "manual-price" && it.resolvedUuid == uuid })
        assertTrue(rows.any { it.ownerType == "outlet-price" && it.resolvedUuid == uuid })
        assertEquals(saved.key, dao.getPurchaseProjection().single().legacyProductKey)
        assertEquals(saved.custom!!.id, a.exportSnapshot().items.single().customProductId)
        assertEquals(saved.key, dao.findCatalogIdentityByUuid(uuid)!!.legacyKey)
        a.refreshArchitectureProjection()
        assertEquals(rows, dao.getCatalogReferences())
    }

    @Test
    fun accountCatalogSurvivesReopenWithoutPrivateListDataOrOtherAccountLeakage() = runBlocking {
        val account = java.util.UUID.randomUUID().toString()
        val other = java.util.UUID.randomUUID().toString()
        val names = listOf(account, other).map { com.mok.buylist.data.AccountCatalogStore.databaseName(it) }
        try {
            val product = a.saveMagnitProduct(com.mok.buylist.data.MagnitProduct(
                "1000334343", "Молоко 350 г", 13999L, null, false, "", 8, "992105", 100L))!!
            assertTrue(a.addCustomToList(product.custom!!))
            val snapshot = a.exportSnapshot()
            val store = com.mok.buylist.data.AccountCatalogStore(context)
            val catalog = store.merge(account, listOf(snapshot))
            assertTrue(catalog.items.isEmpty() && catalog.users.isEmpty() && catalog.archives.isEmpty() && catalog.receipts.isEmpty())
            assertTrue(catalog.customProducts.any { it.id == product.custom!!.id })
            val reopened = com.mok.buylist.data.AccountCatalogStore(context)
            assertEquals(catalog, reopened.merge(account, emptyList()))
            assertTrue(reopened.merge(other, emptyList()).customProducts.isEmpty())

            val sent = reopened.capture(account, emptyList())
            assertTrue(sent.watermark > 0L)
            val membership = catalog.storeProducts.single {
                it.storeId == product.storeId && it.productKey == product.key
            }
            val edited = catalog.copy(storeProducts = catalog.storeProducts.map {
                if (it == membership) it.copy(priceKopecks = 15000L, updatedAt = it.updatedAt + 1) else it
            })
            val later = reopened.capture(account, listOf(edited))
            assertTrue(later.watermark > sent.watermark)
            reopened.acknowledge(account, 1, sent.watermark)

            // Проверяем долговечность очереди после фактического закрытия Room.
            val hub = AppDatabase.create(context, names.first())
            try {
                val dao = hub.shoppingDao()
                val remaining = dao.getListOutboxChanges()
                assertTrue(remaining.isNotEmpty())
                assertTrue(remaining.all { it.sequence > sent.watermark && it.entityType == "store_products" })
                assertEquals(account, dao.getListOutboxScope()!!.accountId)
                assertEquals("account-catalog", dao.getListOutboxScope()!!.listId)
                assertEquals(1L, dao.getListOutboxScope()!!.acknowledgedRevision)
                assertTrue(dao.getAllItems().isEmpty() && dao.getArchives().isEmpty() && dao.getReceipts().isEmpty())
            } finally {
                hub.close()
            }
            val recovered = com.mok.buylist.data.AccountCatalogStore(context)
            assertEquals(later, recovered.capture(account, emptyList()))
            recovered.acknowledge(account, 2, later.watermark)
            val acknowledged = AppDatabase.create(context, names.first())
            try {
                assertTrue(acknowledged.shoppingDao().getListOutboxChanges().isEmpty())
                assertEquals(2L, acknowledged.shoppingDao().getListOutboxScope()!!.acknowledgedRevision)
            } finally {
                acknowledged.close()
            }
            assertTrue(recovered.merge(other, emptyList()).customProducts.isEmpty())
            b.applySharedCatalog(later.snapshot)
            assertTrue(b.exportSnapshot().items.isEmpty())
            assertTrue(b.exportSharedCatalog().customProducts.any { it.id == product.custom!!.id })

            // Устаревший маркер в отдельном списке не должен отменять
            // защищённое объединение общего каталога при его репликации.
            val source = com.mok.buylist.data.CustomProduct("legacy-source", "Исходный", updatedAt = 10)
            val target = com.mok.buylist.data.CustomProduct("legacy-target", "Подтверждённый", updatedAt = 10)
            val wrong = com.mok.buylist.data.CustomProduct("legacy-wrong", "Другой", updatedAt = 10)
            val sourceKey = "custom:${source.id}"
            val targetKey = "custom:${target.id}"
            val stale = com.mok.buylist.data.catalogRedirect(sourceKey, "custom:${wrong.id}", 100)
            val server = com.mok.buylist.data.catalogRedirect(sourceKey, targetKey, 20)
            val metadata = com.mok.buylist.sync.Snapshot(customProducts = listOf(source, target, wrong))
            b.applySharedCatalog(metadata.copy(tombs = listOf(stale)))
            b.addFixture("Личная позиция")
            val privateBefore = b.exportSnapshot()
            assertTrue(privateBefore.items.any { it.name == "Личная позиция" })
            b.applyProtectedSharedCatalog(metadata.copy(tombs = listOf(server)),
                com.mok.buylist.sync.CatalogCardProtection(), serverRedirects = listOf(server))
            val protected = b.exportSharedCatalog()
            assertEquals(targetKey, com.mok.buylist.data.catalogRedirects(protected.tombs)[sourceKey])
            assertTrue(server in protected.tombs)
            assertFalse(stale in protected.tombs)
            assertTrue(protected.customProducts.single { it.id == source.id }.deleted)
            assertFalse(protected.customProducts.single { it.id == target.id }.deleted)
            assertFalse(protected.customProducts.single { it.id == wrong.id }.deleted)
            val privateAfter = b.exportSnapshot()
            assertEquals(privateBefore.items, privateAfter.items)
            assertEquals(privateBefore.archives, privateAfter.archives)
            assertEquals(privateBefore.receipts, privateAfter.receipts)
            b.applyProtectedSharedCatalog(metadata.copy(tombs = listOf(server)),
                com.mok.buylist.sync.CatalogCardProtection(), serverRedirects = listOf(server))
            assertEquals(protected, b.exportSharedCatalog())

        } finally {
            names.forEach { context.deleteDatabase(it) }
        }
    }

    @Test
    fun offlineCatalogSwitchKeepsServerRedirectAfterCacheReopen() = runBlocking {
        val account = java.util.UUID.randomUUID().toString()
        val other = java.util.UUID.randomUUID().toString()
        val databaseName = com.mok.buylist.data.AccountCatalogStore.databaseName(account)
        val preferencesName = "catalog-redirect-test-$account"
        val preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
        try {
            val source = com.mok.buylist.data.CustomProduct("source", "Исходный", updatedAt = 10)
            val target = com.mok.buylist.data.CustomProduct("target", "Подтверждённый", updatedAt = 10)
            val wrong = com.mok.buylist.data.CustomProduct("wrong", "Устаревший", updatedAt = 10)
            val stale = com.mok.buylist.data.catalogRedirect("custom:source", "custom:wrong", 100)
            val server = com.mok.buylist.data.catalogRedirect("custom:source", "custom:target", 20)
            val metadata = Snapshot(customProducts = listOf(source, target, wrong))
            val payload = """[{"source_key":"custom:source","target_key":"custom:target","at_ms":20}]"""
            val cache = com.mok.buylist.cloud.CatalogRedirectLedgerCache(preferences)
            assertEquals(listOf(server), cache.replace(account, payload))
            assertTrue(runCatching { cache.replace(account, "[{}]") }.isFailure)
            val reopened = com.mok.buylist.cloud.CatalogRedirectLedgerCache(
                context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE))
            assertEquals(listOf(server), reopened.read(account))
            assertTrue(reopened.read(other).isEmpty())

            val store = com.mok.buylist.data.AccountCatalogStore(context)
            store.merge(account, listOf(metadata.copy(tombs = listOf(server))), serverRedirects = reopened.read(account))
            b.applySharedCatalog(metadata.copy(tombs = listOf(stale)))
            b.addFixture("Личная позиция")
            val before = b.exportSnapshot()
            val recovered = com.mok.buylist.data.AccountCatalogStore(context)
            val merged = recovered.merge(account, listOf(b.exportSharedCatalog()), serverRedirects = reopened.read(account))
            b.applyProtectedSharedCatalog(merged, com.mok.buylist.sync.CatalogCardProtection(),
                serverRedirects = reopened.read(account))
            val result = b.exportSharedCatalog()
            assertEquals("custom:target", com.mok.buylist.data.catalogRedirects(result.tombs)["custom:source"])
            assertFalse(stale in result.tombs)
            assertTrue(server in result.tombs)
            assertEquals(before.items, b.exportSnapshot().items)
            assertEquals(before.archives, b.exportSnapshot().archives)
            assertEquals(before.receipts, b.exportSnapshot().receipts)

            assertTrue(reopened.replace(account, "[]").isEmpty())
            assertTrue(cache.read(account).isEmpty())
        } finally {
            context.deleteDatabase(databaseName)
            preferences.edit().clear().commit()
        }
    }

    @Test
    fun receiptAndArchiveHistoryRevisionsSurviveCorrectionDetachAndDelete() = runBlocking {
        val document = com.mok.buylist.data.ReceiptDocument(
            "123", "456", "789", "2026-12-01T10:00:00", "Магнит", 100,
            listOf(com.mok.buylist.data.ReceiptLine("Молоко", 0, java.math.BigDecimal.ONE, 100, 100))
        )
        a.createArchiveFromReceipt(document, "Магнит", emptyMap())
        val dao = dbA.shoppingDao()
        val archive = dao.getArchives().single()
        val original = dao.getHistoryRevisions("receipt", document.key).single()
        assertEquals(document.sanitizedJson(), original.payload)
        assertEquals(com.mok.buylist.data.fiscalPayloadDigest(original.payload), original.fiscalDigest)
        assertEquals(null, a.amendPurchase(checkNotNull(dao.getPurchaseProjection().single().eventId), 150L, "Магнит"))
        assertTrue(dao.getHistoryRevisions("archive", archive.uid).map { it.payload }.distinct().size == 2)
        assertTrue(a.detachReceipt(archive.uid, document.key))
        val revisions = dao.getHistoryRevisions("receipt", document.key)
        assertEquals(2, revisions.size)
        assertEquals(original.fiscalDigest, revisions.last().fiscalDigest)
        assertTrue(revisions.last().deleted)
        a.deleteArchived(archive.id)
        assertEquals("delete", dao.getHistoryRevisions("archive", archive.uid).last().operation)
        assertEquals(original, dao.getHistoryRevisions("receipt", document.key).first())
    }

    @Test
    fun restoringBackupAdoptsIdentityAfterSuccessfulMerge() = runBlocking {
        a.addFixture("Хлеб")
        val backup = com.mok.buylist.sync.BackupContents(
            profileB.id, "Борис", b.exportSnapshot())
        a.restoreBackup(backup, asMe = true)
        assertEquals(profileB.id, profileA.id)
        assertEquals(listOf("Хлеб"), a.getItems().map { it.name })
    }

    @Test
    fun dataCreatedBeforeRegistrationBelongsToTheNewUser() = runBlocking {
        context.getSharedPreferences("test-profile-c", Context.MODE_PRIVATE).edit().clear().commit()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val profile = UserProfile(context, "test-profile-c")
            val repo = ShoppingRepository(context, db, profile)
            repo.addFixture("Чай")
            assertEquals("", repo.exportSnapshot().items.single().author)
            repo.saveProfile("Вика")
            assertEquals(profile.id, repo.exportSnapshot().items.single().author)
        } finally {
            db.close()
            context.getSharedPreferences("test-profile-c", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test
    fun accountNormalizationClaimSurvivesListSwitchAndRestart() = runBlocking {
        val account = java.util.UUID.randomUUID().toString()
        val other = java.util.UUID.randomUUID().toString()
        val names = listOf(account, other).map { com.mok.buylist.data.AccountCatalogStore.databaseName(it) }
        try {
            val store = com.mok.buylist.data.AccountCatalogStore(context)
            val one = com.mok.buylist.data.NormalizationCandidate("first", "scope:branch")
            val two = com.mok.buylist.data.NormalizationCandidate("second", "scope:branch")
            val another = com.mok.buylist.data.NormalizationCandidate("third", "scope:other-branch")
            val persisted = AppDatabase.create(context, names.first())
            try {
                persisted.shoppingDao().upsertNormalizationJob(
                    com.mok.buylist.data.NormalizationJob("old", 1, 61000, 1000))
            } finally { persisted.close() }
            assertEquals(null, store.claimNormalization(account,
                listOf(com.mok.buylist.data.NormalizationCandidate("old", "scope:old")), 1001))
            assertEquals("first", store.claimNormalization(account, listOf(one), 1000))
            val reopened = com.mok.buylist.data.AccountCatalogStore(context)
            assertEquals(null, reopened.claimNormalization(account, listOf(two), 1001))
            assertEquals("third", reopened.claimNormalization(account, listOf(two, another), 1001))
            assertEquals("second", reopened.claimNormalization(other, listOf(two), 1001))
            assertEquals("second", reopened.claimNormalization(account, listOf(two), 61000))
            reopened.completeNormalization(account, "second", 61001)
            assertEquals(null, store.claimNormalization(account, listOf(two), 121000))
        } finally {
            names.forEach { context.deleteDatabase(it) }
        }
    }

    @Test
    fun catalogExportCacheInvalidatesOnEditAndAcknowledgement() = runBlocking {
        val account = java.util.UUID.randomUUID().toString()
        val repo = ShoppingRepository(context, dbA, profileA, accountId = account)
        val outbox = repo.listChangeOutbox(account, "cache-test")
        outbox.enable()
        val initial = repo.exportSharedCatalog()
        assertTrue(initial === repo.exportSharedCatalog())
        repo.applySharedCatalog(Snapshot(customProducts = listOf(
            com.mok.buylist.data.CustomProduct("cache-product", "Товар", updatedAt = 100))))
        val changed = repo.exportSharedCatalog()
        assertTrue(changed.customProducts.any { it.id == "cache-product" })
        assertTrue(changed === repo.exportSharedCatalog())
        val envelope = outbox.capture { repo.exportSyncSnapshot() }
        outbox.acknowledge(1, envelope.watermark)
        assertEquals(changed, repo.exportSharedCatalog())
        repo.applySharedCatalog(Snapshot(customProducts = listOf(
            com.mok.buylist.data.CustomProduct("cache-product", "Изменённый товар", updatedAt = 200))))
        assertTrue(repo.exportSharedCatalog().customProducts.any { it.id == "cache-product" && it.name == "Изменённый товар" })
    }

    @Test
    fun accountOutletQueueSurvivesRestartAndAcknowledgement() = runBlocking {
        val account = java.util.UUID.randomUUID().toString()
        val other = java.util.UUID.randomUUID().toString()
        val names = listOf(account, other).map { com.mok.buylist.data.AccountCatalogStore.databaseName(it) }
        val row = com.mok.buylist.data.OutletPriceObservation("lenta", "50", "lenta:123", 100, 10000, false, "card")
        val second = row.copy(observedAt = 101, priceKopecks = 11000)
        try {
            val store = com.mok.buylist.data.AccountCatalogStore(context)
            val first = store.captureOutletPrices(account, listOf(row, row, second))
            assertEquals(listOf(row, second), first.pending)
            assertTrue(first.alreadyConfirmed.isEmpty())
            val reopened = com.mok.buylist.data.AccountCatalogStore(context)
            assertEquals(first.pending, reopened.captureOutletPrices(account, emptyList()).pending)
            assertTrue(reopened.captureOutletPrices(other, emptyList()).pending.isEmpty())
            val confirmed = row.copy(priceKopecks = 12000, synced = true)
            reopened.confirmOutletPrices(account, listOf(confirmed))
            val recovered = store.captureOutletPrices(account, listOf(row))
            assertEquals(listOf(second), recovered.pending)
            assertEquals(listOf(confirmed), recovered.alreadyConfirmed)
            assertTrue(store.captureOutletPrices(other, listOf(row)).alreadyConfirmed.isEmpty())
            assertEquals(listOf(row), reopened.captureOutletPrices(other, emptyList()).pending)
        } finally { names.forEach { context.deleteDatabase(it) } }
    }

    @Test
    fun listOnlyCommitKeepsCatalogInAccountBeforeAcknowledgingList() = runBlocking {
        val account = java.util.UUID.randomUUID().toString()
        val name = com.mok.buylist.data.AccountCatalogStore.databaseName(account)
        val repo = ShoppingRepository(context, dbA, profileA, accountId = account)
        val outbox = repo.listChangeOutbox(account, "list-only")
        outbox.enable()
        val oldCard = com.mok.buylist.data.CustomProduct("old-card", "Старая", updatedAt = 100)
        val newCard = com.mok.buylist.data.CustomProduct("new-card", "Новая", updatedAt = 200)
        val remote = Snapshot(customProducts = listOf(oldCard))
        repo.applySharedCatalog(Snapshot(customProducts = listOf(newCard)))
        repo.applyRemote(remote)
        val captured = outbox.capture { repo.exportSyncSnapshot() }
        val retiredManifest = com.mok.buylist.sync.ListWireManifest.fromSnapshot(remote)
        val manifest = com.mok.buylist.sync.ListWireManifest.fromSnapshot(
            com.mok.buylist.sync.SharedCatalog.listOnly(captured.snapshot)
        )
        try {
            val hub = com.mok.buylist.data.AccountCatalogStore(context)
            hub.capture(account, listOf(captured.snapshot, remote))
            val rejected = runCatching { retiredManifest.withListData(captured.snapshot) }.exceptionOrNull()
            assertTrue(rejected is IllegalStateException)
            assertEquals("List contains retired catalog rows", rejected?.message)
            val next = manifest.withListData(captured.snapshot)
            assertTrue(next.snapshot().customProducts.isEmpty())
            assertEquals(manifest.rows, next.rows)
            assertTrue(manifest.changesTo(next).isEmpty())
            // A second offline edit after capture must not be acknowledged.
            repo.applySharedCatalog(Snapshot(customProducts = listOf(newCard.copy(name = "Изменена", updatedAt = 300))))
            outbox.acknowledge(1, captured.watermark)
            val reopened = com.mok.buylist.data.AccountCatalogStore(context)
            val recovered = reopened.capture(account, emptyList())
            assertEquals(setOf("old-card", "new-card"), recovered.snapshot.customProducts.map { it.id }.toSet())
            assertEquals("Новая", recovered.snapshot.customProducts.first { it.id == "new-card" }.name)
            val pending = outbox.capture { repo.exportSyncSnapshot() }
            assertTrue(pending.watermark > captured.watermark)
            assertEquals("Изменена", pending.snapshot.customProducts.first { it.id == "new-card" }.name)
            val final = reopened.capture(account, listOf(pending.snapshot))
            assertEquals("Изменена", final.snapshot.customProducts.first { it.id == "new-card" }.name)
        } finally { context.deleteDatabase(name) }
    }
}
