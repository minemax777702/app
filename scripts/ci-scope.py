#!/usr/bin/env python3
"""Incremental beta test selection. Stable always runs the complete suite.

JVM evidence is per group; UI evidence is per scenario and source commit.
A missing baseline, unknown dependency or non-ancestor commit invalidates reuse.
"""
import argparse
import collections
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import shutil
import xml.etree.ElementTree as ET

UI = {
    "onboarding": "welcome registration account account-registration login-form".split(),
    "shopping": "shopping shopping-populated notifications notifications-populated add custom-product".split(),
    "catalog": "catalog catalog-populated product-detail".split(),
    "stores": "stores store-detail store-detail-empty store-product-picker store-product-picker-empty store-product-picker-no-results store-product-price store-custom-product store-edit store-remove-product".split(),
    "archive": "archive archive-populated archive-expanded archive-edit archive-purchase-edit archive-product-picker receipt-create receipt-print receipt-list receipt-review receipt-missing archive-barcodes receipt-import receipt-create-preview".split(),
    "stats": "statistics statistics-populated stats-filters stats-stores stats-products stats-trend stats-stores-populated stats-products-populated stats-trend-populated".split(),
    "profile": "profile theme backup updates security profile-admin-receipt-api profile-search-settings".split(),
    "groups": "authenticated cloud-groups group-detail group-list-edit group-add-member administration admin-user admin-groups group-remove-member-confirm group-create-user admin-users admin-lists admin-catalog-empty admin-catalog-duplicates admin-alias-create admin-catalog admin-catalog-duplicates-found admin-alias-edit admin-merge-stores admin-merge-stores-conflict admin-merge-products admin-merge-products-preview admin-merge-stores-preview admin-merge-products-conflict admin-mcp admin-mcp-fields admin-mcp-json admin-mcp-request".split(),
}
UNIT = {"root", "data", "sync", "cloud", "ui", "update"}
BASE = "app/src/main/java/com/mok/buylist/"
TEST = "app/src/test/java/com/mok/buylist/"
LEGACY_RUN = 46170249896
LEGACY_SHA = "4da8b606fb75aebf0b2bded0514d74a08e1c0702"
# The migration changes scheduling and the two failed journeys, not the other
# legacy screenshot assertions. A later edit to the capture script invalidates all.
MIGRATION_CAPTURE_BLOB = "e70040792c55e0bd67cba378436362d00f0a7f85"
CONFIG_PATH = "scripts/ci-ui-dependencies.json"
CONFIG = json.loads(Path(__file__).with_name("ci-ui-dependencies.json").read_text(encoding="utf-8"))
UI_FILES = {name: set(groups) for name, groups in CONFIG["groups"].items()}
SCENARIOS = {name for names in UI.values() for name in names}
NEW_SCENARIOS = ["admin-catalog","admin-catalog-duplicates-found","admin-alias-edit","admin-merge-stores","admin-merge-stores-conflict","admin-merge-products","admin-merge-products-preview","admin-merge-stores-preview","admin-merge-products-conflict","admin-mcp","admin-mcp-fields","admin-mcp-json","admin-mcp-request"] + ["admin-users","admin-lists","admin-catalog-empty","admin-catalog-duplicates","admin-alias-create"] + ["archive-edit","archive-purchase-edit","archive-product-picker","receipt-create","receipt-print","receipt-list","profile-admin-receipt-api","receipt-review","receipt-missing","archive-barcodes","receipt-import","receipt-create-preview"] + ["profile-search-settings"]
MEMBER_SPEC = importlib.util.spec_from_file_location("member_scope", Path(__file__).with_name("ci-member-scope.py"))
MEMBER_SCOPE = importlib.util.module_from_spec(MEMBER_SPEC)
MEMBER_SPEC.loader.exec_module(MEMBER_SCOPE)
for domain in CONFIG["domains"].values():
    if not set(domain["ui"]) <= SCENARIOS or not set(domain["unit"]) <= UNIT:
        raise RuntimeError("Unknown domain coverage: " + repr(domain))
for domain in list(CONFIG["path_domains"].values()) + [v for m in CONFIG["member_domains"].values() for v in m.values()]:
    if domain not in CONFIG["domains"]:
        raise RuntimeError("Unknown dependency domain: " + domain)
for values in list(CONFIG["files"].values()) + [
        values for entries in CONFIG["declarations"].values() for values in entries.values()]:
    if not values or not set(values) <= SCENARIOS:
        raise RuntimeError("Unknown representative UI scenario: " + repr(values))
