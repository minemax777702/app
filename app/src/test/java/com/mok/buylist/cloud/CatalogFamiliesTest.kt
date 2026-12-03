package com.mok.buylist.cloud

import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.*

class CatalogFamiliesTest {
    @Test fun queuedConfirmationNeverOverridesServerExclusion() {
        val server = CatalogFamilyState(12, mapOf("family:a" to setOf("a","b")), setOf("c"))
        val visible = server.withPending(listOf(setOf("b","c"), setOf("b","d")))
        assertEquals(mapOf("family:a" to setOf("a","b","d")), visible.groups)
        assertEquals(setOf("c"), visible.excluded)
        assertEquals(server, decodeCatalogFamilies(Json.parseToJsonElement(encodeCatalogFamilies(server)).jsonObject))
    }

    @Test fun pendingUnionIsStableAndQueueRoundTrips() {
        val pending = listOf(setOf("a","b"), setOf("b","c"))
        assertEquals(pending, decodePendingFamilies(encodePendingFamilies(pending)))
        val first = CatalogFamilyState().withPending(pending)
        assertEquals(setOf("a","b","c"), first.groups.values.single())
        assertEquals(first, CatalogFamilyState().withPending(pending))
    }
}
