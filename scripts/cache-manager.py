#!/usr/bin/env python3
"""Repository cache retention; never deletes artifacts or releases."""
import argparse
from collections import defaultdict
from datetime import datetime, timedelta, timezone
import json
import os
import re
import subprocess
import unittest

GB = 1_000_000_000
TARGET = 8 * GB
LONG_LIVED = {"refs/heads/main", "refs/heads/beta"}
# Explicitly approved retired experiment branches: remove only their cache
# entries, not the refs themselves. Exact matches, never a feat/* wildcard.
RETIRED_CACHE_REFS = {
    "refs/heads/refactor/ui-unification",
    "refs/heads/feat/ci-incremental-cache",
    "refs/heads/feat/ci-member-scope",
    "refs/heads/feat/ci-scenario-coverage",
    "refs/heads/feat/ci-supabase-cache",
}
GRACE = timedelta(minutes=30)
HOME = re.compile(r"^(gradle-home-v\d+\|[^|]+\|[^[]+\[[^]]+\])-[a-f0-9]{40}$")
COMPONENT = re.compile(r"^(gradle-(?:dependencies|transforms|wrapper-zips|generated-gradle-jars|instrumented-jars|kotlin-dsl|groovy-dsl|configuration-cache)-v\d+)-[a-f0-9]+$")
PR = re.compile(r"^refs/pull/(\d+)/merge$")


def timestamp(s):
    return datetime.fromisoformat(s.replace("Z", "+00:00"))


def family(key):
    for pattern in (HOME, COMPONENT):
        if match := pattern.fullmatch(key):
            return match.group(1)
    if key.startswith("ui-capture-apk-"):
        return "ui-capture-apk"
    if key.startswith("capture-postgres-"):
        return "capture-postgres"
    return None


def plan(entries, active_refs, closed_refs, now, target=TARGET):
    # Protect unknown refs unless closed/deleted or explicitly retired.
    groups = defaultdict(list)
    candidates = []
    protected = set()
    for c in entries:
        ref, key = c["ref"], c["key"]
        age = now - max(timestamp(c["last_accessed_at"]), timestamp(c["created_at"]))
        if ref in active_refs:
            protected.add(c["id"])
        elif ref in RETIRED_CACHE_REFS:
            # User-approved cache cleanup even for existing branches and unknown key families.
            # Respect active builds; recently used retired caches are otherwise expendable.
            candidates.append((0, c))
        elif age < GRACE:
            protected.add(c["id"])
        elif ref in closed_refs:
            candidates.append((0, c))
        elif ref not in LONG_LIVED or not family(key):
            protected.add(c["id"])
        if ref in LONG_LIVED and family(key):
            groups[ref, family(key)].append(c)
    for (ref, kind), group in groups.items():
        # Keep recent separate Gradle jobs, channel and component families.
        # Do not delete the latest component set merely to hit the budget.
        newest = sorted(group, key=lambda c: (timestamp(c["last_accessed_at"]), timestamp(c["created_at"]), c["id"]), reverse=True)
        keep = 1 if kind == "capture-postgres" else 2
        if kind.startswith("gradle-home-") and ref == "refs/heads/main":
            keep = 1
        protected.update(c["id"] for c in newest[:keep])
        for c in newest[keep:]:
            priority = 1 if kind.startswith("gradle-home-") else 2 if kind in {"ui-capture-apk", "capture-postgres"} else 3
            candidates.append((priority, c))
    remaining = sum(c["size_in_bytes"] for c in entries)
    removals = []
    for priority, c in sorted(candidates, key=lambda pair: (pair[0], timestamp(pair[1]["last_accessed_at"]), pair[1]["id"])):
        if c["id"] in protected:
            continue
        # Closed refs and excess per-commit home/APK/docker histories can be
        # pruned proactively. Component blobs are deduplicated and are only
        # considered when over budget; retained homes may refer to them.
        if priority == 3 and remaining <= target:
            continue
        removals.append(c)
        remaining -= c["size_in_bytes"]
    return removals, remaining


def api(repo, suffix, paginate=False):
    args = ["gh", "api", "-H", "X-GitHub-Api-Version: 2022-11-28"]
    if paginate:
        args += ["--paginate", "--slurp"]
    return json.loads(subprocess.check_output(args + [f"repos/{repo}/{suffix}"], text=True))


