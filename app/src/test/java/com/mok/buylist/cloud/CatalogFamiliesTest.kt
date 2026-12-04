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

    @Test fun legacyGroupsAreQueuedOnceAndNeverOverrideExclusions() {
        val old = mapOf("family:a" to setOf("a","b"), "family:b" to setOf("c","d"),
            "family:c" to setOf("e","f"), "family:d" to setOf("g","h"))
        val available = setOf("a","b","c","d","e","f","g")
        val server = CatalogFamilyState(12, mapOf("family:server" to setOf("e","f")), setOf("c"))
        val plan = planLegacyFamilyImport(old, available, emptySet(), server, emptyList(), emptySet())
        assertEquals(listOf(setOf("a","b")), plan.pending)
        assertEquals(3, plan.processed.size)
        val later = planLegacyFamilyImport(old, available, emptySet(), CatalogFamilyState(13),
            emptyList(), plan.processed)
        assertTrue(later.pending.isEmpty())
        val recovered = planLegacyFamilyImport(old, available + "h", emptySet(), server, emptyList(), plan.processed)
        assertEquals(listOf(setOf("g","h")), recovered.pending)
    }

    @Test fun pendingUnionIsStableAndQueueRoundTrips() {
        val pending = listOf(setOf("a","b"), setOf("b","c"))
        assertEquals(pending, decodePendingFamilies(encodePendingFamilies(pending)))
        val first = CatalogFamilyState().withPending(pending)
        assertEquals(setOf("a","b","c"), first.groups.values.single())
        assertEquals(first, CatalogFamilyState().withPending(pending))
    }
    @Test fun familyMetadataSurvivesCacheAndRejectsPendingCombination() {
        val state = CatalogFamilyState(1, mapOf("family:a" to setOf("a", "b")),
            titles = mapOf("family:a" to "Название"), rejected = setOf(setOf("a", "c")))
        assertEquals(state, decodeCatalogFamilies(kotlinx.serialization.json.Json.parseToJsonElement(encodeCatalogFamilies(state)).let { it as kotlinx.serialization.json.JsonObject }))
        assertEquals(state.groups, state.withPending(listOf(setOf("a", "c"))).groups)
        assertTrue(state.withPending(listOf(setOf("c", "d"))).groups.values.any { it == setOf("c", "d") })
    }
    @Test fun personalRejectionsDoNotChangeConfirmedGroupsAndSurviveOfflineCache() {
        val server = CatalogFamilyState(12, mapOf("family:a" to setOf("a", "b")),
            personalRejected = setOf(setOf("a", "c")), canUndo = true,
            covers = mapOf("family:a" to "a"), variantTitles = mapOf("b" to "Вариант Б"))
        val state = CatalogFamilyAccountState("user", server, listOf(setOf("a", "c")),
            pendingRejections = listOf(setOf("c", "d")))
        assertEquals(setOf(setOf("a", "c"), setOf("c", "d")), state.visible.personalRejected)
        assertEquals(setOf("a", "b", "c"), state.visible.groups.values.single())
        assertEquals(server, decodeCatalogFamilies(Json.parseToJsonElement(encodeCatalogFamilies(server)).jsonObject))
    }
}
