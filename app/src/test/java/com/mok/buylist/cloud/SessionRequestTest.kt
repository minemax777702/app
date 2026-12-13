package com.mok.buylist.cloud

import org.junit.Assert.*
import org.junit.Test

class SessionRequestTest {
    private val listId = "11111111-2222-3333-4444-555555555555"

    @Test fun onlyMissingFunctionPermitsCompatibilityFallback() {
        assertTrue(SessionRpcException(404, "PGRST202").missingRpc)
        assertFalse(SessionRpcException(404, "42501").missingRpc)
        assertFalse(SessionRpcException(404).missingRpc)
        assertFalse(SessionRpcException(403, "PGRST202").missingRpc)
        assertFalse(SessionRpcException(500, "PGRST202").missingRpc)
        assertEquals("PGRST202", postgrestErrorCode("""{"code":"PGRST202","message":"Missing"}"""))
        assertNull(postgrestErrorCode("<html>404</html>"))
        assertNull(postgrestErrorCode("""{"message":"Missing"}"""))
    }

    @Test fun legacyReadAndWriteUseOnlyScopedFilters() {
        assertEquals("/rest/v1/list_states?select=revision,payload&list_id=eq.$listId", legacyListPath(listId))
        assertEquals("/rest/v1/list_states?select=revision&list_id=eq.$listId&revision=eq.42", legacyListPath(listId, 42))
        assertTrue(runCatching { legacyListPath("$listId&list_id=neq.other") }.isFailure)
        assertTrue(runCatching { legacyListPath("1-2-3-4-5") }.isFailure)
        assertTrue(runCatching { legacyListPath(listId, -1) }.isFailure)
        assertTrue(runCatching { legacyListPath(listId, Long.MAX_VALUE) }.isFailure)
    }
}
