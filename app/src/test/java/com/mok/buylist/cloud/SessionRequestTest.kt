package com.mok.buylist.cloud

import org.junit.Assert.*
import org.junit.Test

class SessionRequestTest {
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
}