def collect(repo):
    pages = api(repo, "actions/caches?per_page=100", paginate=True)
    by_id = {c["id"]: c for p in pages for c in p["actions_caches"]}
    # A moving cache list can change while paging. Never delete on an
    # incomplete inventory; the next run will retry.
    if pages and len(by_id) < max(p["total_count"] for p in pages):
        raise RuntimeError("Cache inventory changed during pagination; retry later")
    return list(by_id.values())


def active_refs(repo):
    result = set()
    current_run = os.getenv("GITHUB_RUN_ID")
    for status in ("queued", "in_progress", "waiting", "pending", "requested"):
        pages = api(repo, f"actions/runs?status={status}&per_page=100", paginate=True)
        for page in pages:
            for run in page["workflow_runs"]:
                if str(run["id"]) == current_run:
                    continue
                if run.get("head_branch"):
                    result.add("refs/heads/" + run["head_branch"])
                for pr in run.get("pull_requests", []):
                    result.add(f"refs/pull/{pr['number']}/merge")
                    if pr.get("base", {}).get("ref"):
                        result.add("refs/heads/" + pr["base"]["ref"])
    return result


def stale_refs(repo, entries):
    result = set()
    # List branches and open PRs rather than guessing from cache key names.
    branches = {"refs/heads/" + b["name"] for page in api(repo, "branches?per_page=100", paginate=True) for b in page}
    for ref in {c["ref"] for c in entries} - LONG_LIVED:
        if ref.startswith("refs/heads/") and ref not in branches:
            result.add(ref)
        elif match := PR.fullmatch(ref):
            pr = api(repo, f"pulls/{match.group(1)}")
            if pr["state"] == "closed":
                result.add(ref)
    return result


def main(apply):
    repo = os.environ["GITHUB_REPOSITORY"]
    entries = collect(repo)
    active = active_refs(repo)
    stale = stale_refs(repo, entries)
    now = datetime.now(timezone.utc)
    removals, projected = plan(entries, active, stale, now)
    before = sum(c["size_in_bytes"] for c in entries)
    summary = [
        "## Cache Manager (" + ("apply" if apply else "preview") + ")",
        f"Before: {before / GB:.2f} GB / target {TARGET / GB:.0f} GB",
        f"Selected: {len(removals)} entries; projected: {projected / GB:.2f} GB",
        "",
        "| Family | Entries | GB |", "|---|---:|---:|",
    ]
    totals = defaultdict(lambda: [0, 0])
    for c in entries:
        k = family(c["key"]) or "other"
        totals[k][0] += 1
        totals[k][1] += c["size_in_bytes"]
    for k, (count, size) in sorted(totals.items(), key=lambda item: -item[1][1]):
        summary.append(f"| {k.replace('|', '/')} | {count} | {size / GB:.2f} |")
    summary.extend(["", "| Ref | Entries | GB |", "|---|---:|---:|"])
    by_ref = defaultdict(lambda: [0, 0])
    for c in entries:
        by_ref[c["ref"]][0] += 1
        by_ref[c["ref"]][1] += c["size_in_bytes"]
    for ref, (count, size) in sorted(by_ref.items(), key=lambda item: -item[1][1]):
        summary.append(f"| {ref} | {count} | {size / GB:.2f} |")
    retired = [c for c in removals if c["ref"] in RETIRED_CACHE_REFS]
    summary.append(f"\nRetired branch caches selected: {len(retired)} ({sum(c['size_in_bytes'] for c in retired) / GB:.2f} GB)")
    deleted = 0
    retired_deleted = 0
    retired_bytes = 0
    if apply and removals:
        # Re-read before deletion, so a recently restored entry or a new
        # build is not removed based on the earlier snapshot.
        current = collect(repo)
        latest_active = active_refs(repo)
        latest_stale = stale_refs(repo, current)
        eligible, _ = plan(current, latest_active, latest_stale, datetime.now(timezone.utc))
        eligible_ids = {c["id"] for c in eligible}
        for c in removals:
            if c["id"] not in eligible_ids:
                continue
            subprocess.run(["gh", "api", "--method", "DELETE", f"repos/{repo}/actions/caches/{int(c['id'])}"], check=True, stdout=subprocess.DEVNULL)
            deleted += 1
            if c["ref"] in RETIRED_CACHE_REFS:
                retired_deleted += 1
                retired_bytes += c["size_in_bytes"]
        actual_entries = collect(repo)
        actual = sum(c["size_in_bytes"] for c in actual_entries)
        summary.append(f"\nDeleted: {deleted}; actual remaining: {actual / GB:.2f} GB")
        summary.append(f"Retired branch caches deleted: {retired_deleted} ({retired_bytes / GB:.2f} GB)")
        remaining_retired = [c for c in actual_entries if c["ref"] in RETIRED_CACHE_REFS]
        summary.append(f"Retired branch caches remaining: {len(remaining_retired)} ({sum(c['size_in_bytes'] for c in remaining_retired) / GB:.2f} GB)")
    if projected > TARGET:
        summary.append("\nTarget not reached: protected/recent/unknown caches are retained.")
    output = "\n".join(summary) + "\n"
    print(output)
    if path := os.getenv("GITHUB_STEP_SUMMARY"):
        with open(path, "a", encoding="utf-8") as file:
            file.write(output)