AUTH = set(UI["groups"] + ["login-form", "security", "shopping-populated", "notifications-populated", "catalog-populated", "product-detail", "archive-populated", "archive-expanded", "statistics-populated", "stats-stores-populated", "stats-products-populated", "stats-trend-populated", "store-detail", "store-product-picker", "store-product-picker-no-results", "store-product-price", "store-custom-product", "store-remove-product"])


def run(*args):
    return subprocess.check_output(args, text=True, timeout=60).strip()


def gh(path):
    return json.loads(run("gh", "api", path))


def git(*args):
    return run("git", "-c", "core.quotepath=false", *args)


def ui_affected(path, migration=False):
    if path.startswith(".agents/skills/"):
        return set()
    if path.startswith(TEST) or path.startswith("app/src/androidTest/"):
        return set()
    if path == "scripts/capture-ui.py":
        return {"groups", "stores"} if migration else set(UI)
    if path in {"scripts/ci-scope.py", "scripts/ci-member-scope.py", "scripts/test-ci-scope.py", "scripts/ui-release-gate.py", "scripts/test-ui-release-gate.py", ".github/workflows/figma-redesign-apk.yml", ".github/workflows/multi-catalog-checks.yml"}:
        return set() if migration else set(UI)
    if path.startswith(BASE + "ui/"):
        return UI_FILES.get(path.removeprefix(BASE + "ui/"), set(UI))
    if path.startswith(BASE + "update/"):
        return {"profile"}
    if path.startswith(BASE + "widget/"):
        return {"shopping"}
    if path.startswith("app/") or path.startswith(("gradle/", "supabase/")) or path in {"gradle.properties", "settings.gradle.kts", "build.gradle.kts", "gradlew", "gradlew.bat", "design/pixso-sync.json", "scripts/seed-ui-supabase.py", "scripts/test-capture-ui.py"}:
        return set(UI)
    if path.endswith(".md") or path.startswith(("docs/", "design/")):
        return set()
    if path.startswith(("scripts/", ".github/workflows/")):
        return set()  # other tooling is not an app dependency
    return set(UI)  # unknown input is conservative


def unit_affected(path, migration=False):
    if path.startswith(".agents/skills/"):
        return set()
    if path.startswith(TEST):
        relative = path.removeprefix(TEST)
        group = relative.split("/")[0] if "/" in relative else "root"
        return {group} if group in UNIT else set(UNIT)
    if path.startswith(BASE + "update/"):
        return {"update", "ui"}
    if path.startswith(BASE + "cloud/") or path.startswith("supabase/"):
        return {"cloud", "sync", "ui"}
    if path in {BASE + "ui/SupabasePanel.kt", BASE + "ui/McpDiagnosticPanel.kt", BASE + "ui/AdminDashboard.kt"}:
        return {"cloud", "ui"}
    if path.startswith(BASE + "ui/") and path.removeprefix(BASE + "ui/") in UI_FILES:
        return {"ui", "root"} | ({"data"} if ui_affected(path) & {"shopping", "catalog", "stores", "archive", "stats"} else set())
    if path.startswith(BASE + "data/") or path.startswith(BASE + "sync/"):
        return set(UNIT)
    if path.startswith("app/") or path.startswith("gradle/") or path in {"gradle.properties", "settings.gradle.kts", "build.gradle.kts", "gradlew", "gradlew.bat"}:
        return set(UNIT)
    if path in {"scripts/ci-scope.py", "scripts/ci-member-scope.py", "scripts/test-ci-scope.py", ".github/workflows/figma-redesign-apk.yml", ".github/workflows/multi-catalog-checks.yml"}:
        return set() if migration else set(UNIT)
    if path.startswith(("scripts/", "docs/", "design/", ".github/workflows/")) or path.endswith(".md"):
        return set()
    return set(UNIT)



# Only explicitly mapped shared declarations can narrow the scope. Compare complete
# top-level declaration bodies (including annotations and signatures), not diff hunk
# headings. New and removed unambiguous declarations are traced in both
# revisions. Unclassified imports, overloads and unknown callers remain conservative.
SHARED_UI = {"FreshCutComponents.kt", "AppSheet.kt", "AppDropdownMenu.kt",
             "AppCard.kt", "AppRowText.kt", "AppSelectionControls.kt", "AppStates.kt",
             "ProductSearchField.kt", "ProductPickerSheet.kt", "AppMetricCard.kt",
             "AppQuantityControl.kt", "LocalProductSearchIndex.kt", "UiFormat.kt", "KeyboardDismiss.kt"}
