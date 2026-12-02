package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test

class MagnitCatalogTest {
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
