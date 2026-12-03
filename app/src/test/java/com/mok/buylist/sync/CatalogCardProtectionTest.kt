package com.mok.buylist.sync

import com.mok.buylist.data.CustomProduct
import com.mok.buylist.data.CustomProductBarcode
import com.mok.buylist.data.StoreProduct
import org.junit.Assert.*
import org.junit.Test

class CatalogCardProtectionTest {
    @Test fun adminNameWinsWithoutDiscardingNewEstimateOrStorePrice() {
        val card = CustomProduct("id", "Исправленное название", updatedAt = 100L, estimatedPriceKopecks = 11999L)
        val server = Snapshot(customProducts = listOf(card))
        val local = Snapshot(customProducts = listOf(card.copy(name = "Старое название", updatedAt = 900L,
            estimatedPriceKopecks = 13499L, isWeighted = true)),
            storeProducts = listOf(StoreProduct("shop", "custom:id", 13499L, updatedAt = 900L)))
        val protection = CatalogCardProtection(server, mapOf("custom:id" to setOf("name")))
        val merged = protection.apply(SharedCatalog.merge(server, local))
        assertEquals("Исправленное название", merged.customProducts.single().name)
        assertEquals(13499L, merged.customProducts.single().estimatedPriceKopecks)
        assertTrue(merged.customProducts.single().isWeighted)
        assertEquals(local.storeProducts, merged.storeProducts)
        assertEquals(900L, merged.customProducts.single().updatedAt)
        assertEquals(merged, protection.apply(merged))
    }

    @Test fun protectedBarcodesCannotBeResurrectedByNewerOfflineEdit() {
        val id = "id"
        val original = CustomProduct(id, "Товар", barcode = "4601234567893", updatedAt = 10L)
        val removed = CustomProductBarcode(id, original.barcode, 20L, deleted = true)
        val server = Snapshot(customProducts = listOf(original.copy(barcode = "", updatedAt = 20L)),
            customProductBarcodes = listOf(removed))
        val local = Snapshot(customProducts = listOf(original.copy(updatedAt = 900L)),
            customProductBarcodes = listOf(removed.copy(updatedAt = 900L, deleted = false)))
        val protection = CatalogCardProtection(server, mapOf("custom:id" to setOf("barcodes")))
        val merged = protection.apply(SharedCatalog.merge(server, local))
        assertEquals("", merged.customProducts.single().barcode)
        assertEquals(listOf(removed), merged.customProductBarcodes)
    }
}