TOP_LEVEL = re.compile(r"(?m)^(?:(?:internal|private|public|protected|inline|suspend|tailrec|operator|infix|data|sealed|abstract|open|final|value|enum|annotation|const|lateinit|actual|expect)\s+)*(?:fun\s+(?:<[^>\n]+>\s*)?|(?:class|object|interface|typealias|val|var)\s+)([A-Za-z_]\w*)\b")
# Only known, explicitly named, non-operator Compose symbols may be localized.
# Never treat arbitrary extension, alias or star imports as harmless.
SCOPED_IMPORTS = {
    "androidx.compose.material3.HorizontalDivider",
    "androidx.compose.material3.Icon",
    "androidx.compose.material3.Text",
    "androidx.compose.material3.TextButton",
    "androidx.compose.material3.Checkbox",
    "androidx.compose.material3.Switch",
    "androidx.compose.foundation.shape.CircleShape",
    "androidx.compose.foundation.shape.RoundedCornerShape",
    "androidx.compose.ui.text.style.TextOverflow",
}
IMPORT_LINE = re.compile(r"(?m)^import[ \t]+([^\n]+)\n?")



def declarations(source):
    # Project style: top-level declarations and their closing braces are at column 0.
    # Include intervening comments/annotations in the following declaration.
    matches = list(TOP_LEVEL.finditer(source))
    if not matches or len({m.group(1) for m in matches}) != len(matches):
        return None
    # Receiver/extension functions and operators may have non-textual callers.
    # They must never be reduced to a grep of a guessed declaration name.
    if any(re.search(r"\bfun\s+", m.group(0)) and
           (not source[m.end():].lstrip().startswith("(") or
            re.search(r"\boperator\b", m.group(0))) for m in matches):
        return None
    starts = []
    for m in matches:
        pos = m.start()
        while pos > 0:
            end = pos - 1
            start = source.rfind("\n", 0, end) + 1
            line = source[start:end].strip()
            if not line or line.startswith(("@", "//", "/*", "*", "*/")):
                pos = start
            else:
                break
        starts.append(pos)
    prefix = source[:starts[0]]
    bodies = {m.group(1): source[starts[i]:starts[i+1] if i+1 < len(starts) else len(source)].rstrip()
              for i, m in enumerate(matches)}
    return prefix, bodies


def changed_declarations(old, new):
    """Return affected symbols, or None when a file cannot be safely classified."""
    if not old or not new:
        return None
    old_prefix, before = old
    new_prefix, after = new
    changed = {name for name in before.keys() | after.keys()
               if before.get(name) != after.get(name)}
    if old_prefix != new_prefix:
        # Only import changes are eligible. Package, file annotations, and
        # other prefix changes can alter resolution throughout the file.
        if IMPORT_LINE.sub("", old_prefix).strip() != IMPORT_LINE.sub("", new_prefix).strip():
            return None
        old_imports = set(IMPORT_LINE.findall(old_prefix))
        new_imports = set(IMPORT_LINE.findall(new_prefix))
        imports = old_imports ^ new_imports
        if not imports <= SCOPED_IMPORTS:
            return None
        for item in imports:
            pattern = r"\b" + re.escape(item.rsplit(".", 1)[1]) + r"\b"
            # An import may affect a declaration even when its text is unchanged.
            affected = {name for bodies in (before, after) for name, body in bodies.items()
                        if re.search(pattern, body)}
            changed.update(affected)
    return changed or None


def shared_ui_affected(path, base, current):
    try:
        old = declarations(git("show", base + ":" + path))
        new = declarations(git("show", current + ":" + path))
        changed = changed_declarations(old, new)
        if changed is None:
            return set(UI)
        groups = set()
        # Search references in both trees, including references from shared helpers.
        for revision in (base, current):
            pending = set(changed)
            seen = set()
            while pending:
                name = pending.pop()
                if name in seen:
                    continue
                seen.add(name)
                pattern = r"\b" + name + r"\b"
                # git grep exit 1 means no match; any other error is conservative.
                try:
                    hits = git("grep", "-l", "-E", pattern, revision, "--", BASE).splitlines()
                except subprocess.CalledProcessError as exc:
                    if exc.returncode == 1:
                        continue
                    raise
                for hit in hits:
                    caller = hit.split(":", 1)[1]
                    if caller.removeprefix(BASE + "ui/") in SHARED_UI:
                        parsed = declarations(git("show", revision + ":" + caller))
                        if not parsed or re.search(pattern, parsed[0]):
                            return set(UI)
                        pending.update(n for n, body in parsed[1].items()
                                       if n != name and re.search(pattern, body))
                    else:
                        groups.update(ui_affected(caller))
                    if groups == set(UI):
                        return groups
        return groups or set(UI)
    except (subprocess.SubprocessError, OSError, ValueError, IndexError):
        return set(UI)


