package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test

class ReceiptNormalizationQueueTest {
    @Test fun retryStateSurvivesSerializationAndBackoffIsBounded() {
        val first = ReceiptNormalizationAttempt(0, 1000, 1000).retry(1000)
        val restored = ReceiptNormalizationAttempt.decode(first.encode())!!
        assertEquals(first, restored)
        assertFalse(restored.due(60999))
        assertTrue(restored.due(61000))
        var state = restored
        repeat(30) { state = state.retry(state.nextAt) }
        assertEquals(NORMALIZATION_MAX_RETRY_MS, state.nextAt - state.updatedAt)
        assertTrue(state.due(state.updatedAt - 1))
    }

    @Test fun attemptsAreBoundToProductRevisionAndProviderScope() {
        val product = CustomProduct("id", "Яблоки", updatedAt = 10, isWeighted = true)
        val original = receiptNormalizationKey(product, "magnit", "992105")
        assertEquals(original, receiptNormalizationKey(product, "magnit", "992105"))
        assertNotEquals(original, receiptNormalizationKey(product.copy(updatedAt = 11), "magnit", "992105"))
        assertNotEquals(original, receiptNormalizationKey(product, "magnit", "992106"))
        assertNotEquals(original, receiptNormalizationKey(product, "lenta", "992105"))
        assertNull(ReceiptNormalizationAttempt.decode("invalid"))
    }

    @Test fun outletThrottleIsSeparateFromCardAttemptAndOtherOutlets() {
        val product = CustomProduct("id", "Яблоки", updatedAt = 10)
        val first = receiptNormalizationScopeKey("magnit", "992105")
        assertEquals(first, receiptNormalizationScopeKey("magnit", "992105"))
        assertNotEquals(first, receiptNormalizationScopeKey("magnit", "992106"))
        assertNotEquals(first, receiptNormalizationScopeKey("lenta", "992105"))
        assertNotEquals(first, receiptNormalizationKey(product, "magnit", "992105"))
        val throttle = ReceiptNormalizationAttempt(0, 1000 + NORMALIZATION_SCOPE_INTERVAL_MS, 1000)
        assertFalse(throttle.due(1000 + NORMALIZATION_SCOPE_INTERVAL_MS - 1))
        assertTrue(throttle.due(1000 + NORMALIZATION_SCOPE_INTERVAL_MS))
        assertEquals(throttle, ReceiptNormalizationAttempt.decode(throttle.encode()))
    }

}
