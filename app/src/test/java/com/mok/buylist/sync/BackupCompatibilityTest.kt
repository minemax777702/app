package com.mok.buylist.sync

import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

/** Only new BLBK v2 files are supported; cloud list snapshots keep their own decoder. */
class BackupCompatibilityTest {
    private val v15 = "QkxCSwEaZml4dHVyZS1vd25lchDQotC10YHRgnja42eSSsusKCktStXNL89LLRK4sOjC1ouNF5tOMDJJXJhzYd+F3UC868K+E4wTmBlQ1bIwMDBy5GbmZDMwMDAxyMHkEouSMzLLUl+w32BhYmASuLAUaMTWCxtR9bKB9cgklxaX5OdaFaXm5pelpvzgYgqRuLD+wkaopTsYeAwVgPTmeXMYOZITi1KkTMwMzA3MLQwNTc0MDRhSOHLyk5PvMH5gZGQKQZX7wMjAAnYbiieQ1RiZAz3Ud5qRgQ9qu8qFxRe2XNhwYffFiRf2Xth7sfvCToYfXIyMDExcQEcWpcoATdpwYTMQb7+w48JemQt7kLkngOrAFmLYAdUuBvUrSA3QWpCEWFFqcmpmQYludmolevBBNLFU175gR1XIIJValppXogtV/4IdACgds90="
    private fun current(): BackupContents {
        // Synthetic complete cloud snapshot verifies all sections of the new file.
        val reader = ByteReader(Base64.getDecoder().decode(v15))
        reader.raw(4)
        reader.byte()
        val owner = reader.string()
        val name = reader.string()
        return BackupContents(owner, name, SyncCodec.decode(reader.rest()))
    }

    @Test fun currentBackupPreservesAllSectionsAndOwner() {
        val original = current()
        val bytes = BackupCodec.encode(original)
        assertEquals(2, bytes[4].toInt())
        val decoded = BackupCodec.decode(bytes)
        assertEquals(original.ownerId, decoded.ownerId)
        assertEquals(original.ownerName, decoded.ownerName)
        assertEquals(original.snapshot, decoded.snapshot)
        assertEquals(Snapshot(), BackupCodec.decode(BackupCodec.encode(BackupContents("u", "Тест", Snapshot()))).snapshot)
    }

    @Test fun currentImportIsIdempotent() {
        val backup = BackupCodec.decode(BackupCodec.encode(current())).snapshot
        val local = Snapshot(items = listOf(SyncItem("Чай", 800, 800, false, "local-owner")))
        val merged = SyncMerge.merge(local, backup)
        assertEquals(merged, SyncMerge.merge(merged, backup))
        assertTrue(merged.customProducts.single { it.id == "removed" }.deleted)
    }

    @Test(expected = SyncFormatException::class)
    fun oldBackupRejected() { BackupCodec.decode(Base64.getDecoder().decode(v15)) }

    @Test(expected = SyncFormatException::class)
    fun invalidHeaderRejected() { BackupCodec.decode(BackupCodec.encode(current()).also { it[0] = 0 }) }

    @Test(expected = SyncFormatException::class)
    fun truncatedBackupRejected() {
        val bytes = BackupCodec.encode(current())
        BackupCodec.decode(bytes.copyOf(bytes.size / 2))
    }
}