def scenarios_for_groups(groups):
    return {name for group in groups for name in UI[group]}


AUTH.update(name for name in NEW_SCENARIOS if name != "profile-search-settings")

# Exact blob-to-blob transitions preserve evidence only for reviewed tooling
# changes. Any later edit is a normal dependency change, never a bypass.
TRANSITIONS = json.loads(Path(__file__).with_name("ci-evidence-transitions.json").read_text(encoding="utf-8"))

def reviewed_transition(path, base, current, kind):
    rule = TRANSITIONS.get(path)
    if rule is None:
        return None
    def blob(revision):
        entry = git("ls-tree", revision, "--", path).split()
        if not entry:
            return None
        if len(entry) < 4 or entry[1] != "blob":
            raise ValueError("Not a file")
        return entry[2]
    try:
        old_blob = blob(base)
        if blob(current) == rule["after"]:
            if old_blob == rule["before"]:
                impact = set(rule[kind])
            elif old_blob in rule.get("alternatives", {}):
                impact = set(rule["alternatives"][old_blob][kind])
            else:
                return None
            if impact <= (SCENARIOS if kind == "ui" else UNIT):
                return impact
    except (subprocess.SubprocessError, OSError, ValueError, KeyError):
        pass
    return None


def domain_impact(path, base, current, kind):
    transition = reviewed_transition(path, base, current, kind)
    if transition is not None:
        return transition
    if path in CONFIG["path_domains"]:
        return set(CONFIG["domains"][CONFIG["path_domains"][path]][kind])
    mapped = CONFIG["member_domains"].get(path.removeprefix(BASE))
    if mapped and path.startswith(BASE):
        try:
            changed = MEMBER_SCOPE.changed_members(git("show", base + ":" + path),
                                                   git("show", current + ":" + path), set(mapped))
            if changed:
                return {item for method in changed for item in CONFIG["domains"][mapped[method]][kind]}
        except (subprocess.SubprocessError, OSError, ValueError):
            pass
    return None



def nonfunctional_change(path, base, current):
    if path not in {"gradle.properties", ".github/workflows/figma-redesign-apk.yml",
                    ".github/workflows/multi-catalog-checks.yml"}:
        return False
    try:
        before, after = (git("show", rev + ":" + path) for rev in (base, current))
        if path == "gradle.properties":
            def properties(source):
                lines = source.splitlines()
                if any(line.rstrip().endswith("\\") for line in lines):
                    return None
                return [line for line in lines if line.strip() and not line.lstrip().startswith(("#", "!"))]
            old, new = properties(before), properties(after)
            return old is not None and new is not None and old == new
        def body(source):
            lines = source.splitlines()
            if lines and re.fullmatch(r"name: [^#]+", lines[0]):
                return lines[1:]
            return None
        old, new = body(before), body(after)
        return old is not None and new is not None and old == new
    except (subprocess.SubprocessError, OSError, ValueError):
        return False

def unit_scenario_affected(path, base, current, migration=False):
    if nonfunctional_change(path, base, current):
        return set()
    impact = domain_impact(path, base, current, "unit")
    return unit_affected(path, migration) if impact is None else impact


