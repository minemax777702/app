package com.mok.buylist.cloud

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CatalogWireFeedTest {
    private val empty = """{"links": [], "tombs": [], "claims": [], "stores": [], "products": []}"""
    private fun reply(revision: Long, mode: String, digest: String) = buildJsonObject {
        put("mode", mode); put("revision", revision); put("digest", digest)
        if (mode == "rows_v2") put("rows_text", empty)
    }

    @Test fun unchangedUsesVerifiedCacheAndDerivedValues() {
        val base = acceptCatalogRowsV2(null, reply(4, "rows_v2", catalogPayloadDigest(empty)))
        assertSame(base, acceptCatalogRowsV2(base, reply(4, "unchanged_v2", base.digest)))
        assertSame(base.snapshot(), base.snapshot())
        assertNotNull(base.manifest)
        assertSame(base.manifest, base.manifest)
        assertTrue(runCatching { acceptCatalogRowsV2(null, reply(4, "unchanged_v2", base.digest)) }.isFailure)
        assertTrue(runCatching { acceptCatalogRowsV2(base, reply(5, "unchanged_v2", base.digest)) }.isFailure)
        assertTrue(runCatching { acceptCatalogRowsV2(base, reply(4, "unchanged_v2", "0".repeat(32))) }.isFailure)
    }

    @Test fun legacyResponseIsRejected() {
        assertTrue(runCatching { acceptCatalogRowsV2(null, reply(4, "legacy", catalogPayloadDigest(empty))) }.isFailure)
    }
}
