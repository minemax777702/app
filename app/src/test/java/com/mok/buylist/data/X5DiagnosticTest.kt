package com.mok.buylist.data

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class X5DiagnosticTest {
    @Test fun pathsAndParametersAreSourceSpecific() {
        val a = X5DiagnosticRequest(X5DiagnosticSource.CHIZHIK, "HBTC", "store", "Колбаса").url()
        assertTrue(a.startsWith("https://app.chizhik.club/delivery/api/catalog/v3/stores/HBTC/search?"))
        assertTrue("mode=store" in a && "limit=12" in a && "include_restrict=true" in a)
        assertFalse("offset=" in a)
        assertFalse("available_status" in a)
        val b = X5DiagnosticRequest(X5DiagnosticSource.PYATEROCHKA, "J059", "delivery", "Молоко", offset = 12).url()
        assertTrue(b.startsWith("https://5d.5ka.ru/api/catalog/v3/stores/J059/search?"))
        assertTrue("offset=12" in b)
        val c = X5DiagnosticRequest(X5DiagnosticSource.PEREKRESTOK, "XSEO", "store", "Хлеб").url()
        assertTrue(c.startsWith("https://x5m.x5.ru/tcx/api/catalog/v3/stores/XSEO/search?"))
        assertTrue("available_status=all" in c)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidShopCodeCannotChangeHostOrPath() {
        X5DiagnosticRequest(X5DiagnosticSource.CHIZHIK, "../auth", "store", "Хлеб").url()
    }

    @Test fun reportRetainsCatalogFieldsButNotUnknownValues() {
        val summary = x5DiagnosticSummary("""{"products":[{"plu":"123","name":"Хлеб","prices":{"regular":99.90},"image_links":{"normal":["https://example.test/a.webp?secret=hidden"]},"authorization":"DO_NOT_EXPORT"}],"session":"DO_NOT_EXPORT"}""")
        val raw = summary.toString()
        assertEquals("catalog_candidate", summary["kind"]!!.jsonPrimitive.content)
        assertTrue("Хлеб" in raw && "99.90" in raw && "123" in raw)
        assertFalse("DO_NOT_EXPORT" in raw || "secret=hidden" in raw)
    }

    @Test fun errorsAndEmptyResponsesAreNotInventedCatalogs() {
        assertEquals("not_json", x5DiagnosticSummary("<html>403</html>")["kind"]!!.jsonPrimitive.content)
        assertEquals("json_schema_unknown", x5DiagnosticSummary("""{"error":"forbidden"}""")["kind"]!!.jsonPrimitive.content)
        assertEquals(0, x5DiagnosticSummary("""{"items":[]}""")["count"]!!.jsonPrimitive.int)
        assertTrue("\"http_status\": null" in X5DiagnosticResult("WebView", "https://example.test", null, 12, "page_loaded").report())
    }
}