def scenario_affected(path, base, current, migration=False):
    if nonfunctional_change(path, base, current):
        return set()
    impact = domain_impact(path, base, current, "ui")
    if impact is not None:
        return impact
    name = path.removeprefix(BASE + "ui/")
    if path == CONFIG_PATH:
        # Changes to the dependency contract affect only entries whose rules
        # changed. Use both old and new coverage; unknown schema fails closed.
        try:
            before = json.loads(git("show", base + ":" + path))
            after = json.loads(git("show", current + ":" + path))
            sections = {"groups", "files", "declarations", "domains", "member_domains", "path_domains"}
            if not set(before) <= sections or set(after) != sections:
                return set(SCENARIOS)
            result = set()
            for section in ("groups", "files", "declarations"):
                a, b = before[section], after[section]
                for key in a.keys() | b.keys():
                    if a.get(key) == b.get(key):
                        continue
                    for val in (a.get(key), b.get(key)):
                        if val is None:
                            continue
                        if section == "groups":
                            result.update(scenarios_for_groups(val))
                        elif section == "files":
                            result.update(val)
                        else:
                            result.update(n for names in val.values() for n in names)
            for section in ("domains", "member_domains", "path_domains"):
                a, b = before.get(section, {}), after[section]
                for key in a.keys() | b.keys():
                    if a.get(key) == b.get(key):
                        continue
                    for cfg, val in ((before, a.get(key)), (after, b.get(key))):
                        if val is None:
                            continue
                        if section == "domains":
                            result.update(val["ui"])
                        else:
                            domains = val.values() if section == "member_domains" else [val]
                            for domain in domains:
                                result.update(cfg["domains"][domain]["ui"])
            return result if result <= SCENARIOS else set(SCENARIOS)
        except (subprocess.SubprocessError, OSError, ValueError, TypeError, KeyError):
            return set(SCENARIOS)
    if name in CONFIG["declarations"]:
        try:
            old = declarations(git("show", base + ":" + path))
            new = declarations(git("show", current + ":" + path))
            changed = changed_declarations(old, new)
            mapped = CONFIG["declarations"][name]
            if changed and changed <= mapped.keys():
                return {screen for symbol in changed for screen in mapped[symbol]}
        except (subprocess.SubprocessError, OSError, ValueError):
            pass
        # Files containing exported shared helpers must not fall back to only
        # their owning screen when a change cannot be classified.
        if name in {"ArchiveScreen.kt", "ProductsScreen.kt", "ShoppingScreen.kt", "FreshCutComponents.kt"}:
            return set(SCENARIOS)
    if name in SHARED_UI:
        return scenarios_for_groups(shared_ui_affected(path, base, current))
    if name in CONFIG["files"]:
        return set(CONFIG["files"][name])
    return scenarios_for_groups(ui_affected(path, migration))


def expand_ui_evidence(data):
    if data.get("schema") == 2:
        # Prior two-theme evidence also proves the canonical light theme.
        if data.get("capture_themes", ["light", "dark"]) not in (["light"], ["light", "dark"]):
            return None
        return {name: sha for name, sha in data["passed"].items() if name in SCENARIOS}
    if data.get("schema") == 1:
        return {name: sha for group, sha in data["passed"].items() if group in UI for name in UI[group] if name not in NEW_SCENARIOS}
    return None


def selected(evidence, all_groups, affected, current, full=False):
    keep = {}
    impacts = {}
    if not full:
        for group, base in evidence.items():
            if group not in all_groups or not re.fullmatch(r"[0-9a-f]{40}", str(base)):
                continue
            try:
                git("merge-base", "--is-ancestor", base, current)
                paths = git("diff", "--name-only", "--no-renames", base, current).splitlines()
                migration = base == LEGACY_SHA and git("rev-parse", current + ":scripts/capture-ui.py") == MIGRATION_CAPTURE_BLOB
                def impact(path):
                    key = (base, path)
                    if key not in impacts:
                        if affected in (scenario_affected, unit_scenario_affected):
                            impacts[key] = affected(path, base, current, migration)
                        elif affected is ui_affected and path.removeprefix(BASE + "ui/") in SHARED_UI:
                            impacts[key] = shared_ui_affected(path, base, current)
                        else:
                            impacts[key] = affected(path, migration)
                    return impacts[key]
                reasons = [path for path in paths if group in impact(path)]
                if not reasons:
                    keep[group] = base
                elif affected is scenario_affected:
                    print("UI scenario", group, "changed:", ", ".join(reasons))
            except (subprocess.SubprocessError, OSError):
                pass
    return sorted(set(all_groups) - keep.keys()), keep


def groups_from_manifest(manifest, commit):
    if manifest.get("commit") != commit or not manifest.get("auth_complete"):
        return {}
    by_key = collections.defaultdict(list)
    for row in manifest.get("screens", []):
        by_key[row["theme"], row["screen"]].append(row)
    return {group: commit for group, names in UI.items()
            if all(len(by_key[theme, name]) == 1 and by_key[theme, name][0]["status"] == "captured"
                   for theme in ("light", "dark") for name in names)}


