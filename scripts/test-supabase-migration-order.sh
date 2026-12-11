#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
temporary="$(mktemp -d)"
trap 'rm -rf "$temporary"' EXIT
for name in groups_as_list_containers timestamp_ordered_metadata allow_member_leave_group transfer_group_owner_and_leave user_lenta_settings 20261209052519_newer 20261203123000_older; do
    touch "$temporary/$name.sql"
done
actual="$(bash "$root/scripts/supabase-migration-order.sh" "$temporary" | sed 's@.*/@@')"
expected="$(printf '%s\n' groups_as_list_containers.sql timestamp_ordered_metadata.sql allow_member_leave_group.sql transfer_group_owner_and_leave.sql user_lenta_settings.sql 20261203123000_older.sql 20261209052519_newer.sql)"
test "$actual" = "$expected"
touch "$temporary/20261209052519_duplicate.sql"
if bash "$root/scripts/supabase-migration-order.sh" "$temporary" >/dev/null 2>&1; then
    echo "Duplicate timestamp accepted" >&2
    exit 1
fi
rm "$temporary/20261209052519_duplicate.sql"
touch "$temporary/unknown.sql"
if bash "$root/scripts/supabase-migration-order.sh" "$temporary" >/dev/null 2>&1; then
    echo "Unknown migration accepted" >&2
    exit 1
fi
rm "$temporary/unknown.sql"
rm "$temporary/user_lenta_settings.sql"
if bash "$root/scripts/supabase-migration-order.sh" "$temporary" >/dev/null 2>&1; then
    echo "Missing legacy migration accepted" >&2
    exit 1
fi
actual_count="$(bash "$root/scripts/supabase-migration-order.sh" "$root/supabase/migrations" | wc -l)"
expected_count="$(find "$root/supabase/migrations" -maxdepth 1 -type f -name '*.sql' | wc -l)"
test "$actual_count" = "$expected_count"
echo "Migration ordering verified: $actual_count files"
