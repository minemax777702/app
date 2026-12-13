package com.mok.buylist.ui

import com.mok.buylist.data.MagnitProduct
import com.mok.buylist.data.MagnitSearchPage
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class MagnitSearchControllerTest {
    private fun product(id: Int) = MagnitProduct(id.toString(), "Молоко $id", 100L, null, false, "", null)

    @Test fun overlappingPagesFillNextBatchInsteadOfStoppingAtOneProduct() = runBlocking {
        val offsets = mutableListOf<Int>()
        val controller = MagnitSearchController({ _, offset ->
            offsets += offset
            when (offset) {
                0 -> MagnitSearchPage((1..20).map(::product), true)
                20 -> MagnitSearchPage((2..21).map(::product), true)
                40 -> MagnitSearchPage((22..40).map(::product), true)
                else -> MagnitSearchPage(emptyList(), false)
            }
        }, this)
        controller.update("молоко", true, false, false)
        controller.searchOnline()
        withTimeout(3000) { while (controller.state.value.loading) delay(10) }
        assertEquals(20, controller.state.value.products.size)
        controller.searchOnline()
        withTimeout(3000) { while (controller.state.value.loading) delay(10) }
        assertEquals(40, controller.state.value.products.size)
        assertEquals(listOf(0, 20, 40), offsets)
    }

    @Test fun automaticSearchRunsWithSavedMatchesAndDoesNotResetCursor() = runBlocking {
        val offsets = mutableListOf<Int>()
        val controller = MagnitSearchController({ _, offset ->
            offsets += offset
            MagnitSearchPage((offset + 1..offset + 20).map(::product), true)
        }, this)
        controller.update("молоко", true, true, false, autoSearch = true)
        withTimeout(3000) { while (controller.state.value.pending || controller.state.value.loading) delay(10) }
        assertEquals(20, controller.state.value.products.size)
        controller.update("молоко", true, false, false, autoSearch = true)
        controller.searchOnline()
        withTimeout(3000) { while (controller.state.value.loading) delay(10) }
        assertEquals(listOf(0, 20), offsets)
        assertEquals(40, controller.state.value.products.size)
    }

    @Test fun removalOfLastLocalMatchStartsFallbackWithoutChangingQuery() = runBlocking {
        var calls = 0
        val controller = MagnitSearchController({ _, _ -> calls++; com.mok.buylist.data.MagnitSearchPage(emptyList(), false) }, this)
        controller.update("молоко", true, true, false)
        delay(550)
        assertEquals(0, calls)
        controller.update("молоко", true, false, false)
        delay(650)
        assertEquals(1, calls)
        assertTrue(controller.state.value.complete)
    }

}
