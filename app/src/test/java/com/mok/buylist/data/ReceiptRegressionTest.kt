package com.mok.buylist.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Anonymized purchase fixture: Lenta, 2026-11-29. Prices in kopecks. */
class ReceiptRegressionTest {
    @Test fun correctionPreservesPurchaseIdentityAndUsesPaidPriceAndQuantity() {
        val item = ShoppingItem(name = "Корм SHEBA", productId = 680702L)
        val product = LentaProduct(680702L, item.name, "", "75г", "34.99", "card", "", "address")
        val original = purchaseEvent(item, product, 10L, "buyer", storeId = lentaStoreId())
        val before = checkNotNull(decodePurchaseEvent(original))
        val amended = checkNotNull(amendPurchaseEvent(original, 3315L, lentaStoreId(), 20L, quantity = 2))
        val after = checkNotNull(decodePurchaseEvent(amended))
        assertEquals(before.id, after.id)
        assertEquals(before.boughtAt, after.boughtAt)
        assertEquals(2, after.quantity)
        assertEquals(3315L, after.unitPrice)
        assertEquals(6630L, calculateShoppingTotals(listOf(PricedLine(after.quantity, true, after.unitPrice))).total.kopecks)
        assertEquals("34.99", product.price)
        assertNull(amendPurchaseEvent(original, 3315L, lentaStoreId(), 20L, quantity = 0))
        assertNull(amendPurchaseEvent(original, 3315L, lentaStoreId(), 20L, weightGrams = 832))

        val shrimp = ShoppingItem(name = "Креветки", productId = 664884L, weightGrams = 832)
        val old = purchaseEvent(shrimp, null, 10L, "buyer", priceOverride = 74999L)
        val corrected = checkNotNull(decodePurchaseEvent(checkNotNull(
            amendPurchaseEvent(old, 48900L, lentaStoreId(), 20L, weightGrams = 832))))
        assertEquals(40685L, priceForWeight(checkNotNull(corrected.unitPrice), checkNotNull(corrected.weightGrams)))
    }

    @Test fun realReceiptWeightLinesRoundToPaidKopecks() {
        assertEquals(2729L, priceForWeight(4999, 546))
        assertEquals(52733L, priceForWeight(50999, 1034))
        assertEquals(40685L, priceForWeight(48900, 832))
        assertEquals(1447L, priceForWeight(2699, 536))
        assertEquals(2772L, priceForWeight(6999, 396))
    }

    @Test fun fixedPackageMassDoesNotBecomePurchasedWeight() {
        val pieceProducts = listOf(
            LentaProduct(1, "Слойка с говядиной и сыром", "", "110г", "59.99", "", "", "", isWeighted = false),
            LentaProduct(2, "Хлеб Чиабатта пшеничная на закваске", "", "250г", "74.99", "", "", "", isWeighted = false),
            LentaProduct(3, "Лук зеленый свежий", "", "100г", "79.99", "", "", "", isWeighted = false),
        )
        val quantities = listOf(2, 1, 1)
        val lines = pieceProducts.mapIndexed { index, product ->
            val item = ShoppingItem(name = product.name, productId = product.id, quantity = quantities[index])
            val event = checkNotNull(decodePurchaseEvent(purchaseEvent(item, product, 1L, "buyer")))
            assertNull(event.weightGrams)
            assertEquals(quantities[index], event.quantity)
            PricedLine(event.quantity, true, event.unitPrice, event.weightGrams)
        }
        assertEquals(PartialAmount(27496L, 3, 0), calculateShoppingTotals(lines).total)
    }

    @Test fun realReceiptMixedUnitsAndRepeatedProductsMatchTotal() {
        fun piece(price: Long, quantity: Int = 1) = PricedLine(quantity, true, price)
        fun weight(price: Long, grams: Int) = PricedLine(1, true, price, grams)
        val lines = listOf(
            piece(8499), piece(27999), piece(7999), piece(11999), piece(22105),
            weight(4999, 546), weight(50999, 1034), weight(48900, 832), weight(2699, 536),
            piece(8499), piece(3999, 4), weight(6999, 396),
            piece(24999), piece(12999), piece(16953), piece(15476), piece(17999),
            piece(3299), piece(6499), piece(29999), piece(17999), piece(6999),
            piece(4499, 2), piece(4499), piece(18999), piece(19999), piece(14734),
            piece(3168), piece(5305), piece(6299), piece(7999), piece(5999, 2),
            piece(19999), piece(4599), piece(7499), piece(26999),
            // SHEBA: rabbit/turkey, trout/shrimp, veal, beef, duck/liver, salmon, salmon/peas.
            piece(3314, 2), piece(3314, 2), piece(3315, 2), piece(3315, 2),
            piece(3314, 2), piece(3315, 2), piece(3314, 2),
        )
        val totals = calculateShoppingTotals(lines)
        assertEquals(PartialAmount(564179L, 43, 0), totals.total)
        assertEquals(PartialAmount(0L, 0, 0), totals.remaining)
    }
}
