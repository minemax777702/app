package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test

class PerekrestokCatalogTest {
    @Test fun retailPricesAndUnits() {
        val page = parsePerekrestokSearch("""{"products":[
            {"plu":4301347,"name":"Вязанка Докторская, 370г","uom":"шт","package_quantity":"370 г","prices":{"regular":"349.99","discount":"199.99"}},
            {"plu":3035251,"name":"Ближние Горки","uom":"кг","price_unit_label":"кг","prices":{"regular":"959.99","discount":"549.9"}},
            {"plu":4286599,"name":"Верона","uom":"шт","prices":{"regular":"219.99","discount":null},"promo":{"n_plus_m":{"units_to_activate":1,"units_to_add":1}}}
        ]}""")
        assertEquals(3, page.products.size)
        assertEquals(19999L, page.products[0].priceKopecks)
        assertEquals(34999L, page.products[0].oldPriceKopecks)
        assertFalse(page.products[0].isWeighted)
        assertEquals(54990L, page.products[1].priceKopecks)
        assertTrue(page.products[1].isWeighted)
        assertEquals(21999L, page.products[2].priceKopecks)
        assertFalse(page.hasMore)
        assertNotEquals(magnitCatalogId("4301347"), page.products[0].catalogId)
    }

    @Test fun noResultsAreNotErrors() {
        assertTrue(parsePerekrestokSearch("""{"products":[]}""").products.isEmpty())
    }

    @Test(expected = IllegalStateException::class)
    fun invalidCatalogIsNotAnEmptyResult() {
        parsePerekrestokSearch("""{"error":"forbidden"}""")
    }
}