def previous(repo, branch, include_ui=True):
    unit, ui = {}, {}
    # Normal beta builds do not download old UI artifacts or run UI checks.
    found = set() if include_ui else {"ui"}
    # Uploaded evidence is usable while unrelated maintenance keeps the run pending.
    runs = gh(f"repos/{repo}/actions/workflows/figma-redesign-apk.yml/runs?branch={branch}&per_page=30")["workflow_runs"]
    # The legacy successful signed build and partial capture are useful initial
    # evidence. They are verified through the API, not blindly assumed.
    current_run = os.getenv("GITHUB_RUN_ID")
    ids = [r["id"] for r in runs if str(r["id"]) != current_run]
    if branch == "beta" and LEGACY_RUN not in ids:
        ids.append(LEGACY_RUN)
    for rid in ids:
        try:
            artifacts = gh(f"repos/{repo}/actions/runs/{rid}/artifacts")["artifacts"]
            names = {a["name"] for a in artifacts if not a["expired"]}
            for kind, target in (("unit", unit), ("ui", ui)):
                name = "ci-" + kind + "-evidence"
                if name in names and kind not in found:
                    with tempfile.TemporaryDirectory() as tmp:
                        run("gh", "run", "download", str(rid), "--repo", repo, "--name", name, "--dir", tmp)
                        data = json.loads((Path(tmp) / (kind + "-evidence.json")).read_text())
                        evidence = expand_ui_evidence(data) if kind == "ui" else (
                            data["passed"] if data.get("schema") == 1 else None)
                        if kind == "ui" and evidence == {}:
                            # A setup-only failure did not execute a UI assertion.
                            # Keep searching for actual capture evidence; ancestry and
                            # dependency checks still apply to every reused scenario.
                            jobs = gh(f"repos/{repo}/actions/runs/{rid}/jobs")["jobs"]
                            if any(j["name"] == "ui-handoff" and j.get("conclusion") == "failure"
                                   and any(s["name"] == "Capture real release UI" and s.get("conclusion") == "skipped"
                                           for s in j.get("steps", [])) for j in jobs):
                                print("Skipping setup-only empty UI evidence for run", rid)
                                continue
                        if isinstance(evidence, dict):
                            # Never fill failed or missing scenarios from older snapshots.
                            target.update(evidence)
                            found.add(kind)
            if rid == LEGACY_RUN:
                jobs = gh(f"repos/{repo}/actions/runs/{rid}/jobs")["jobs"]
                if "unit" not in found and any(j["name"] == "build" and j["conclusion"] == "success" and j["head_sha"] == LEGACY_SHA for j in jobs):
                    unit.update({group: LEGACY_SHA for group in UNIT})
                    found.add("unit")
                if "ui" not in found and "fresh-cut-ui-handoff" in names:
                    with tempfile.TemporaryDirectory() as tmp:
                        run("gh", "run", "download", str(rid), "--repo", repo, "--name", "fresh-cut-ui-handoff", "--dir", tmp)
                        manifest = json.loads((Path(tmp) / "manifest.json").read_text())
                        ui.update(expand_ui_evidence({"schema": 1, "passed": groups_from_manifest(manifest, LEGACY_SHA)}))
                        found.add("ui")
            if found == {"unit", "ui"}:
                break
        except (subprocess.SubprocessError, OSError, ValueError, KeyError) as exc:
            print("Evidence unavailable for run", rid, type(exc).__name__)
    return unit, ui


def write(path, data):
    Path(path).write_text(json.dumps(data, indent=2, ensure_ascii=False), encoding="utf-8")


def ui_policy(branch, requested=False, full_audit=False):
    """Stable always captures everything; beta captures only on request."""
    if branch == "main" or full_audit:
        return "full"
    if requested:
        return "incremental"
    return "off"


def planned_ui(evidence, current, policy):
    if policy == "off":
        # No evidence is claimed for a skipped suite.
        return [], {}
    if policy not in {"full", "incremental"}:
        raise ValueError("Unknown UI policy: " + policy)
    return selected(evidence, SCENARIOS, scenario_affected, current, policy == "full")


