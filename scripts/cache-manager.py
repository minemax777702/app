#!/usr/bin/env python3
"""Repository cache and workflow history retention; never deletes releases."""
import argparse
from collections import defaultdict
from datetime import datetime, timedelta, timezone
import json
import os
import re
import subprocess
import time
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
    if apply:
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


# Keep CI evidence, visual baselines and recent successful diagnostic runs.
HISTORY_KEEP = {
    ("figma-redesign-apk.yml", "beta"): 30,
    ("figma-redesign-apk.yml", "main"): 30,
    ("pixso-sync.yml", "beta"): 10,
    ("pixso-sync.yml", "main"): 10,
    ("multi-catalog-checks.yml", "beta"): 10,
    ("multi-catalog-checks.yml", "main"): 10,
}
LEGACY_EVIDENCE_RUN = 46170249896
HISTORY_GRACE = timedelta(hours=1)
RATE_RESERVE = 150


def history_plan(runs, branches, now, current_run=None):
    protected = {LEGACY_EVIDENCE_RUN, current_run}
    groups = defaultdict(list)
    for row in runs:
        if row.get("status") != "completed":
            protected.add(row["id"])
            continue
        if not row.get("updated_at") or now - timestamp(row["updated_at"]) < HISTORY_GRACE:
            protected.add(row["id"])
        path = row.get("path", "").split("@", 1)[0].rsplit("/", 1)[-1]
        branch = row.get("head_branch")
        key = (path, branch)
        if key in HISTORY_KEEP:
            groups[key].append(row)
        elif branch in branches and branch not in {"main", "beta"}:
            # Unknown live development branches are not approved for deletion.
            protected.add(row["id"])
        elif not path or not branch:
            protected.add(row["id"])
    for key, group in groups.items():
        ordered = sorted(group, key=lambda row: (timestamp(row["created_at"]), row["id"]), reverse=True)
        protected.update(row["id"] for row in ordered[:HISTORY_KEEP[key]])
        last_success = next((row for row in ordered if row.get("conclusion") == "success"), None)
        if last_success:
            protected.add(last_success["id"])
    return sorted((row for row in runs if row["id"] not in protected and row.get("status") == "completed"),
                  key=lambda row: (timestamp(row["created_at"]), row["id"]))


def history_inventory(repo):
    pages = api(repo, "actions/runs?per_page=100", paginate=True)
    by_id = {row["id"]: row for page in pages for row in page["workflow_runs"]}
    if not pages or len(by_id) < max(page["total_count"] for page in pages):
        raise RuntimeError("Run inventory changed during pagination; no history deleted")
    return list(by_id.values())


def active_run_ids(repo):
    # Unfiltered inventory avoids the 1000-result cap on filtered histories.
    return {row["id"] for row in history_inventory(repo) if row.get("status") != "completed"}


def rate_budget():
    data = json.loads(subprocess.check_output(["gh", "api", "rate_limit"], text=True))["resources"]["core"]
    return int(data["remaining"]), int(data["reset"])


def history_cleanup(apply, bulk=False):
    repo = os.environ["GITHUB_REPOSITORY"]
    runs = history_inventory(repo)
    branches = {row["name"] for page in api(repo, "branches?per_page=100", paginate=True) for row in page}
    current = int(os.getenv("GITHUB_RUN_ID", "0"))
    candidates = history_plan(runs, branches, datetime.now(timezone.utc), current)
    selected = candidates if bulk else candidates[:20]
    print(f"Workflow history: {len(runs)} total, {len(candidates)} eligible, {len(selected)} selected", flush=True)
    deleted = 0
    skipped = 0
    deadline = time.monotonic() + (130 * 60 if bulk else 120)
    if apply:
        # Serial requests with rate reserve; no parallel destructive requests.
        for start in range(0, len(selected), 20):
            if time.monotonic() >= deadline:
                break
            batch = selected[start:start + 20]
            remaining, reset = rate_budget()
            # Budget for fresh status checks and deletion, plus concurrent CI.
            required = RATE_RESERVE + 2 * len(batch)
            if remaining < required:
                if not bulk:
                    break
                delay = max(60, reset - int(time.time()) + 5)
                if time.monotonic() + delay >= deadline:
                    break
                print(f"API budget low ({remaining}); waiting for rate reset", flush=True)
                time.sleep(delay)
                remaining, _ = rate_budget()
                if remaining < required:
                    break
            for row in batch:
                if time.monotonic() >= deadline:
                    break
                rid = int(row["id"])
                try:
                    latest = api(repo, f"actions/runs/{rid}")
                except subprocess.CalledProcessError:
                    # Do not delete when the current state cannot be verified.
                    skipped += 1
                    continue
                if latest.get("status") != "completed" or not latest.get("updated_at") or datetime.now(timezone.utc) - timestamp(latest["updated_at"]) < HISTORY_GRACE:
                    skipped += 1
                    continue
                result = subprocess.run(["gh", "api", "--method", "DELETE", f"repos/{repo}/actions/runs/{rid}"],
                                        stdout=subprocess.DEVNULL, capture_output=False)
                if result.returncode:
                    raise RuntimeError(f"History delete failed for {rid}; {deleted} already removed")
                deleted += 1
                time.sleep(1.05)
            print(f"History deleted: {deleted}; skipped: {skipped}", flush=True)
    message = (f"## Workflow history ({'apply' if apply else 'preview'})\n"
               f"Before: {len(runs)}; eligible: {len(candidates)}; deleted: {deleted}; "
               f"skipped: {skipped}; eligible snapshot remaining: {len(candidates) - deleted}\n")
    print(message)
    if path := os.getenv("GITHUB_STEP_SUMMARY"):
        with open(path, "a", encoding="utf-8") as file:
            file.write(message)


class Tests(unittest.TestCase):
    def test_history_retention_and_active_protection(self):
        def row(i, path="figma-redesign-apk.yml", branch="beta", status="completed", conclusion="failure", age=2):
            t = (self.now - timedelta(days=age)).isoformat()
            return dict(id=i, path=".github/workflows/" + path, head_branch=branch,
                        status=status, conclusion=conclusion, created_at=t, updated_at=t)
        rows = [row(i, age=i) for i in range(1, 36)]
        rows += [row(100, "retired.yml"), row(101, "retired.yml", status="in_progress"),
                 row(102, "retired.yml", age=0), row(103, "retired.yml", branch="live"),
                 row(LEGACY_EVIDENCE_RUN, "retired.yml"), row(104, "retired.yml"),
                 row(105, "figma-redesign-apk.yml", age=40, conclusion="success")]
        removed = history_plan(rows, {"main", "beta", "live"}, self.now, 104)
        self.assertEqual({r["id"] for r in removed}, {31, 32, 33, 34, 35, 100})

    def test_history_keep_per_workflow_and_branch(self):
        rows = []
        for branch in ("main", "beta"):
            for i in range(12):
                t = (self.now - timedelta(days=i+1)).isoformat()
                rows.append(dict(id=len(rows)+1, path=".github/workflows/pixso-sync.yml", head_branch=branch,
                                 status="completed", created_at=t, updated_at=t, conclusion="success"))
        removed = history_plan(rows, {"main", "beta"}, self.now)
        self.assertEqual({r["id"] for r in removed}, {11, 12, 23, 24})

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
    parser.add_argument("--history", action="store_true")
    parser.add_argument("--history-bulk", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        unittest.main(argv=["cache-manager"])
    elif args.history or args.history_bulk:
        history_cleanup(args.apply, args.history_bulk)
    else:
        main(args.apply)
