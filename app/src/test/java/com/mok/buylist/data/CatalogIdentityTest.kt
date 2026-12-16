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

    @Test fun equivalentGtinRepresentationsShareOneIdentity() {
        val lenta = listOf(LentaProduct(7, "Молоко", "", "", "", "", b, ""))
        val own = CustomProduct("own", "Молоко", "0$b", 10)
        val ids = sharedCatalogIdentities(lenta, listOf(own), emptyList(), emptyList())
        assertEquals("lenta:7", ids["custom:own"])
        val deleted = listOf(CustomProductBarcode("own", b, deleted = true))
        assertEquals("custom:own", sharedCatalogIdentities(lenta, listOf(own), emptyList(), deleted)["custom:own"])
    }

    @Test fun transitiveConflictDoesNotArbitrarilyPickOneProviderArticle() {
        val lenta = listOf(
            LentaProduct(7, "Первый", "", "", "", "", a, ""),
            LentaProduct(8, "Второй", "", "", "", "", c, "")
        )
        val custom = listOf(CustomProduct("x", "Первый", a, 10), CustomProduct("y", "Второй", c, 10))
        val aliases = listOf(CustomProductBarcode("x", b), CustomProductBarcode("y", b))
        val identities = sharedCatalogIdentities(lenta, custom, emptyList(), aliases)
        assertEquals(mapOf("lenta:7" to "lenta:7", "lenta:8" to "lenta:8",
            "custom:x" to "custom:x", "custom:y" to "custom:y"), identities)
        assertEquals(identities, sharedCatalogIdentities(lenta.reversed(), custom.reversed(), emptyList(), aliases.reversed()))
    }

    @Test fun conflictingSaleUnitsAndRestrictedLabelsAreNotGlobalIdentities() {
        val weighted = LentaProduct(7, "Товар", "", "", "", "", a, "", isWeighted = true)
        val piece = CustomProduct("own", "Товар", a, 10, isWeighted = false)
        assertEquals("custom:own", sharedCatalogIdentities(listOf(weighted), listOf(piece),
            emptyList(), emptyList())["custom:own"])

        val restricted = "2441111003388"
        val first = weighted.copy(ean = restricted)
        val second = piece.copy(barcode = restricted, isWeighted = true)
        assertEquals("custom:own", sharedCatalogIdentities(listOf(first), listOf(second),
            emptyList(), emptyList())["custom:own"])
    }

    @Test fun receiptOnlyWeightedCardResolvesToUniqueProviderWithinItsChain() {
        val receipt = CustomProduct("1bfcd6f4-a037-37af-b2bb-3b7ff6d67d7c", "БАНАНЫ 1кг", updatedAt = 1, isWeighted = true)
        val magnit = CustomProduct(magnitCatalogId("123"), "Бананы", updatedAt = 2, isWeighted = true)
        val lenta = LentaProduct(7, "Бананы, весовые", "", "", "", "", "", "", isWeighted = true)
        val shop = ShoppingStore(stableStoreId("Магнит"), "Магнит", updatedAt = 1)
        val links = listOf(StoreProduct(shop.id, customKey(receipt.id)), StoreProduct(shop.id, customKey(magnit.id)))
        val ids = receiptAwareCatalogIdentities(listOf(lenta), listOf(receipt, magnit), emptyList(), emptyList(), emptyMap(), links, listOf(shop))
        assertEquals("lenta:7", ids[customKey(receipt.id)])
        assertEquals("lenta:7", ids[customKey(magnit.id)])
        assertEquals("lenta:7", ids["lenta:7"])
        val second = magnit.copy(id = magnitCatalogId("124"))
        val ambiguous = receiptAwareCatalogIdentities(listOf(lenta), listOf(receipt, magnit, second), emptyList(), emptyList(), emptyMap(),
            links + StoreProduct(shop.id, customKey(second.id)), listOf(shop))
        assertEquals(customKey(receipt.id), ambiguous[customKey(receipt.id)])
    }

    @Test fun allWeightedReceiptLabelsResolveAndArchiveNamesUseProviderWithoutChangingEvents() {
        val pairs = listOf("ГРУШИ Китайские 1кг" to "Груши китайские", "БАНАНЫ 1кг" to "Бананы",
            "ЯБЛОКИ Гала 1кг" to "Яблоки Гала", "ЯБЛОКИ Смиренко 1кг" to "Яблоки Смиренко",
            "ВИНОГРАД Кишмиш белый 1кг" to "Виноград белый Кишмиш", "КАПУСТА 1кг" to "Капуста")
        val shop = ShoppingStore(stableStoreId("Магнит"), "Магнит", updatedAt = 1)
        val receipts = pairs.map { (raw, _) ->
            CustomProduct(java.util.UUID.nameUUIDFromBytes(raw.toByteArray()).toString(), raw, updatedAt = 1, isWeighted = true)
        }
        val official = pairs.mapIndexed { index, (_, title) ->
            CustomProduct(magnitCatalogId((index + 100).toString()), title, updatedAt = 2, isWeighted = true)
        }
        val all = receipts + official
        val links = all.map { StoreProduct(shop.id, customKey(it.id)) }
        val ids = receiptAwareCatalogIdentities(emptyList(), all, emptyList(), emptyList(), emptyMap(), links, listOf(shop))
        val names = catalogDisplayNames(emptyList(), all, ids, emptyMap())
        receipts.zip(official).forEach { (receipt, provider) ->
            assertEquals(customKey(provider.id), ids[customKey(receipt.id)])
            assertEquals(provider.name, names[customKey(receipt.id)])
        }
        val event = PurchaseEvent("purchase", null, receipts.first().name, 12345, "receipt",
            1, 100, "", "", "", 0, weightGrams = 750, customProductId = receipts.first().id, storeId = shop.id)
        val original = ArchivedList(completedAt = 100, itemCount = 1, items = event.name,
            purchaseEvents = encodePurchaseEvent(event))
        val display = archiveWithCatalogNames(original, names)
        assertEquals(official.first().name, display.names.single())
        assertEquals(original.purchaseEvents, display.purchaseEvents)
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
        assertEquals("lenta:7", ids[customKey(magnit.id)])
    }

    @Test fun crossChainWeightedIdentityDoesNotJoinDifferentSortsOrAmbiguousArticles() {
        val shop = ShoppingStore(stableStoreId("Магнит"), "Магнит", updatedAt = 1)
        val magnit = CustomProduct(magnitCatalogId("123"), "Яблоки Гала", updatedAt = 1, isWeighted = true)
        val lenta = LentaProduct(7, "Яблоки Симиренко", "", "", "", "", "", "", isWeighted = true)
        val links = listOf(StoreProduct(shop.id, customKey(magnit.id)))
        val ids = receiptAwareCatalogIdentities(listOf(lenta), listOf(magnit), emptyList(), emptyList(), emptyMap(), links, listOf(shop))
        assertEquals(customKey(magnit.id), ids[customKey(magnit.id)])
        val same = lenta.copy(name = "Яблоки Гала, весовые")
        val ambiguous = receiptAwareCatalogIdentities(listOf(same, same.copy(id = 8)), listOf(magnit), emptyList(), emptyList(),
            emptyMap(), links, listOf(shop))
        assertEquals(customKey(magnit.id), ambiguous[customKey(magnit.id)])
    }
    @Test fun crossChainPackagedSourCreamMatchesOnlySamePackAndFat() {
        val shop = ShoppingStore(stableStoreId("Магнит"), "Магнит", updatedAt = 1)
        val magnit = CustomProduct(magnitCatalogId("123"), "Сметана Простоквашино 15% 300г", updatedAt = 1)
        val lenta = LentaProduct(7, "Сметана ПРОСТОКВАШИНО 15%, без змж, 300г", "", "", "", "", "", "", isWeighted = false)
        val links = listOf(StoreProduct(shop.id, customKey(magnit.id)))
        fun identity(products: List<LentaProduct>) = receiptAwareCatalogIdentities(products, listOf(magnit),
            emptyList(), emptyList(), emptyMap(), links, listOf(shop))[customKey(magnit.id)]
        assertEquals("lenta:7", identity(listOf(lenta)))
        assertEquals(customKey(magnit.id), identity(listOf(lenta.copy(name = lenta.name.replace("300г", "400г")))))
        assertEquals(customKey(magnit.id), identity(listOf(lenta.copy(name = lenta.name.replace("15%", "20%")))))
        assertEquals(customKey(magnit.id), identity(listOf(lenta, lenta.copy(id = 8))))
    }
    @Test fun matchingPackagedProductsRetainDifferentBarcodesAndResolveBothToOneCard() {
        val shop = ShoppingStore(stableStoreId("Магнит"), "Магнит", updatedAt = 1)
        val magnit = CustomProduct(magnitCatalogId("123"), "Сметана Простоквашино 15% 300г", b, 1)
        val lenta = LentaProduct(7, "Сметана Простоквашино 15%, без змж, 300г", "", "", "", "", a, "", isWeighted = false)
        val links = listOf(StoreProduct(shop.id, customKey(magnit.id)))
        val ids = receiptAwareCatalogIdentities(listOf(lenta), listOf(magnit), emptyList(), emptyList(), emptyMap(), links, listOf(shop))
        val index = CatalogBarcodeIndex(listOf(magnit), listOf(lenta), emptyList(), emptyList())
        assertEquals("lenta:7", uniqueBarcodeProductKey(index.exact(a), ids))
        assertEquals("lenta:7", uniqueBarcodeProductKey(index.exact(b), ids))
        val same = magnit.copy(barcode = a)
        val sameIds = receiptAwareCatalogIdentities(listOf(lenta), listOf(same), emptyList(), emptyList(), emptyMap(), links, listOf(shop))
        assertEquals("lenta:7", sameIds[customKey(same.id)])
    }
    @Test fun crossChainHamManufacturerAliasRequiresSamePack() {
        val shop = ShoppingStore(stableStoreId("Магнит"), "Магнит", updatedAt = 1)
        val magnit = CustomProduct(magnitCatalogId("123"), "Ветчина Алексеевская 400г", updatedAt = 1)
        val lenta = LentaProduct(7, "Ветчина ЙОЛА Алексеевская, 400г", "", "", "", "", "", "", isWeighted = false)
        val links = listOf(StoreProduct(shop.id, customKey(magnit.id)))
        fun identity(products: List<LentaProduct>) = receiptAwareCatalogIdentities(products, listOf(magnit),
            emptyList(), emptyList(), emptyMap(), links, listOf(shop))[customKey(magnit.id)]
        assertEquals("lenta:7", identity(listOf(lenta)))
        assertEquals(customKey(magnit.id), identity(listOf(lenta.copy(name = lenta.name.replace("400г", "500г")))))
        assertEquals(customKey(magnit.id), identity(listOf(lenta.copy(name = lenta.name.replace("ЙОЛА", "Другой бренд")))))
        assertEquals(customKey(magnit.id), identity(listOf(lenta, lenta.copy(id = 8))))
    }
    @Test fun crossChainSnickersSuperRequiresSamePackAndVariant() {
        val shop = ShoppingStore(stableStoreId("Магнит"), "Магнит", updatedAt = 1)
        val magnit = CustomProduct(magnitCatalogId("123"), "Шоколадный батончик с карамелью арахисом и нугой Snickers Super 80г в ассортименте", updatedAt = 1)
        val lenta = LentaProduct(7, "Шоколадные батончики SNICKERS Super, 80г", "", "", "", "", "", "", isWeighted = false)
        val links = listOf(StoreProduct(shop.id, customKey(magnit.id)))
        fun identity(products: List<LentaProduct>) = receiptAwareCatalogIdentities(products, listOf(magnit),
            emptyList(), emptyList(), emptyMap(), links, listOf(shop))[customKey(magnit.id)]
        assertEquals("lenta:7", identity(listOf(lenta)))
        assertEquals(customKey(magnit.id), identity(listOf(lenta.copy(name = lenta.name.replace("80г", "90г")))))
        assertEquals(customKey(magnit.id), identity(listOf(lenta.copy(name = lenta.name.replace("Super", "White")))))
        assertEquals(customKey(magnit.id), identity(listOf(lenta, lenta.copy(id = 8))))
    }
}