def plan():
    current = os.environ["GITHUB_SHA"]
    branch = os.environ["GITHUB_REF_NAME"]
    full = branch == "main"
    full_ui_audit = os.getenv("FULL_UI_AUDIT", "").lower() == "true"
    ui_requested = os.getenv("UI_CHECK", "").lower() == "true"
    policy = ui_policy(branch, ui_requested, full_ui_audit)
    # The canonical Android capture is Light on every branch, including full audits.
    # Both Pixso mode keys remain registered; they share geometry and semantic tokens.
    themes = ["light"]
    registry = json.loads(Path("design/pixso-sync.json").read_text())
    registered = {r["key"] for r in registry["screens"]}
    names = [name for group in UI.values() for name in group]
    expected = {t+"/"+n for t in ("light", "dark") for n in names}
    if len(names) != len(set(names)) or len(registry["screens"]) != len(registered) or registered != expected:
        raise RuntimeError(f"CI scope mismatch: missing={sorted(expected - registered)}, extra={sorted(registered - expected)}, duplicates={len(names)-len(set(names))}/{len(registry['screens'])-len(registered)}")
    try:
        old_unit, old_ui = ({}, {}) if full else previous(
            os.environ["GITHUB_REPOSITORY"], branch, include_ui=policy == "incremental")
    except (subprocess.SubprocessError, OSError, ValueError, KeyError):
        old_unit, old_ui = {}, {}
    units, unit_keep = selected(old_unit, UNIT, unit_scenario_affected, current, full)
    screens, ui_keep = planned_ui(old_ui, current, policy)
    groups = sorted(group for group, names in UI.items() if set(names) & set(screens))
    result = {"commit": current, "full": full, "full_ui_audit": full_ui_audit, "ui_policy": policy, "capture_themes": themes, "unit": units, "ui": groups, "screens": screens,
              "unit_keep": unit_keep, "ui_keep": ui_keep}
    write("ci-plan.json", result)
    print(json.dumps(result, ensure_ascii=False))
    with open(os.environ["GITHUB_OUTPUT"], "a") as output:
        output.write("screens=" + ",".join(screens) + "\n")
        output.write("ui_required=" + str(bool(screens)).lower() + "\n")
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as out:
        ui_summary = ("skipped by policy (explicit request required)" if policy == "off" else
                      f"{len(screens)*len(themes)}/{len(names)*len(themes)} captures ({', '.join(themes)}; {policy})")
        out.write(f"## CI scope ({'stable/full' if full else 'beta/incremental'})\n"
                  f"JVM: {len(units)}/{len(UNIT)} groups; UI: {ui_summary}.\n"
                  f"Selected JVM: {', '.join(units) or 'none'}; UI: {', '.join(groups) or 'none'}.\n")


def test_classes():
    result = {group: set() for group in UNIT}
    for file in sorted(Path(TEST).rglob("*.kt")):
        rel = file.relative_to(TEST)
        group = rel.parts[0] if len(rel.parts) > 1 else "root"
        if group not in result:
            raise RuntimeError("Unmapped JVM test: " + str(file))
        source = file.read_text(encoding="utf-8")
        package = re.search(r"^package\s+([\w.]+)", source, re.M)
        classes = re.findall(r"^(?:public\s+|internal\s+)?class\s+(\w+)", source, re.M)
        if package and classes:
            result[group].update(package.group(1) + "." + name for name in classes)
        else:
            raise RuntimeError("Cannot identify JVM test class: " + str(file))
    return result


def successful_test_classes(directory):
    passed, failed = set(), set()
    for path in directory.glob("TEST-*.xml"):
        try:
            suite = ET.parse(path).getroot()
            name = suite.attrib["name"]
            if (int(suite.attrib.get("tests", 0)) > int(suite.attrib.get("skipped", 0))
                    and int(suite.attrib.get("failures", 0)) == 0
                    and int(suite.attrib.get("errors", 0)) == 0):
                passed.add(name)
            else:
                failed.add(name)
        except (OSError, ValueError, KeyError, ET.ParseError):
            continue
    return passed - failed


