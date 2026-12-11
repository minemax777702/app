#!/usr/bin/env bash
# List every SQL migration exactly once in dependency order.
set -euo pipefail
export LC_ALL=C
directory="${1:?migration directory required}"
test -d "$directory"
legacy=(
    groups_as_list_containers
    timestamp_ordered_metadata
    allow_member_leave_group
    transfer_group_owner_and_leave
    user_lenta_settings
)
declare -A known=()
for migration in "${legacy[@]}"; do
    name="$migration.sql"
    test -f "$directory/$name" || { echo "Missing legacy migration: $name" >&2; exit 1; }
    known["$name"]=1
    printf '%s\n' "$directory/$name"
done
shopt -s nullglob
numbered=()
declare -A timestamps=()
for path in "$directory"/*.sql; do
    name="${path##*/}"
    if [[ -n "${known[$name]:-}" ]]; then continue; fi
    if [[ ! "$name" =~ ^([0-9]{14})_[A-Za-z0-9_]+\.sql$ ]]; then
        echo "Unclassified migration: $name" >&2
        exit 1
    fi
    stamp="${BASH_REMATCH[1]}"
    if [[ -n "${timestamps[$stamp]:-}" ]]; then
        echo "Duplicate migration timestamp: $stamp" >&2
        exit 1
    fi
    timestamps["$stamp"]=1
    numbered+=("$path")
done
if (("${#numbered[@]}" == 0)); then
    echo "No timestamped migrations" >&2
    exit 1
fi
printf '%s\n' "${numbered[@]}" | sort
