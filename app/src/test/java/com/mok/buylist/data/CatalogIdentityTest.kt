package com.mok.buylist.data

import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogIdentityTest {
    private val a = "4601234567893"
    private val b = "4607078115610"
    private val c = "4607078115627"

    @Test fun sameBarcodeAcrossCatalogsProducesOneStableKey() {
        val lenta = listOf(LentaProduct(7, "Яйца", "", "", "", "", a, ""))
        val custom = listOf(CustomProduct("own", "Яйца 10 шт", a, 10))
        val identity = sharedCatalogIdentities(lenta, custom, emptyList(), emptyList())
        assertEquals("lenta:7", identity["lenta:7"])
        assertEquals("lenta:7", identity["custom:own"])
    }

    @Test fun multipleBarcodesJoinTransitivelyAndRemovalUnlinks() {
        val lenta = listOf(LentaProduct(7, "Яйца", "", "", "", "", a, ""))
        val custom = listOf(CustomProduct("own", "Яйца", "", 10))
        val aliases = listOf(CustomProductBarcode("own", b), CustomProductBarcode("own", a))
        val joined = sharedCatalogIdentities(lenta, custom, emptyList(), aliases)
        assertEquals("lenta:7", joined["custom:own"])
        val separated = sharedCatalogIdentities(lenta, custom, emptyList(),
            aliases.map { if (it.code == a) it.copy(updatedAt = 11, deleted = true) else it })
        assertEquals("custom:own", separated["custom:own"])
    }

    @Test fun conflictingLentaProductsAreNeverJoinedThroughCustomAliases() {
        val lenta = listOf(
            LentaProduct(11, "Яйца 10", "", "", "", "", a, ""),
            LentaProduct(12, "Яйца 20", "", "", "", "", c, ""))
        val custom = listOf(CustomProduct("own", "Яйца", "", 10))
        val aliases = listOf(CustomProductBarcode("own", a), CustomProductBarcode("own", c))
        val ids = sharedCatalogIdentities(lenta, custom, emptyList(), aliases)
        assertEquals("lenta:11", ids["lenta:11"])
        assertEquals("lenta:12", ids["lenta:12"])
        assertEquals("custom:own", ids["custom:own"])
        assertEquals(ids, sharedCatalogIdentities(lenta.reversed(), custom, emptyList(), aliases.reversed()))
    }

    @Test fun duplicateLentaBarcodeDoesNotMergeCatalogEntries() {
        val lenta = listOf(LentaProduct(7, "Первый", "", "", "", "", a, ""),
            LentaProduct(8, "Второй", "", "", "", "", a, ""))
        val ids = sharedCatalogIdentities(lenta, emptyList(), emptyList(), emptyList())
        assertEquals("lenta:7", ids["lenta:7"])
        assertEquals("lenta:8", ids["lenta:8"])
    }

    @Test fun receiptOnlyWeightedCardResolvesToUniqueProviderWithinItsChain() {
        val receipt = CustomProduct("1bfcd6f4-a037-37af-b2bb-3b7ff6d67d7c", "БАНАНЫ 1кг", updatedAt = 1, isWeighted = true)
        val magnit = CustomProduct(magnitCatalogId("123"), "Бананы", updatedAt = 2, isWeighted = true)
        val lenta = LentaProduct(7, "Бананы, весовые", "", "", "", "", "", "", isWeighted = true)
        val shop = ShoppingStore(stableStoreId("Магнит"), "Магнит", updatedAt = 1)
        val links = listOf(StoreProduct(shop.id, customKey(receipt.id)), StoreProduct(shop.id, customKey(magnit.id)))
        val ids = receiptAwareCatalogIdentities(listOf(lenta), listOf(receipt, magnit), emptyList(), emptyList(), emptyMap(), links, listOf(shop))
        assertEquals(customKey(magnit.id), ids[customKey(receipt.id)])
        assertEquals("lenta:7", ids["lenta:7"])
        val second = magnit.copy(id = magnitCatalogId("124"))
        val ambiguous = receiptAwareCatalogIdentities(listOf(lenta), listOf(receipt, magnit, second), emptyList(), emptyList(), emptyMap(),
            links + StoreProduct(shop.id, customKey(second.id)), listOf(shop))
        assertEquals(customKey(receipt.id), ambiguous[customKey(receipt.id)])
    }

    @Test fun receiptAliasesDoNotOverrideManualPricesOrBarcodeClaims() {
        val receipt = CustomProduct("1bfcd6f4-a037-37af-b2bb-3b7ff6d67d7c", "БАНАНЫ 1кг", updatedAt = 1, isWeighted = true)
        val magnit = CustomProduct(magnitCatalogId("123"), "Бананы", updatedAt = 2, isWeighted = true)
        val shop = ShoppingStore(stableStoreId("Магнит"), "Магнит", updatedAt = 1)
        val links = listOf(StoreProduct(shop.id, customKey(receipt.id)), StoreProduct(shop.id, customKey(magnit.id)))
        val priced = receiptAwareCatalogIdentities(emptyList(), listOf(receipt, magnit), emptyList(), emptyList(), emptyMap(),
            listOf(links.first().copy(priceKopecks = 10000), links.last()), listOf(shop))
        assertEquals(customKey(receipt.id), priced[customKey(receipt.id)])
        val coded = receiptAwareCatalogIdentities(emptyList(), listOf(receipt, magnit), emptyList(), listOf(CustomProductBarcode(receipt.id, a)),
            emptyMap(), links, listOf(shop))
        assertEquals(customKey(receipt.id), coded[customKey(receipt.id)])
    }

    @Test fun receiptOnlyLentaCardUsesLentaArticleNotOtherChain() {
        val receipt = CustomProduct("9ae91055-be6d-368e-b270-8a321e3e0d71", "Мандарины Надоркотт вес", updatedAt = 1, isWeighted = true)
        val lenta = LentaProduct(7, "Мандарины Надоркотт, весовые", "", "", "", "", "", "", isWeighted = true)
        val magnit = CustomProduct(magnitCatalogId("123"), "Мандарины Надоркотт", updatedAt = 2, isWeighted = true)
        val lentaShop = ShoppingStore(lentaStoreId(), "Лента", updatedAt = 1)
        val magnitShop = ShoppingStore(stableStoreId("Магнит"), "Магнит", updatedAt = 1)
        val links = listOf(StoreProduct(lentaShop.id, customKey(receipt.id)), StoreProduct(magnitShop.id, customKey(magnit.id)))
        val ids = receiptAwareCatalogIdentities(listOf(lenta), listOf(receipt, magnit), emptyList(), emptyList(),
            emptyMap(), links, listOf(lentaShop, magnitShop))
        assertEquals("lenta:7", ids[customKey(receipt.id)])
        assertEquals(customKey(magnit.id), ids[customKey(magnit.id)])
    }
}
