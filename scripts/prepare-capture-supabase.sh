#!/usr/bin/env bash
# No database volumes, session data or keys are cached. This runs on the CI runner only.
set -euo pipefail
umask 077
mode="$1"
case "$mode" in slim|full) ;; *) exit 2 ;; esac
workspace="$GITHUB_WORKSPACE"
manifest="$workspace/scripts/capture-supabase-images.txt"
cache="$RUNNER_TEMP/capture-docker-cache/postgres.tar.zst"
postgres="$(awk '$1 == "core" && $2 ~ /\/postgres:/ {print $2}' "$manifest")"
test -n "$postgres"
started=$SECONDS
if [[ -f "$cache" ]]; then
    if docker load -i "$cache" >/dev/null && docker image inspect "$postgres" >/dev/null; then
        echo "PostgreSQL image restored in $((SECONDS-started))s"
    else
        echo "WARNING: PostgreSQL image cache could not be restored; pulling normally."
        rm -f "$cache"
    fi
    # The archive is not needed while the emulator is running.
    rm -f "$cache"
fi
# Limit simultaneous registry requests and retry temporary EOF failures.
pull_start=$SECONDS
if ! awk -v mode="$mode" '$1 == "core" || (mode == "full" && $1 == "full") {print $2}' "$manifest" |
    xargs -r -P 2 -n 1 bash -c '
        image="$1"
        docker image inspect "$image" >/dev/null 2>&1 && exit 0
        for attempt in 1 2 3; do
            if timeout 90 docker pull "$image" >/dev/null; then exit 0; fi
            if (( attempt < 3 )); then sleep "$((attempt * 5))"; fi
        done
        exit 1
    ' _; then
    echo "WARNING: Image prefetch incomplete; Supabase CLI will fetch remaining images."
fi
echo "Docker image preparation: $((SECONDS-pull_start))s"
mkdir -p "$RUNNER_TEMP/capture-db"
cd "$RUNNER_TEMP/capture-db"
supabase init
# Full CLI output includes disposable credentials; do not print it.
start_stack() {
    supabase start "$@" > "$RUNNER_TEMP/capture-start-private.log"
}
start_with_retry() {
    if start_stack "$@"; then return 0; fi
    echo "Supabase start failed; retrying the same configuration after 10s."
    supabase stop --no-backup >/dev/null 2>&1 || true
    sleep 10
    start_stack "$@"
}
if [[ "$mode" == slim ]]; then
    if ! supabase start --help | grep -q -- '--exclude'; then
        echo "CLI does not advertise --exclude; starting full stack."
        start_with_retry
    elif ! start_with_retry --exclude studio,postgres-meta,logflare,vector; then
        echo "Slim stack failed twice; retrying with clean full stack."
        supabase stop --no-backup >/dev/null 2>&1 || true
        start_with_retry
    fi
else
    start_with_retry
fi
echo "Supabase ready: $((SECONDS-started))s"
env_file="$RUNNER_TEMP/capture-env"
trap 'rm -f "$env_file" "$RUNNER_TEMP/capture-start-private.log"' EXIT
supabase status -o env > "$env_file"
set -a
source "$env_file"
set +a
test -n "$ANON_KEY"
test -n "$SERVICE_ROLE_KEY"
# Ensure the APK built concurrently uses the real local stack's public key.
if [[ "$ANON_KEY" != "$(python3 "$workspace/scripts/capture-supabase.py" key)" ]]; then
    echo "ERROR: pinned CLI local anon key changed; capture cannot proceed."
    exit 1
fi
export CAPTURE_DB_URL="$DB_URL" CAPTURE_SERVICE_KEY="$SERVICE_ROLE_KEY"
export CAPTURE_SUPABASE_KEY="$ANON_KEY"
psql "$DB_URL" -v ON_ERROR_STOP=1 -f "$workspace/supabase/schema.sql"
for migration in groups_as_list_containers timestamp_ordered_metadata allow_member_leave_group transfer_group_owner_and_leave user_lenta_settings 20261127231642_optimize_group_owner_index 20261127231645_consolidate_group_member_update_policy 20261128190925_list_members_visibility 20261129095848_admin_list_metadata_management 20261129100351_validate_and_revoke_auth_sessions 20261130054611_protect_primary_personal_lists_and_archive_group_lists 20261130110434_shared_receipt_api_config 20261130132005_shared_catalog 20261130202016_shared_store_aliases 20261130203041_atomic_catalog_store_merge 20261201051142_durable_catalog_redirects 20261201051628_normalized_catalog_shadow 20261201051946_catalog_projection_refresh 20261201052440_catalog_incremental_commit 20261201053326_catalog_revision_feed 20261201053924_catalog_relational_read_bridge 20261201054731_catalog_repair_backup_and_link_metadata 20261201055313_catalog_reconcile_legacy_repairs 20261201070932_catalog_guarded_relational_cutover 20261201141638_catalog_rows_v2_opt_in 20261202060726_catalog_rows_v2_incremental 20261203062912_catalog_admin_card_priority 20261203063502_catalog_families 20261203081500_smoking_expenses 20261203111500_smoking_expense_editing 20261203123000_configurable_expense_ledger; do
    psql "$DB_URL" -v ON_ERROR_STOP=1 -f "$workspace/supabase/migrations/$migration.sql"
done
python3 "$workspace/scripts/seed-ui-supabase.py"
echo "Supabase and verified Auth/RLS fixtures ready: $((SECONDS-started))s"
