"""Scope planner regression tests; no Android or remote API needed."""
import importlib.util
from pathlib import Path
import subprocess
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("scope", Path(__file__).with_name("ci-scope.py"))
scope = importlib.util.module_from_spec(spec)
spec.loader.exec_module(scope)
BASE = "a" * 40
HEAD = "b" * 40


class ScopeTests(unittest.TestCase):
    def test_unique_scenario_groups(self):
        names = [name for group in scope.UI.values() for name in group]
        self.assertEqual(len(names), len(set(names)))
        self.assertIn("notifications-populated", scope.UI["shopping"])
        self.assertIn("group-list-edit", scope.UI["groups"])

    def test_legacy_partial_manifest_retains_only_complete_groups(self):
        rows = [{"theme": t, "screen": n, "status": "captured"}
                for t in ("light", "dark") for names in scope.UI.values() for n in names]
        rows = [r for r in rows if r["screen"] != "group-create-user"]
        result = scope.groups_from_manifest({"commit": BASE, "auth_complete": True, "screens": rows}, BASE)
        self.assertNotIn("groups", result)
        self.assertIn("stores", result)
        self.assertEqual(len(result), 7)

    def test_select_only_changed_groups(self):
        evidence = {g: BASE for g in scope.UI}
        with patch.object(scope, "git", side_effect=lambda *a: (
                scope.BASE + "ui/SupabasePanel.kt" if a[0] == "diff" else "")):
            selected, reused = scope.selected(evidence, scope.UI, scope.ui_affected, HEAD)
        self.assertEqual(selected, ["groups"])
        self.assertEqual(len(reused), 7)

    def test_missing_evidence_never_skipped(self):
        selected, reused = scope.selected({}, scope.UI, scope.ui_affected, HEAD)
        self.assertEqual(set(selected), set(scope.UI))
        self.assertFalse(reused)

    def test_stable_never_reuses(self):
        with patch.object(scope, "git") as git:
            selected, reused = scope.selected({g: BASE for g in scope.UNIT}, scope.UNIT, scope.unit_affected, HEAD, True)
        self.assertEqual(set(selected), scope.UNIT)
        self.assertFalse(reused)
        git.assert_not_called()

    def test_unrelated_commit_rechecks(self):
        with patch.object(scope, "git", side_effect=subprocess.CalledProcessError(1, "git")):
            selected, reused = scope.selected({"groups": BASE}, scope.UI, scope.ui_affected, HEAD)
        self.assertIn("groups", selected)
        self.assertFalse(reused)

    def test_common_ui_invalidates_all(self):
        self.assertEqual(scope.ui_affected(scope.BASE + "ui/AppSheet.kt"), set(scope.UI))

    def test_changed_test_only_its_jvm_group(self):
        path = scope.TEST + "data/BarcodeRulesTest.kt"
        self.assertEqual(scope.unit_affected(path), {"data"})
        self.assertEqual(scope.ui_affected(path), set())

    def test_migration_does_not_ignore_later_capture_changes(self):
        self.assertEqual(scope.ui_affected("scripts/capture-ui.py", True), {"groups", "stores"})
        self.assertEqual(scope.ui_affected("scripts/capture-ui.py", False), set(scope.UI))

    def test_failed_group_does_not_reuse(self):
        rows = [{"theme": t, "screen": n, "status": "captured"}
                for t in ("light", "dark") for names in scope.UI.values() for n in names]
        rows[0]["status"] = "not_reached"
        result = scope.groups_from_manifest({"commit": BASE, "auth_complete": True, "screens": rows}, BASE)
        self.assertNotIn("onboarding", result)


if __name__ == "__main__":
    unittest.main()
