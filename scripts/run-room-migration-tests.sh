#!/usr/bin/env bash
set -euo pipefail

mkdir -p room-migration-evidence

# Count the complete RoomMigrationTest class and the explicitly selected
# repository scenarios. Never accept a partial run or a stale hardcoded total.
room_source=app/src/androidTest/java/com/mok/buylist/RoomMigrationTest.kt
room_count="$(grep -Ec '^[[:space:]]*@Test([[:space:]]|$)' "$room_source")"
[[ "$room_count" =~ ^[1-9][0-9]*$ ]]

repository_tests=(
    'com.mok.buylist.SyncRepositoryTest#catalogSnapshotTracksCommitsAndRollbacks'
    'com.mok.buylist.SyncRepositoryTest#repeatBatchRetainsStoreWeightAndPriceAcrossPhones'
    'com.mok.buylist.SyncRepositoryTest#plannedShopSyncAndArchiveCorrectionDoNotRestoreDeletedShop'
    'com.mok.buylist.SyncRepositoryTest#magnitImportRestoresSelectedStoreAndSyncsPriceWithoutBarcode'
    'com.mok.buylist.SyncRepositoryTest#standardDirectoryPrefersExistingStoreAndKeepsLinkedPrice'
    'com.mok.buylist.SyncRepositoryTest#receiptImportRollsBackPreparedCatalogOnInvalidSelection'
    'com.mok.buylist.SyncRepositoryTest#syncUndoPointDoesNotCrossWorkspaceProfiles'
    'com.mok.buylist.SyncRepositoryTest#rejectedArchiveMutationRollsBackPreparedCatalog'
    'com.mok.buylist.SyncRepositoryTest#catalogPreflightAndOutletReadDoNotRewriteHistoricalData'
    'com.mok.buylist.SyncRepositoryTest#receiptHistoryPreflightPreservesImportedFiscalFacts'
    'com.mok.buylist.SyncRepositoryTest#cloudBackupCannotReplaceAuthenticatedProfile'
    'com.mok.buylist.SyncRepositoryTest#parentDeletionRetiresOnlyItsMembershipsAndPreservesManualPrices'
    'com.mok.buylist.SyncRepositoryTest#durableArchitectureProjectionPreservesFiscalRowsAndStableKeys'
    'com.mok.buylist.SyncRepositoryTest#normalizationJobsAreTransactionalAndIsolated'
    'com.mok.buylist.SyncRepositoryTest#listOutboxRetainsEditsAfterExportAndRejectsOtherWorkspace'
    'com.mok.buylist.SyncRepositoryTest#outletUploadAcknowledgesOnlyExactServerRows'
    'com.mok.buylist.SyncRepositoryTest#unchangedRemoteSnapshotDoesNotChurnOutboxOrProjection'
    'com.mok.buylist.SyncRepositoryTest#stableUuidReferencesCoverCatalogListReceiptAndOutletWithoutRewritingLegacyKeys'
    'com.mok.buylist.SyncRepositoryTest#accountCatalogSurvivesReopenWithoutPrivateListDataOrOtherAccountLeakage'
    'com.mok.buylist.SyncRepositoryTest#receiptAndArchiveHistoryRevisionsSurviveCorrectionDetachAndDelete'
    'com.mok.buylist.SyncRepositoryTest#accountNormalizationClaimSurvivesListSwitchAndRestart'
    'com.mok.buylist.SyncRepositoryTest#catalogExportCacheInvalidatesOnEditAndAcknowledgement'
    'com.mok.buylist.SyncRepositoryTest#accountOutletQueueSurvivesRestartAndAcknowledgement'
    'com.mok.buylist.SyncRepositoryTest#listOnlyCommitKeepsCatalogInAccountBeforeAcknowledgingList'
)
expected_count=$((room_count + ${#repository_tests[@]}))
tests="$(IFS=,; echo "com.mok.buylist.RoomMigrationTest,${repository_tests[*]}")"
printf 'Expected %s tests (%s Room, %s repository)\n' "$expected_count" "$room_count" "${#repository_tests[@]}"

adb install -g app/build/outputs/apk/uiCapture/app-uiCapture.apk
adb install -g app/build/outputs/apk/androidTest/uiCapture/app-uiCapture-androidTest.apk
adb shell am instrument -w -e class "$tests" com.mok.buylist.capture.test/androidx.test.runner.AndroidJUnitRunner | tee room-migration-evidence/instrumentation.txt

if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' room-migration-evidence/instrumentation.txt; then
    echo "Instrumentation reported failure" >&2
    exit 1
fi
if ! grep -Eq "^OK \\($expected_count tests\\)[[:space:]]*$" room-migration-evidence/instrumentation.txt; then
    echo "Expected exactly $expected_count passing tests; inspect instrumentation evidence" >&2
    exit 1
fi
