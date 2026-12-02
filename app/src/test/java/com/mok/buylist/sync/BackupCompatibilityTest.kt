package com.mok.buylist.sync

import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

/**
 * Независимые синтетические BLBK v1 fixtures с payload v13/v14/v15.
 * Не генерируются текущим SyncCodec: регрессия в старом декодере не маскируется
 * одновременным изменением encoder. Реальных пользовательских данных нет.
 */
class BackupCompatibilityTest {
    private val v13 = "QkxCSwEaZml4dHVyZS1vd25lchDQotC10YHRgnja42WSSsusKCktStXNL89LLRK4sOjC1ouNF5tOMDJJXJhzYd+F3UC868K+E4wTmBlQ1bIwMDBy5GbmZDMwMDAxyMHkEouSMzLLUl+w32BhYmASuLAUaMTWCxtR9bKB9cgklxaX5OdaFaXm5pelpvzgYgqRuLD+wkaopTsYeAwVgPTmeXMYOZITi1KkTMwMzA3MLQwNTc0MDRhSOHLyk5PvMH5gZApBlfrAyMACdhqKH5DVGJkD/dN3mpGBD2q5yoXFF7Zc2HBh98WJF/Ze2Hux+8JOhh9cjIwMTFxANxalygBN2nBhMxBvv7Djwl6ZC3uQuSeA6sAWYtgB1S4G9SpIDdBaoAQAha6aMQ=="
    private val v14 = "QkxCSwEaZml4dHVyZS1vd25lchDQotC10YHRgnja42OSSsusKCktStXNL89LLRK4sOjC1ouNF5tOMDJJXJhzYd+F3UC868K+E4wTmBlQ1bIwMDBy5GbmZDMwMDAxyMHkEouSMzLLUl+w32BhYmASuLAUaMTWCxtR9bKB9cgklxaX5OdaFaXm5pelpvzgYgqRuLD+wkaopTsYeAwVgPTmeXMYOZITi1KkTMwMzA3MLQwNTc0MDRhSOHLyk5PvMH5gZGQKQZX7wMjAAnYbiieQ1RiZAz3Ud5qRgQ9qu8qFxRe2XNhwYffFiRf2Xth7sfvCToYfXIyMDExcQEcWpcoATdpwYTMQb7+w48JemQt7kLkngOrAFmLYAdUuBvUrSA3QWqAEANalmjM="
    private val v15 = "QkxCSwEaZml4dHVyZS1vd25lchDQotC10YHRgnja42eSSsusKCktStXNL89LLRK4sOjC1ouNF5tOMDJJXJhzYd+F3UC868K+E4wTmBlQ1bIwMDBy5GbmZDMwMDAxyMHkEouSMzLLUl+w32BhYmASuLAUaMTWCxtR9bKB9cgklxaX5OdaFaXm5pelpvzgYgqRuLD+wkaopTsYeAwVgPTmeXMYOZITi1KkTMwMzA3MLQwNTc0MDRhSOHLyk5PvMH5gZGQKQZX7wMjAAnYbiieQ1RiZAz3Ud5qRgQ9qu8qFxRe2XNhwYffFiRf2Xth7sfvCToYfXIyMDExcQEcWpcoATdpwYTMQb7+w48JemQt7kLkngOrAFmLYAdUuBvUrSA3QWpCEWFFqcmpmQYludmolevBBNLFU175gR1XIIJValppXogtV/4IdACgds90="
    private fun bytes(fixture: String) = Base64.getDecoder().decode(fixture)
    private fun decode(fixture: String) = BackupCodec.decode(bytes(fixture))

    @Test fun oldBackupsKeepCatalogPricesBarcodesArchiveAndOwner() {
        for ((version, fixture) in listOf(13 to v13, 14 to v14, 15 to v15)) {
            val backup = decode(fixture)
            val snapshot = backup.snapshot
            assertEquals("fixture-owner", backup.ownerId)
            assertEquals("Тест", backup.ownerName)
            assertEquals(2, snapshot.items.single().quantity)
            assertEquals("milk", snapshot.items.single().customProductId)
            assertEquals(listOf("Хлеб"), snapshot.archives.single().names)
            assertEquals(listOf(3), snapshot.archives.single().quantities)
            assertEquals("4607078115610", snapshot.productBarcodes.single().code)
            assertEquals("4607078115627", snapshot.customProductBarcodes.single().code)
            assertEquals(12999L, snapshot.storeProducts.single().priceKopecks)
            assertEquals("custom:milk", snapshot.storeProducts.single().productKey)
            assertTrue(snapshot.customProducts.single { it.id == "removed" }.deleted)
            assertEquals("custom:removed", snapshot.tombs.single().key)
            if (version == 13) assertNull(snapshot.products.single().isWeighted)
            else assertEquals(true, snapshot.products.single().isWeighted)
            if (version == 15) {
                assertEquals("receipt-key", snapshot.receipts.single().key)
                assertEquals("fixture-archive", snapshot.receipts.single().archiveUid)
                assertEquals("event-fixture", snapshot.receiptLinks.single().eventIds)
            } else {
                assertTrue(snapshot.receipts.isEmpty())
                assertTrue(snapshot.receiptLinks.isEmpty())
            }
            val roundtrip = BackupCodec.decode(BackupCodec.encode(backup))
            assertEquals(backup.ownerId, roundtrip.ownerId)
            assertEquals(backup.ownerName, roundtrip.ownerName)
            assertEquals(snapshot, roundtrip.snapshot)
        }
    }

    @Test fun importMergesExistingListAndDoesNotResurrectDeletedItem() {
        val old = decode(v13).snapshot
        val current = Snapshot(items = listOf(
            SyncItem("Чай", 800, 800, false, "local-owner"),
            SyncItem("Удалённый", 100, 100, false, "local-owner", customProductId = "removed")
        ))
        val merged = SyncMerge.merge(current, old)
        assertEquals(setOf("Молоко", "Чай"), merged.items.map { it.name }.toSet())
        assertEquals(merged, SyncMerge.merge(merged, old))
        assertTrue(merged.customProducts.single { it.id == "removed" }.deleted)
    }

    @Test(expected = SyncFormatException::class)
    fun invalidHeaderRejected() {
        BackupCodec.decode(bytes(v14).also { it[0] = 0 })
    }

    @Test(expected = SyncFormatException::class)
    fun truncatedBackupRejected() {
        val complete = bytes(v15)
        BackupCodec.decode(complete.copyOf(complete.size / 2))
    }
}
