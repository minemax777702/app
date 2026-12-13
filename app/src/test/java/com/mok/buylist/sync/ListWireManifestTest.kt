package com.mok.buylist.sync

import com.mok.buylist.data.StoredReceipt
import com.mok.buylist.data.StoredReceiptLink
import org.junit.Assert.*
import org.junit.Test

class ListWireManifestTest {
    private val item = SyncItem("Молоко", 100, 100, false, "owner", plannedStoreId = "shop", plannedStoreAt = 100)
    private val archive = SyncArchive("archive", 100, listOf("Хлеб"), listOf("owner"), 0, 1)
    private val receipt = StoredReceipt("receipt", "archive", "shop", "{}", 100)
    private val link = StoredReceiptLink("receipt", 0, "event", 100)
    private val source = SyncMerge.merge(Snapshot(items = listOf(item), archives = listOf(archive),
        receipts = listOf(receipt), receiptLinks = listOf(link)), Snapshot())

    @Test fun digestKeepsExistingServerProtocolForUnicodeRows() {
        fun referenceHash(value: String) = java.security.MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val manifest = ListWireManifest.fromSnapshot(source)
        val expected = referenceHash(manifest.rows.entries.map { (key, payload) ->
            referenceHash(key.section) + referenceHash(key.key) + referenceHash(payload)
        }.sorted().joinToString(""))
        assertEquals(expected, manifest.digest)
        assertEquals(referenceHash(""), ListWireManifest.fromSnapshot(Snapshot()).digest)
    }

    @Test fun oneChangedItemDoesNotResendArchivesOrFiscalRows() {
        val base = ListWireManifest.fromSnapshot(source)
        assertEquals(source, base.snapshot())
        val edited = source.copy(items = source.items.map { it.copy(quantity = 2, at = 200) })
        val next = ListWireManifest.fromSnapshot(edited, base)
        val changes = base.changesTo(next)
        assertEquals(1, changes.size)
        assertEquals("items", changes.single().identity.section)
        val restored = base.apply(changes, next.digest)
        assertEquals(next.rows, restored.rows)
        assertEquals(edited, restored.snapshot())
        assertEquals(64, next.digest.length)
    }

    @Test fun tombstoneAndDeleteCanBeReplayedAndWrongDigestFailsClosed() {
        val base = ListWireManifest.fromSnapshot(source)
        val deleted = source.copy(items = emptyList(),
            tombs = listOf(SyncTomb(TombKind.ITEM, item.key, 200)))
        val next = ListWireManifest.fromSnapshot(deleted, base)
        val changes = base.changesTo(next)
        assertEquals(2, changes.size)
        assertTrue(changes.any { it.payload == null })
        assertEquals(next.rows, base.apply(changes, next.digest).rows)
        assertEquals(next.rows, next.apply(changes, next.digest).rows)
        assertTrue(runCatching { base.apply(changes, "0".repeat(64)) }.isFailure)
        assertTrue(runCatching { base.apply(changes + changes.first(), next.digest) }.isFailure)
    }

    @Test fun losslessCutoverAndRollbackKeepAllFiscalRows() {
        val verified = ListWireManifest.verifiedForCutover(source)
        assertEquals(source, SyncMerge.merge(verified.verifiedLegacySnapshot(), verified.verifiedLegacySnapshot()))
        val obsolete = source.copy(tombs = listOf(SyncTomb(TombKind.ITEM, item.key, 1000)))
        assertTrue(runCatching { ListWireManifest.verifiedForCutover(obsolete) }.isFailure)
        assertTrue(runCatching { ListWireManifest.verifiedForCutover(source.copy(items = listOf(item, item))) }.isFailure)
    }

    @Test fun unchangedDecodedRowsAreReusedAcrossRepeatedReads() {
        val first = ListWireManifest.fromSnapshot(source)
        val next = ListWireManifest.fromSnapshot(source, first)
        assertEquals(first.digest, next.digest)
        assertTrue(first.changesTo(next).isEmpty())
        assertSame(first.snapshot(), first.snapshot())
        assertEquals(source, next.snapshot())
        assertEquals(source, next.apply(emptyList(), next.digest).snapshot())
    }

    @Test fun malformedWireKeysAndInflationBudgetAreRejected() {
        val original = ListWireManifest.fromSnapshot(source)
        assertTrue(runCatching { original.apply(listOf(
            ListWireChange(ListWireKey("unknown", "item"), null)), original.digest) }.isFailure)
        assertTrue(runCatching { original.apply(listOf(
            ListWireChange(ListWireKey("items", "я".repeat(1025)), null)), original.digest) }.isFailure)
        val encoded = SyncCodec.encodeCurrent(source)
        assertTrue(runCatching { SyncCodec.decodeCurrentMeasured(encoded, 8) }.isFailure)
        assertEquals(source, SyncCodec.decodeCurrentMeasured(encoded, SyncCodec.MAX_UNPACKED_BYTES).first)
    }

    @Test fun fullRowIdentityAndDigestAreValidated() {
        val original = ListWireManifest.fromSnapshot(source)
        val rows = original.rows.map { ListWireChange(it.key, it.value) }
        assertEquals(original.rows, ListWireManifest.fromRows(rows.reversed(), original.digest).rows)
        val wrong = rows.first().copy(identity = ListWireKey("items", "different"))
        assertTrue(runCatching { ListWireManifest.fromRows(listOf(wrong) + rows.drop(1), original.digest) }.isFailure)
    }
}
