package com.mok.buylist.ui

import com.mok.buylist.data.ShoppingStore
import com.mok.buylist.data.StoreProduct
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProductStorePriceSummaryTest {
    private val stores = listOf(
        ShoppingStore("store-a", "Лавка", updatedAt = 1),
        ShoppingStore("store-b", "Супермаркет", updatedAt = 1),
    )
    private fun receipt(
        key: String, shop: String, price: Long?, whenBought: Long,
    ) = ExpensePurchase(
        id = "$key:$shop:$whenBought", productKey = key, name = "Молоко",
        trip = "trip", buyer = "person", at = whenBought,
        quantity = 1, unitPrice = price, storeId = shop,
    )

    @Test fun pricesKeepConditionAndRejectWrongUnitOrMixedOutlets() {
        val lenta = com.mok.buylist.data.lentaStoreId()
        val magnit = com.mok.buylist.data.stableStoreId("Магнит")
        val key = "lenta:100"
        val product = com.mok.buylist.data.LentaProduct(100L, "Апельсины", "", "",
            "134.99", "card", "", "address", storeId = 50, channel = "locc", fetchedAt = 300, isWeighted = true)
        val shops = stores + ShoppingStore(magnit, "Магнит", updatedAt = 1)
        val links = listOf(StoreProduct(magnit, key, 10000, 100))
        val wrongUnit = com.mok.buylist.data.OutletPriceObservation("magnit", "50", key, 300, 999, false, "storefront")
        val rows = productShopPrices(key, shops, links, listOf(receipt(key, "store-a", 500L, 400)),
            catalog = listOf(product), address = "address", magnitOffers = listOf(wrongUnit))
        val current = rows.first { it.storeId == lenta }
        assertEquals("card", current.priceType)
        assertEquals("50", current.outletId)
        assertEquals("Цена каталога · По карте", current.sourceLabel)
        assertEquals(10000L, rows.first { it.storeId == magnit }.priceKopecks)
        assertNull(rows.first { it.storeId == "store-a" }.priceKopecks)
        val mixed = listOf(wrongUnit.copy(weighted = true), wrongUnit.copy(outletId = "51", weighted = true))
        assertEquals(10000L, productShopPrices(key, shops, links, emptyList(), catalog = listOf(product),
            address = "address", magnitOffers = mixed).first { it.storeId == magnit }.priceKopecks)
    }

    @Test fun incompatibleAliasUnitsDoNotProduceComparablePrices() {
        val product = com.mok.buylist.data.LentaProduct(100L, "Апельсины", "", "",
            "134.99", "card", "", "address", channel = "locc", isWeighted = true)
        val custom = com.mok.buylist.data.CustomProduct("piece", "Апельсины", updatedAt = 1, isWeighted = false)
        val rows = productShopPrices("lenta:100", stores,
            listOf(StoreProduct("store-a", "custom:piece", 10000L)),
            listOf(receipt("lenta:100", "store-b", 12000L, 10).copy(weightGrams = 500)),
            aliases = mapOf("custom:piece" to "lenta:100"), catalog = listOf(product),
            address = "address", customProducts = listOf(custom))
        assertEquals(3, rows.size)
        assertEquals(true, rows.all { it.priceKopecks == null })
    }

    @Test fun currentAddressAndNewestQuoteWinAcrossCatalogAliases() {
        val first = com.mok.buylist.data.LentaProduct(100L, "Молоко", "", "",
            "90.00", "card", "", "other", channel = "locc", fetchedAt = 300, isWeighted = false)
        val second = first.copy(id = 101, address = "address", price = "100.00", fetchedAt = 200)
        val third = first.copy(id = 102, address = "address", price = "110.00", fetchedAt = 250)
        val aliases = mapOf("lenta:101" to "lenta:100", "lenta:102" to "lenta:100")
        val prices = productShopPrices("lenta:100", stores, emptyList(), emptyList(),
            aliases, listOf(first, second, third), "address")
        assertEquals(11000L, prices.single().priceKopecks)
        assertEquals(250L, prices.single().catalogPriceAt)
    }

    @Test fun storeRedirectUsesTheActiveShopRatherThanDeletedSource() {
        val deleted = stores.first().copy(deleted = true)
        val rows = productShopPrices("custom:milk", listOf(deleted, stores.last()),
            listOf(StoreProduct(deleted.id, "custom:milk", 12000L)), emptyList(),
            aliases = mapOf("store:${deleted.id}" to "store:${stores.last().id}"))
        assertEquals(stores.last().id, rows.single().storeId)
        assertEquals(12000L, rows.single().priceKopecks)
    }

    @Test fun weightedOrangeChartIncludesCurrentCatalogPriceWithoutChangingPurchase() {
        val lenta = com.mok.buylist.data.lentaStoreId()
        val zone = java.time.ZoneOffset.UTC
        val today = java.time.LocalDate.of(2026, 12, 3)
        val boughtAt = today.minusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
        val observedAt = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val purchase = receipt("lenta:100", lenta, 11999L, boughtAt).copy(weightGrams = 750)
        val orange = com.mok.buylist.data.LentaProduct(100L, "Апельсины весовые", "", "",
            "134.99", "card", "", "address", channel = "locc", fetchedAt = observedAt, isWeighted = true)
        val offers = productShopPrices("lenta:100", stores, emptyList(), listOf(purchase),
            catalog = listOf(orange), address = "address")
        val points = productPriceChartPoints(listOf(purchase), offers, null, true, "kg", lenta,
            PricePeriod.MONTH, today, zone)
        assertEquals(listOf(11999L, 13499L), points.map { it.price })
        assertEquals(listOf(false, true), points.map { it.catalog })
        assertEquals(listOf(boughtAt, observedAt), points.map { it.at })
        assertEquals(11999L, purchase.unitPrice)
        assertEquals(emptyList<ProductPricePoint>(), productPriceChartPoints(listOf(purchase), offers, null,
            true, "piece", lenta, PricePeriod.MONTH, today, zone))
        assertEquals(emptyList<ProductPricePoint>(), productPriceChartPoints(listOf(purchase), offers, null,
            true, "kg", "store-b", PricePeriod.MONTH, today, zone))
        val historicalOnly = productShopPrices("lenta:100", stores, emptyList(), listOf(purchase),
            catalog = listOf(orange), address = "another address")
        assertNull(historicalOnly.single().catalogPriceAt)
        assertEquals(listOf(11999L), productPriceChartPoints(listOf(purchase), historicalOnly, null,
            true, "kg", lenta, PricePeriod.MONTH, today, zone).map { it.price })
    }

    @Test fun storePriceUsesRecordedTimeAndDoesNotInventPurchase() {
        val zone = java.time.ZoneOffset.UTC
        val today = java.time.LocalDate.of(2026, 12, 3)
        val at = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val prices = productShopPrices("custom:milk", stores,
            listOf(StoreProduct("store-a", "custom:milk", 13500L, updatedAt = at)), emptyList())
        val points = productPriceChartPoints(emptyList(), prices, null, false, "piece", null,
            PricePeriod.MONTH, today, zone)
        assertEquals(listOf(ProductPricePoint(at, 13500L, "store-a", true, "catalog:store-a")), points)
    }

    @Test fun catalogPriceLabelsDistinguishStoredOfferFromLentaOverrideAndPurchase() {
        val lentaId = com.mok.buylist.data.lentaStoreId()
        val magnitId = com.mok.buylist.data.stableStoreId("Магнит")
        val key = "custom:" + com.mok.buylist.data.magnitCatalogId("123")
        val shops = stores + ShoppingStore(magnitId, "Магнит", updatedAt = 1L)
        val rows = productShopPrices(key, shops,
            listOf(StoreProduct(magnitId, key, 13499L, updatedAt = 200L),
                StoreProduct(lentaId, key, 13999L, updatedAt = 201L)),
            listOf(receipt(key, "store-a", 11999L, 100L), receipt(key, "store-b", null, 100L)))
        assertEquals(ProductShopPriceSource.SAVED, rows.first { it.storeId == magnitId }.source)
        assertEquals(false, rows.first { it.storeId == magnitId }.manual)
        assertEquals(ProductShopPriceSource.LENTA_OVERRIDE, rows.first { it.storeId == lentaId }.source)
        assertEquals(true, rows.first { it.storeId == lentaId }.manual)
        assertEquals(ProductShopPriceSource.PURCHASE, rows.first { it.storeId == "store-a" }.source)
        assertEquals(ProductShopPriceSource.UNKNOWN, rows.first { it.storeId == "store-b" }.source)
    }

    @Test fun selectedStoreWinsOverLentaIdentityAndUnknownPriceDoesNotBorrowOtherOffer() {
        val lenta = com.mok.buylist.data.lentaStoreId()
        val prices = listOf(ProductShopPrice(lenta, "Лента", 12900L),
            ProductShopPrice("store-a", "Лавка", 7900L),
            ProductShopPrice("store-b", "Супермаркет", null))
        assertEquals(7900L, displayShopPrice("lenta:100", prices, "store-a")?.priceKopecks)
        assertEquals("store-b", displayShopPrice("lenta:100", prices, "store-b")?.storeId)
        assertNull(displayShopPrice("lenta:100", prices, "store-b")?.priceKopecks)
        val index = ProductShopPriceIndex(stores, listOf(StoreProduct("store-a", "lenta:100", 7900L)), emptyList())
        val planned = index.prices("lenta:100", "store-b")
        assertNull(displayShopPrice("lenta:100", planned, "store-b")?.priceKopecks)
        assertEquals("store-b", displayShopPrice("lenta:100", planned, "store-b")?.storeId)
    }

    @Test fun deletedShopIsNotAnOfferEvenWithHistoricalPrice() {
        val deleted = stores.first().copy(deleted = true)
        val index = ProductShopPriceIndex(listOf(deleted, stores.last()),
            listOf(StoreProduct(deleted.id, "lenta:100", 7900L)),
            listOf(receipt("lenta:100", deleted.id, 7900L, 200)))
        assertEquals(emptyList<ProductShopPrice>(), index.prices("lenta:100", deleted.id))
    }

    @Test fun cheapestShopUsesKnownPricesAndCorrectShopLabel() {
        val rows = productShopPrices(
            "custom:milk", stores,
            listOf(StoreProduct("store-a", "custom:milk", 13500L),
                StoreProduct("store-b", "custom:milk", 11900L)),
            emptyList(),
        )
        assertEquals("Супермаркет", cheapestShopPrice(rows)?.storeName)
        assertEquals(11900L, cheapestShopPrice(rows)?.priceKopecks)
    }

    @Test fun purchaseHistoryShowsShopsWithoutExplicitAssociation() {
        val receipts = listOf(
            receipt("custom:milk", "store-a", 13900L, 100L),
            receipt("custom:milk", "store-a", 12900L, 200L),
            receipt("custom:milk", "store-b", null, 300L),
        )
        val rows = productShopPrices("custom:milk", stores, emptyList(), receipts)
        assertEquals(12900L, rows.first { it.storeId == "store-a" }.priceKopecks)
        assertNull(rows.first { it.storeId == "store-b" }.priceKopecks)
    }

    @Test fun manualCatalogPriceDoesNotGetOverwrittenByLatestPurchase() {
        val rows = productShopPrices("custom:milk", stores,
            listOf(StoreProduct("store-a", "custom:milk", 9900L, updatedAt = 200)),
            listOf(receipt("custom:milk", "store-a", 11900L, 300)),
        )
        assertEquals(9900L, rows.single().priceKopecks)
    }

    @Test fun barcodeAliasesCombineCrossCatalogPricesWithoutCombiningOtherGoods() {
        val receipts = listOf(
            receipt("lenta:100", "store-a", 11500L, 200L),
            receipt("custom:other", "store-b", 100L, 300L),
        )
        val rows = productShopPrices("custom:milk", stores, emptyList(), receipts,
            mapOf("custom:milk" to "lenta:100"))
        assertEquals(1, rows.size)
        assertEquals(11500L, rows.single().priceKopecks)
    }

    @Test fun deletedAssignmentsAreNotVisibleWithoutPurchases() {
        val rows = productShopPrices("custom:milk", stores,
            listOf(StoreProduct("store-a", "custom:milk", 9900L, deleted = true)),
            emptyList())
        assertEquals(emptyList<ProductShopPrice>(), rows)
    }

    @Test fun indexKeepsPricePriorityUnknownPricesAndAliasIsolation() {
        val index = ProductShopPriceIndex(
            stores,
            listOf(
                StoreProduct("store-a", "custom:milk", 13500L, updatedAt = 1),
                StoreProduct("store-a", "lenta:100", 11900L, updatedAt = 2),
                StoreProduct("store-b", "custom:milk", 1L, deleted = true),
            ),
            listOf(
                receipt("custom:milk", "store-a", 9000L, 300),
                receipt("lenta:100", "store-b", null, 400),
                receipt("custom:bread", "store-b", 5000L, 500),
            ),
            mapOf("custom:milk" to "lenta:100"),
        )
        val milk = index.prices("custom:milk")
        assertEquals(milk, index.prices("lenta:100"))
        assertEquals(11900L, milk.first { it.storeId == "store-a" }.priceKopecks)
        assertNull(milk.first { it.storeId == "store-b" }.priceKopecks)
        assertEquals(5000L, index.prices("custom:bread").single().priceKopecks)
        assertEquals(emptyList<ProductShopPrice>(), index.prices("custom:unknown"))
    }
    @org.junit.Test fun officialOutletQuoteWinsWithoutReplacingSavedOrPaidPrice() {
        val store = com.mok.buylist.data.ShoppingStore("magnit", "Магнит", updatedAt = 1L)
        val key = "custom:6d61676e-6974-8000-8000-00021cc5acef"
        val link = com.mok.buylist.data.StoreProduct(store.id, key, 13499, 10)
        val quote = com.mok.buylist.data.OutletPriceObservation("magnit", "992105", key, 20, 12999, true, "storefront")
        val prices = productShopPrices(key, listOf(store), listOf(link), emptyList(), magnitOffers = listOf(quote))
        assertEquals(12999L, prices.single().priceKopecks)
        assertEquals(ProductShopPriceSource.CATALOG, prices.single().source)
        assertEquals(20L, prices.single().catalogPriceAt)
        assertEquals(13499L, link.priceKopecks)
    }

    @Test fun cachedPricesAreScopedToIndexAndPreferredStore() {
        val aliases = mapOf("custom:milk" to "lenta:100")
        val first = ProductShopPriceIndex(stores, listOf(StoreProduct("store-a", "lenta:100", 100L)), emptyList(), aliases)
        val base = first.prices("custom:milk")
        org.junit.Assert.assertSame(base, first.prices("lenta:100"))
        assertEquals(listOf("store-a"), base.map { it.storeId })
        assertEquals(setOf("store-a", "store-b"), first.prices("lenta:100", "store-b").map { it.storeId }.toSet())
        org.junit.Assert.assertSame(base, first.prices("lenta:100"))
        val next = ProductShopPriceIndex(stores, listOf(StoreProduct("store-a", "lenta:100", 200L)), emptyList(), aliases)
        assertEquals(200L, next.prices("custom:milk").single().priceKopecks)
        assertEquals(100L, base.single().priceKopecks)
    }

    @Test fun unavailableSelectedStoreDoesNotFallBackToAnotherPrice() {
        val rows = listOf(ProductShopPrice("store-a", "Лавка", 10000L))
        assertNull(displayShopPrice("custom:milk", rows, "missing"))
        assertEquals(10000L, displayShopPrice("custom:milk", rows)?.priceKopecks)
    }


    @Test fun plannedStoreReusesComputedPricesWithoutChangingOtherOffers() {
        val key = "custom:milk"
        val index = ProductShopPriceIndex(stores + ShoppingStore("deleted", "Удалённый", updatedAt = 1, deleted = true),
            listOf(StoreProduct("store-a", key, 100L)), emptyList(),
            aliases = mapOf("store:old" to "store-a"))
        val base = index.prices(key)
        org.junit.Assert.assertSame(base, index.prices(key, "store-a"))
        org.junit.Assert.assertSame(base, index.prices(key, "old"))
        org.junit.Assert.assertSame(base, index.prices(key, "deleted"))
        org.junit.Assert.assertSame(base, index.prices(key, "missing"))
        val extended = index.prices(key, "store-b")
        org.junit.Assert.assertSame(base.single(), extended.first { it.storeId == "store-a" })
        assertNull(extended.first { it.storeId == "store-b" }.priceKopecks)
        assertEquals(ProductShopPriceSource.UNKNOWN, extended.first { it.storeId == "store-b" }.source)
        org.junit.Assert.assertSame(base, index.prices(key))
    }
}