def unit(plan):
    groups = set(plan["unit"])
    passed = dict(plan["unit_keep"])
    command = ["./gradlew", ":app:testDebugUnitTest", "--stacktrace", "--build-cache"]
    expected = test_classes() if groups else {}
    if groups and not plan["full"]:
        for name in sorted(set().union(*(expected[g] for g in groups))):
            command.extend(["--tests", name])
        if "--tests" not in command:
            raise RuntimeError("No JVM tests mapped to selected groups")
    directory = Path("app/build/test-results/testDebugUnitTest")
    try:
        if groups:
            shutil.rmtree(directory, ignore_errors=True)
            subprocess.run(command, check=True)
            completed = successful_test_classes(directory)
            if any(not expected[g] or not expected[g] <= completed for g in groups):
                raise RuntimeError("Selected JVM group has incomplete test evidence")
    finally:
        if groups:
            completed = successful_test_classes(directory)
            passed.update({g: plan["commit"] for g in groups if expected[g] and expected[g] <= completed})
        write("unit-evidence.json", {"schema": 1, "passed": passed})


def verify_ui(plan):
    themes = plan["capture_themes"]
    expected_themes = ["light"]
    if themes != expected_themes:
        raise RuntimeError("Unexpected capture theme policy")
    root = Path("ui-handoff")
    manifest_path = root / "manifest.json"
    if not manifest_path.is_file():
        # No new UI evidence exists when setup/build/capture failed.
        # Preserve only previously proven groups and fail the release gate.
        write("ui-evidence.json", {"schema": 2, "capture_themes": themes, "passed": dict(plan["ui_keep"])})
        root.mkdir(parents=True, exist_ok=True)
        report = {"commit": plan["commit"], "selected": len(plan["screens"]) * len(themes),
                  "reused_scenarios": plan["ui_keep"], "passed_scenarios": plan["ui_keep"],
                  "visual_parity_verified": False,
                  "errors": ["UI capture manifest missing: setup, build or capture did not finish"],
                  "passed": False}
        write(root / "release-gate.json", report)
        print(json.dumps(report, ensure_ascii=False))
        raise SystemExit(1)
    manifest = json.loads(manifest_path.read_text())
    registry = json.loads(Path("design/pixso-sync.json").read_text())
    spec = importlib.util.spec_from_file_location("gate", Path(__file__).with_name("ui-release-gate.py"))
    gate = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(gate)
    # Each scenario earns its own evidence; a representative component state
    # never stamps other scenarios as freshly captured.
    passed = dict(plan["ui_keep"])
    errors = []
    for screen in plan["screens"]:
        names = {screen}
        subset = {"screens": [row for row in registry["screens"] if row["screen"] in names and row["key"].split("/", 1)[0] in themes]}
        records = [row for row in manifest["screens"] if row["screen"] in names]
        auth = not bool(names & AUTH) or manifest.get("auth_complete") is True
        local = {**manifest, "screens": records, "coverage_complete": True, "auth_complete": auth}
        report = gate.check(subset, local, root, plan["commit"], len(names)*len(themes), themes=themes)
        if report["passed"]:
            passed[screen] = plan["commit"]
        else:
            errors.extend(report["errors"])
    write("ui-evidence.json", {"schema": 2, "capture_themes": themes, "passed": passed})
    scope_ok = (manifest.get("scope_complete") is True and manifest.get("selected_screens") == plan["screens"]
                and manifest.get("capture_themes") == themes
                and {(row["theme"], row["screen"]) for row in manifest["screens"]} ==
                    {(theme, screen) for theme in themes for screen in plan["screens"]}
                and len(manifest["screens"]) == len(themes) * len(plan["screens"]))
    if plan["full"] or plan.get("full_ui_audit"):
        complete = gate.check(gate.capture_registry(registry, themes), manifest, root,
                              plan["commit"], len(SCENARIOS) * len(themes), themes=themes)
        errors.extend(complete["errors"])
    if not scope_ok:
        errors.append("Selected capture scope did not complete")
    if set(passed) != SCENARIOS:
        errors.append("Incomplete current/reusable scenario evidence")
    report = {"commit": plan["commit"], "capture_themes": themes, "selected": len(plan["screens"])*len(themes),
              "reused_scenarios": plan["ui_keep"], "passed_scenarios": passed,
              "visual_parity_verified": False, "errors": errors, "passed": not errors}
    write(root / "release-gate.json", report)
    print(json.dumps(report, ensure_ascii=False))
    if errors:
        raise SystemExit(1)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["plan", "unit", "verify-ui"])
    args = parser.parse_args()
    if args.action == "plan":
        plan()
    else:
        current = json.loads(Path("ci-plan.json").read_text())
        if current["commit"] != os.environ["GITHUB_SHA"]:
            raise RuntimeError("CI plan commit mismatch")
        (unit if args.action == "unit" else verify_ui)(current)


if __name__ == "__main__":
    main()
