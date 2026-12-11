#!/usr/bin/env python3
"""Skip Room only against an ancestor with a successful migration job.

A cancelled run, a skipped job or an unavailable API is not evidence.
Publishing and candidate workflows always verify the exact commit.
"""
import json
import os
import re
import subprocess
from pathlib import Path

RELEVANT = re.compile(
    r"^(app/|gradle/|gradlew($|\.bat$)|gradle\.properties$|settings\.gradle\.kts$|"
    r"build\.gradle\.kts$|scripts/(ci-scope\.py|test-ci-scope\.py|run-room-migration-tests\.sh|"
    r"room-migration-scope\.py|test-room-migration-scope\.py)$|\.github/workflows/)"
)
WORKFLOW = "figma-redesign-apk.yml"


def needs_room(release, head, runs, jobs_for, ancestor, changed_paths):
    if release:
        return True, "release/candidate exact commit"
    for run in runs:
        base = str(run.get("head_sha", ""))
        if run.get("status") != "completed" or base == head:
            continue
        if not re.fullmatch(r"[a-f0-9]{40}", base) or not ancestor(base, head):
            continue
        jobs = jobs_for(run["id"])
        if not any(j.get("name") == "room-migrations" and j.get("status") == "completed"
                   and j.get("conclusion") == "success" for j in jobs):
            continue
        changed = changed_paths(base, head)
        return any(RELEVANT.match(path) for path in changed), "verified ancestor " + base
    return True, "no verified migration ancestor"


def command(*args):
    return subprocess.check_output(args, text=True, timeout=30).strip()


def main():
    required, reason = True, "missing or unverified evidence"
    try:
        if os.environ.get("RELEASE_GATE") == "true":
            reason = "release/candidate exact commit"
        else:
            repo = os.environ["GITHUB_REPOSITORY"]
            head = os.environ["GITHUB_SHA"]
            branch = os.environ["GITHUB_REF_NAME"]
            # Recent completed runs include cancelled workflows: a Room job
            # that already finished before cancellation is still valid evidence.
            runs = json.loads(command(
                "gh", "api", "--method", "GET",
                f"repos/{repo}/actions/workflows/{WORKFLOW}/runs",
                "-f", f"branch={branch}", "-f", "status=completed", "-f", "per_page=30"
            ))["workflow_runs"]

            def jobs_for(run_id):
                return json.loads(command("gh", "api",
                    f"repos/{repo}/actions/runs/{run_id}/jobs?filter=latest&per_page=100"))["jobs"]

            def ancestor(base, current):
                return subprocess.run(["git", "merge-base", "--is-ancestor", base, current],
                    stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=10).returncode == 0

            def changed_paths(base, current):
                return command("git", "diff", "--name-only", "--no-renames", base, current).splitlines()

            required, reason = needs_room(False, head, runs, jobs_for, ancestor, changed_paths)
    except (OSError, ValueError, KeyError, subprocess.SubprocessError) as error:
        print("Room evidence unavailable:", type(error).__name__)
    print("Room migration gate:", required, reason)
    with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="utf-8") as output:
        output.write("required=" + str(required).lower() + "\n")


if __name__ == "__main__":
    main()