class Tests(unittest.TestCase):
    now = datetime(2026, 11, 30, 12, tzinfo=timezone.utc)

    def entry(self, i, ref="refs/heads/beta", kind="gradle-home-v1|Linux-X64|build[abc]", days=1, size=GB):
        t = (self.now - timedelta(days=days)).isoformat()
        return dict(id=i, ref=ref, key=f"{kind}-{i:040x}", created_at=t, last_accessed_at=t, size_in_bytes=size)

    def test_home_retention_and_active(self):
        rows = [self.entry(i, days=i) for i in range(1, 5)]
        rows += [self.entry(5, ref="refs/heads/main"), self.entry(6, ref="refs/heads/main", days=2)]
        removed, total = plan(rows, {"refs/heads/main"}, set(), self.now)
        self.assertEqual({c["id"] for c in removed}, {3, 4})
        self.assertEqual(total, 4 * GB)

    def test_closed_and_unknown(self):
        rows = [self.entry(1, "refs/pull/1/merge"), self.entry(2, "refs/pull/2/merge"),
                self.entry(3, kind="unknown"), self.entry(4, "refs/heads/feature")]
        removed, _ = plan(rows, set(), {"refs/pull/1/merge"}, self.now)
        self.assertEqual([c["id"] for c in removed], [1])

    def test_explicit_retired_refs_and_active_protection(self):
        refs = sorted(RETIRED_CACHE_REFS)
        rows = [self.entry(i + 1, ref=ref, kind="unknown", days=0) for i, ref in enumerate(refs)]
        rows += [self.entry(10, ref="refs/heads/feat/unrelated", days=3),
                 self.entry(11, ref="refs/heads/beta", days=3),
                 self.entry(12, ref="refs/heads/main", days=3)]
        removed, total = plan(rows, {refs[0]}, set(), self.now)
        self.assertEqual({c["ref"] for c in removed}, set(refs[1:]))
        self.assertEqual(total, 4 * GB)
        removed, total = plan(rows, set(), set(), self.now, target=100 * GB)
        self.assertEqual({c["ref"] for c in removed}, RETIRED_CACHE_REFS)
        self.assertEqual(total, 3 * GB)

    def test_components_and_recent(self):
        rows = [self.entry(i, kind="gradle-dependencies-v1", days=i) for i in range(1, 6)]
        rows += [self.entry(6, kind="gradle-dependencies-v1", days=0)]
        removed, _ = plan(rows, set(), set(), self.now, target=3 * GB)
        self.assertEqual({c["id"] for c in removed}, {3, 4, 5})
        self.assertFalse(plan(rows, set(), set(), self.now, target=8 * GB)[0])

    def test_separate_ui_and_stable_families(self):
        rows = [self.entry(i, kind="ui-capture-apk-Linux", days=i) for i in range(1, 5)]
        rows += [self.entry(5, kind="capture-postgres-v1-Linux", days=1), self.entry(6, kind="capture-postgres-v1-Linux", days=2)]
        removed, _ = plan(rows, set(), set(), self.now)
        self.assertEqual({c["id"] for c in removed}, {3, 4, 6})


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--apply", action="store_true")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        unittest.main(argv=["cache-manager"])
    else:
        main(args.apply)
