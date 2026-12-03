package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test

class MagnitCatalogTest {
    @Test fun refreshUsesArticleAndFullNameWithoutSubstitutingAnotherProduct() = kotlinx.coroutines.runBlocking {
        val expected = MagnitProduct("12345", "Апельсины весовые", 13499L, null, true, "", 10)
        val wrong = expected.copy(externalId = "54321", priceKopecks = 9999L)
        val queries = mutableListOf<Pair<String, Int>>()
        val found = findMagnitRefreshProduct(expected.externalId, expected.name) { query, offset ->
            queries += query to offset
            MagnitSearchPage(if (query == expected.externalId) listOf(wrong) else listOf(wrong, expected), false)
        }
        assertEquals(expected, found)
        assertEquals(listOf("12345" to 0, "Апельсины весовые" to 0), queries)
        assertNull(findMagnitRefreshProduct(expected.externalId, expected.name) { _, _ ->
            MagnitSearchPage(listOf(wrong), false)
        })
    }

    @Test fun refreshArticleSurvivesRedirectButRejectsAmbiguousIdentity() {
        val source = customKey(magnitCatalogId("12345"))
        val target = "custom:merged"
        assertEquals("12345", magnitArticleForProduct(source))
        assertEquals("12345", magnitArticleForProduct(target, mapOf(source to target)))
        assertNull(magnitArticleForProduct(target))
        assertNull(magnitArticleForProduct(target, mapOf(source to target, customKey(magnitCatalogId("54321")) to target)))
    }

    @Test fun exactExternalIdentityIsStableAndReversible() {
        val id = magnitCatalogId("1000334343")
        assertEquals("1000334343", magnitExternalId(id))
        assertEquals(id, magnitCatalogId("1000334343"))
        assertNotEquals(id, magnitCatalogId("1000334344"))
        assertNull(magnitExternalId("00000000-0000-4000-8000-000000000001"))
        assertEquals(8, java.util.UUID.fromString(id).version())
    }

    @Test fun parsesActualShapeWithoutInventingBarcodeOrPrice() {
        val image = "https://images-foodtech.magnit.ru/example.webp"
        val page = parseMagnitSearch("""{"items":[
            {"productId":"1000334343","name":"Колбаса 350г","storeCode":"992105","price":13999,
            "promotion":{"oldPrice":22999},"weighted":{"isWeighted":false},
            "gallery":[{"type":"IMAGE","url":"https://other.invalid/example.webp"},{"type":"IMAGE","url":"$image"}],"quantity":8},
            {"productId":"1000334344","name":"Томаты","price":4500,"weighted":{"isWeighted":true,"unitPrice":18999}},
            {"productId":"1000334345","name":"Весовой товар","price":4200,"weighted":{"isWeighted":true}}
        ]}""")
        assertEquals(3, page.products.size)
        assertEquals(13999L, page.products[0].priceKopecks)
        assertEquals(22999L, page.products[0].oldPriceKopecks)
        assertEquals(image, page.products[0].image)
        assertEquals(18999L, page.products[1].priceKopecks)
        assertNull(page.products[2].priceKopecks)
        assertFalse(page.hasMore)
    }

    @Test(expected = IllegalStateException::class)
    fun rejectsAnotherStore() {
        parseMagnitSearch("""{"items":[{"productId":"1","name":"Хлеб","storeCode":"9","weighted":{"isWeighted":false}}]}""")
    }

    @Test fun parsesActiveFamilyStoresAndPreservesLeadingZeros() {
        val page = parseMagnitStores("""{"data":[
            {"address":"ул. Баумана, 16","externalId":{"owner":"OWNER_MAGNIT","storeCode":"991206"},"isActive":true,"status":"STATUS_ACTIVE","storeTypeV2":"GM"},
            {"address":"ул. Воинов-интернационалистов, 20","externalId":{"owner":"OWNER_MAGNIT","storeCode":"992105"},"isActive":true,"status":"STATUS_ACTIVE","storeTypeV2":"GM"},
            {"address":"Другой адрес","externalId":{"owner":"OWNER_MAGNIT","storeCode":"099735"},"isActive":true,"status":"STATUS_ACTIVE","storeTypeV2":"GM"},
            {"address":"Закрыт","externalId":{"owner":"OWNER_MAGNIT","storeCode":"3"},"isActive":false,"status":"STATUS_ACTIVE","storeTypeV2":"GM"},
            {"address":"Другой формат","externalId":{"owner":"OWNER_MAGNIT","storeCode":"4"},"isActive":true,"status":"STATUS_ACTIVE","storeTypeV2":"MM"}
        ],"totalCount":5}""")
        assertEquals(listOf("991206", "992105", "099735"), page.stores.map { it.code })
        assertEquals(5, page.receivedCount)
        assertEquals(5, page.totalCount)
    }

    @Test fun selectedStoreIsUsedForResponseValidation() {
        val raw = """{"items":[{"productId":"1","name":"Хлеб","storeCode":"991206","price":2999,"weighted":{"isWeighted":false}}]}"""
        assertEquals(2999L, parseMagnitSearch(raw, "991206").products.single().priceKopecks)
        assertTrue(runCatching { parseMagnitSearch(raw, "992105") }.isFailure)
    }

    @Test fun defaultsAndDisabledProvidersNeverRequestExtraStores() {
        val settings = CatalogSearchOptions()
        assertEquals(CatalogSearchSource.LENTA, settings.defaultSource())
        assertFalse(settings.allStores)
        assertFalse(settings.comparePrices)
        assertFalse(settings.usesMagnit(settings.defaultSource()))
        assertEquals(CatalogSearchSource.ALL, settings.copy(allStores = true).defaultSource())
        assertEquals(CatalogSearchSource.MAGNIT, settings.copy(lentaEnabled = false).defaultSource())
        assertEquals(CatalogSearchSource.LOCAL, settings.copy(lentaEnabled = false, magnitEnabled = false).defaultSource())
    }
}
