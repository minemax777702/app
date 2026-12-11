#!/usr/bin/env bash
set -euo pipefail

mkdir -p room-migration-evidence
adb install -g app/build/outputs/apk/uiCapture/app-uiCapture.apk
adb install -g app/build/outputs/apk/androidTest/uiCapture/app-uiCapture-androidTest.apk
tests='com.mok.buylist.RoomMigrationTest,com.mok.buylist.SyncRepositoryTest#plannedShopSyncAndArchiveCorrectionDoNotRestoreDeletedShop,com.mok.buylist.SyncRepositoryTest#magnitImportRestoresSelectedStoreAndSyncsPriceWithoutBarcode,com.mok.buylist.SyncRepositoryTest#standardDirectoryPrefersExistingStoreAndKeepsLinkedPrice,com.mok.buylist.SyncRepositoryTest#receiptImportRollsBackPreparedCatalogOnInvalidSelection,com.mok.buylist.SyncRepositoryTest#syncUndoPointDoesNotCrossWorkspaceProfiles,com.mok.buylist.SyncRepositoryTest#rejectedArchiveMutationRollsBackPreparedCatalog,com.mok.buylist.SyncRepositoryTest#catalogPreflightAndOutletReadDoNotRewriteHistoricalData,com.mok.buylist.SyncRepositoryTest#receiptHistoryPreflightPreservesImportedFiscalFacts,com.mok.buylist.SyncRepositoryTest#cloudBackupCannotReplaceAuthenticatedProfile,com.mok.buylist.SyncRepositoryTest#parentDeletionRetiresOnlyItsMembershipsAndPreservesManualPrices,com.mok.buylist.SyncRepositoryTest#durableArchitectureProjectionPreservesFiscalRowsAndStableKeys,com.mok.buylist.SyncRepositoryTest#normalizationJobsAreTransactionalAndIsolated,com.mok.buylist.SyncRepositoryTest#listOutboxRetainsEditsAfterExportAndRejectsOtherWorkspace,com.mok.buylist.SyncRepositoryTest#outletUploadAcknowledgesOnlyExactServerRows,com.mok.buylist.SyncRepositoryTest#unchangedRemoteSnapshotDoesNotChurnOutboxOrProjection,com.mok.buylist.SyncRepositoryTest#stableUuidReferencesCoverCatalogListReceiptAndOutletWithoutRewritingLegacyKeys'
adb shell am instrument -w -e class "$tests" com.mok.buylist.capture.test/androidx.test.runner.AndroidJUnitRunner | tee room-migration-evidence/instrumentation.txt
grep -Eq '^OK \(25 tests\)[[:space:]]*$' room-migration-evidence/instrumentation.txt
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' room-migration-evidence/instrumentation.txt; then
    exit 1
fi
