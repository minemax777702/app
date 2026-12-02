"""Scope planner regression tests; no Android or remote API needed."""
import importlib.util
import json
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

    def test_shared_refactor_components_not_narrowed_by_stale_registry(self):
        names = {"AppCard.kt", "AppRowText.kt", "AppSelectionControls.kt", "AppStates.kt",
                 "ProductSearchField.kt", "ProductPickerSheet.kt", "AppMetricCard.kt",
                 "AppQuantityControl.kt", "LocalProductSearchIndex.kt", "UiFormat.kt"}
        for name in names:
            self.assertIn(name, scope.SHARED_UI)
            self.assertNotIn(name, scope.CONFIG["files"])
            self.assertNotIn(scope.BASE + "ui/" + name, scope.CONFIG["path_domains"])
        with patch.object(scope, "shared_ui_affected", return_value={"shopping", "groups"}):
            self.assertEqual(scope.scenario_affected(scope.BASE + "ui/AppCard.kt", BASE, HEAD),
                             set(scope.UI["shopping"] + scope.UI["groups"]))

    def test_new_receipt_scenarios_are_registered_and_auth_required(self):
        new = {"receipt-review", "receipt-missing", "archive-barcodes", "receipt-import", "receipt-create-preview"}
        self.assertTrue(new <= scope.SCENARIOS)
        self.assertTrue(new <= scope.AUTH)
        self.assertTrue(new <= set(scope.NEW_SCENARIOS))
        self.assertTrue(new <= set(scope.CONFIG["domains"]["archive_write"]["ui"]))

    def test_new_admin_routes_match_registry_and_auth_scope(self):
        admin = set(["admin-users","admin-lists","admin-catalog-empty","admin-catalog-duplicates","admin-alias-create","admin-catalog","admin-catalog-duplicates-found","admin-alias-edit","admin-merge-stores","admin-merge-stores-conflict","admin-merge-products","admin-merge-products-preview","admin-merge-stores-preview","admin-merge-products-conflict","admin-mcp","admin-mcp-fields","admin-mcp-json","admin-mcp-request"])
        self.assertTrue(admin <= scope.SCENARIOS and admin <= scope.AUTH and admin <= set(scope.NEW_SCENARIOS))
        registry = json.loads((Path(__file__).parent.parent / 'design/pixso-sync.json').read_text(encoding='utf-8'))
        self.assertEqual({row['key'] for row in registry['screens']}, {theme+'/'+name for theme in ('light', 'dark') for name in scope.SCENARIOS})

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


    def test_shared_component_transitive_references(self):
        shared = scope.BASE + "ui/FreshCutComponents.kt"
        old = "package ui\n\nfun Progress() { old() }\n\nfun Wrapper() { Progress() }\n"
        new = old.replace("old()", "new()")
        def git(*args):
            if args[0] == "show":
                return old if args[1].startswith(BASE) else new
            if args[0] == "grep":
                rev = args[4]
                if args[3] == r"\bProgress\b":
                    return rev + ":" + shared
                if args[3] == r"\bWrapper\b":
                    return rev + ":" + shared + "\n" + rev + ":" + scope.BASE + "ui/AppUpdateSheet.kt"
                raise AssertionError(args)
            raise AssertionError(args)
        with patch.object(scope, "git", side_effect=git):
            self.assertEqual(scope.shared_ui_affected(shared, BASE, HEAD), {"profile"})

    def test_admin_dashboard_only_its_groups(self):
        path = scope.BASE + "ui/AdminDashboard.kt"
        self.assertEqual(scope.ui_affected(path), {"groups"})
        self.assertEqual(scope.unit_affected(path), {"cloud", "ui"})

    def test_new_generic_declaration_and_explicit_compose_import(self):
        old = "package ui\n\nfun Existing() {}\n"
        new = ("package ui\nimport androidx.compose.material3.HorizontalDivider\n\n"
               "fun Existing() {}\n\nfun <T> NewRow(value: T) { HorizontalDivider() }\n")
        # git() strips trailing whitespace; appending a declaration must not
        # invalidate its unchanged predecessor.
        self.assertEqual(scope.changed_declarations(scope.declarations(old.strip()), scope.declarations(new.strip())),
                         {"NewRow"})

    def test_import_affects_unchanged_declaration(self):
        old = "package ui\n\nfun Existing() { Text() }\n"
        new = old.replace("package ui\n", "package ui\nimport androidx.compose.material3.Text\n")
        self.assertEqual(scope.changed_declarations(scope.declarations(old), scope.declarations(new)),
                         {"Existing"})

    def test_new_shared_generic_helper_follows_callers(self):
        shared = scope.BASE + "ui/FreshCutComponents.kt"
        old = "package ui\n\nfun Existing() {}\n"
        new = ("package ui\nimport androidx.compose.material3.HorizontalDivider\n\n"
               "fun Existing() {}\n\nfun <T> NewRow(value: T) { HorizontalDivider() }\n")
        def git(*args):
            if args[0] == "show":
                return old if args[1].startswith(BASE) else new
            if args[0] == "grep":
                if args[4] == BASE:
                    raise subprocess.CalledProcessError(1, "git grep")
                return HEAD + ":" + shared + "\n" + HEAD + ":" + scope.BASE + "ui/AdminDashboard.kt"
            raise AssertionError(args)
        with patch.object(scope, "git", side_effect=git):
            self.assertEqual(scope.shared_ui_affected(shared, BASE, HEAD), {"groups"})

    def test_removed_shared_helper_is_traced(self):
        old = "package ui\n\nfun Existing() {}\n\nfun Removed() {}\n"
        new = "package ui\n\nfun Existing() {}\n"
        self.assertEqual(scope.changed_declarations(scope.declarations(old), scope.declarations(new)),
                         {"Removed"})

    def test_overloads_remain_conservative(self):
        old = "package ui\n\nfun Existing() {}\n"
        new = old + "\nfun Existing(value: Int) {}\n"
        self.assertIsNone(scope.changed_declarations(scope.declarations(old), scope.declarations(new)))

    def test_extension_and_operator_fallback(self):
        for source in ("package ui\nfun Modifier.action() {}\n",
                       "package ui\noperator fun invoke() {}\n"):
            self.assertIsNone(scope.declarations(source))

    def test_shared_unknown_import_change_invalidates_all(self):
        shared = scope.BASE + "ui/FreshCutComponents.kt"
        old = "package ui\n\nfun Progress() {}\n"
        new = "package ui\nimport other.Progress\n\nfun Progress() {}\n"
        with patch.object(scope, "git", side_effect=[old, new]):
            self.assertEqual(scope.shared_ui_affected(shared, BASE, HEAD), set(scope.UI))

    def test_changed_test_only_its_jvm_group(self):
        path = scope.TEST + "data/BarcodeRulesTest.kt"
        self.assertEqual(scope.unit_affected(path), {"data"})
        self.assertEqual(scope.ui_affected(path), set())

    def test_migration_does_not_ignore_later_capture_changes(self):
        self.assertEqual(scope.ui_affected("scripts/capture-ui.py", True), {"groups", "stores"})
        self.assertEqual(scope.ui_affected("scripts/capture-ui.py", False), set(scope.UI))

    def test_scenario_evidence_migrates_without_claiming_other_screens(self):
        old = scope.expand_ui_evidence({"schema": 1, "passed": {"archive": BASE}})
        self.assertEqual(old, {name: BASE for name in scope.UI["archive"] if name not in scope.NEW_SCENARIOS})
        self.assertEqual(scope.expand_ui_evidence({"schema": 2, "passed": {"archive-expanded": HEAD}}),
                         {"archive-expanded": HEAD})

    def test_local_archive_card_checks_one_scenario(self):
        path = scope.BASE + "ui/ArchiveScreen.kt"
        old = "package ui\n\nprivate fun ArchiveCard() { old() }\n"
        new = old.replace("old()", "new()")
        with patch.object(scope, "git", side_effect=[old, new]):
            self.assertEqual(scope.scenario_affected(path, BASE, HEAD), {"archive-expanded", "archive-edit", "archive-purchase-edit", "receipt-print", "receipt-review", "receipt-missing", "archive-barcodes", "receipt-import"})

    def test_shared_root_header_checks_representative_states(self):
        path = scope.BASE + "ui/FreshCutComponents.kt"
        old = "package ui\n\nfun FreshCutRootHeader() { old() }\n"
        new = old.replace("old()", "new()")
        # A reviewed-transition rule may exist for the real file. Synthetic
        # revisions must miss that exact-blob rule, then use declaration analysis.
        def git(*args):
            if args[0] == "ls-tree":
                return "100644 blob " + "0" * 40 + "\t" + path
            if args[0] == "show":
                return old if args[1].startswith(BASE + ":") else new
            raise AssertionError("Unexpected git call: " + repr(args))
        with patch.object(scope, "git", side_effect=git):
            self.assertEqual(scope.scenario_affected(path, BASE, HEAD),
                             {"profile", "catalog-populated", "archive-populated"})

    def test_one_scenario_change_reuses_other_evidence(self):
        path = scope.BASE + "ui/ArchiveScreen.kt"
        def git(*args):
            if args[0] == "diff":
                return path
            if args[0] == "show":
                return "package ui\nprivate fun ArchiveCard() { " + ("old()" if args[1].startswith(BASE) else "new()") + " }"
            return ""
        with patch.object(scope, "git", side_effect=git):
            selected, reused = scope.selected({n: BASE for n in scope.SCENARIOS},
                                              scope.SCENARIOS, scope.scenario_affected, HEAD)
        self.assertEqual(set(selected), {"archive-expanded", "archive-edit", "archive-purchase-edit", "receipt-print", "receipt-review", "receipt-missing", "archive-barcodes", "receipt-import"})
        self.assertEqual(set(reused), set(scope.SCENARIOS) - set(selected))

    def test_stable_still_selects_every_scenario(self):
        selected, reused = scope.selected({n: BASE for n in scope.SCENARIOS},
                                          scope.SCENARIOS, scope.scenario_affected, HEAD, True)
        self.assertEqual(set(selected), scope.SCENARIOS)
        self.assertFalse(reused)

    def test_unknown_shared_header_change_is_conservative(self):
        path = scope.BASE + "ui/ArchiveScreen.kt"
        old = "package ui\nfun HeaderButton() {}"
        new = "package ui\nimport unknown.Extension\nfun HeaderButton() {}"
        with patch.object(scope, "git", side_effect=[old, new]):
            self.assertEqual(scope.scenario_affected(path, BASE, HEAD), scope.SCENARIOS)

    def test_archive_member_change_narrows_both_suites(self):
        path = scope.BASE + "data/ShoppingRepository.kt"
        old = 'class Repo {\n    fun unchanged() = "}"\n\n    internal suspend fun editArchivePurchase() {\n        old()\n    }\n}\n'
        new = old.replace("old()", "new()")
        with patch.object(scope, "git", side_effect=[old, new]):
            self.assertEqual(scope.scenario_affected(path, BASE, HEAD),
                             set(scope.CONFIG["domains"]["archive_write"]["ui"]))
        with patch.object(scope, "git", side_effect=[old, new]):
            self.assertEqual(scope.unit_scenario_affected(path, BASE, HEAD), {"data", "ui", "sync"})

    def test_unknown_member_or_import_does_not_narrow(self):
        path = scope.BASE + "data/ShoppingRepository.kt"
        old = 'package x\nclass Repo {\n    fun unchanged() = 1\n\n    fun editArchivePurchase() = 2\n}\n'
        for new in (old.replace("= 1", "= 3"), old.replace("package x", "package x\nimport y.z")):
            with patch.object(scope, "git", side_effect=[old, new]):
                self.assertEqual(scope.scenario_affected(path, BASE, HEAD), scope.SCENARIOS)

    def test_added_receipt_methods_preserve_unrelated_members(self):
        before = 'class Cloud {\n    private fun sessionRpc() = 1\n}\n'
        after = before.replace("    private fun sessionRpc", "    suspend fun receiptApiConfigured() = true\n\n    private fun sessionRpc")
        self.assertEqual(scope.MEMBER_SCOPE.changed_members(before, after, {"receiptApiConfigured"}),
                         {"receiptApiConfigured"})

    def test_member_scope_preserves_multiline_literal_changes(self):
        before = 'class Repo {\n    val text = """first\n\nsecond"""\n    fun editArchivePurchase() = 1\n}\n'
        after = before.replace("first\n\nsecond", "first\nsecond").replace("= 1", "= 2")
        self.assertIsNone(scope.MEMBER_SCOPE.changed_members(before, after, {"editArchivePurchase"}))

    def test_actual_receipt_member_changes_when_history_available(self):
        cases = [
            ("data/ShoppingRepository.kt", "a50887c706fc1709d661b944933db0fbd39d6b3d",
             "4aff4b0d4cf795221203549dfb4091e121ecd47d", {"editArchivePurchase"}),
            ("ui/ShoppingViewModel.kt", "a50887c706fc1709d661b944933db0fbd39d6b3d",
             "0a82b68b23ca4ed0708aeebd903a271540bc2d34",
             {"receiptToken", "hasReceiptApiToken", "saveReceiptApiToken", "removeReceiptApiToken", "fetchReceipt", "editArchivePurchase"}),
            ("cloud/SupabaseCloud.kt", "4aff4b0d4cf795221203549dfb4091e121ecd47d",
             "0a82b68b23ca4ed0708aeebd903a271540bc2d34",
             {"receiptApiCall", "receiptApiConfigured", "setReceiptApiToken", "fetchSharedReceipt"}),
        ]
        for path, base, head, expected in cases:
            full_path = scope.BASE + path
            try:
                before, after = (scope.git("show", revision + ":" + full_path) for revision in (base, head))
            except subprocess.CalledProcessError:
                self.skipTest("Historical commits unavailable in shallow checkout")
            self.assertEqual(scope.MEMBER_SCOPE.changed_members(before, after, set(scope.CONFIG["member_domains"][path])), expected)

    def test_unmapped_member_with_nonstandard_indentation_is_not_swallowed(self):
        before = 'class Repo {\n    fun editArchivePurchase() = 1\n        fun other() = 2\n}\n'
        after = before.replace("= 1", "= 3").replace("= 2", "= 4")
        self.assertIsNone(scope.MEMBER_SCOPE.changed_members(before, after, {"editArchivePurchase"}))

    def test_overloaded_member_falls_back(self):
        before = 'class Repo {\n    fun editArchivePurchase() = 1\n}\n'
        after = before.replace("\n}", "\n    fun editArchivePurchase(n: Int) = n\n}")
        self.assertIsNone(scope.MEMBER_SCOPE.changed_members(before, after, {"editArchivePurchase"}))

    def test_receipt_migration_and_edge_do_not_select_every_screen(self):
        for path in ("supabase/functions/receipt-api/index.ts",
                     "supabase/migrations/20261130110434_shared_receipt_api_config.sql"):
            self.assertEqual(scope.scenario_affected(path, BASE, HEAD),
                             {"receipt-create", "receipt-list", "profile-admin-receipt-api", "receipt-import", "receipt-create-preview"})
            self.assertEqual(scope.unit_scenario_affected(path, BASE, HEAD), {"data", "cloud", "ui"})

    def test_reviewed_tooling_transition_requires_both_exact_blobs(self):
        path = "scripts/capture-ui.py"
        rule = scope.TRANSITIONS[path]
        def tree_entry(sha):
            return "100644 blob " + sha + "\t" + path
        with patch.object(scope, "git", side_effect=[tree_entry(rule["before"]), tree_entry(rule["after"])]):
            self.assertEqual(scope.reviewed_transition(path, BASE, HEAD, "ui"), set(rule["ui"]))
        with patch.object(scope, "git", side_effect=[tree_entry(rule["before"]), tree_entry("c" * 40)]):
            self.assertIsNone(scope.reviewed_transition(path, BASE, HEAD, "ui"))

    def test_reviewed_transition_accepts_only_known_alternative_blob(self):
        path = "scripts/capture-ui.py"
        rule = {"before": "1"*40, "after": "2"*40, "ui": ["archive-edit"],
                "unit": [], "alternatives": {"3"*40: {"ui": ["receipt-missing"], "unit": []}}}
        def tree_entry(sha):
            return "100644 blob " + sha + "\t" + path
        with patch.dict(scope.TRANSITIONS, {path: rule}):
            with patch.object(scope, "git", side_effect=[tree_entry("3"*40), tree_entry("2"*40)]):
                self.assertEqual(scope.reviewed_transition(path, BASE, HEAD, "ui"), {"receipt-missing"})
            with patch.object(scope, "git", side_effect=[tree_entry("4"*40), tree_entry("2"*40)]):
                self.assertIsNone(scope.reviewed_transition(path, BASE, HEAD, "ui"))

    def test_beta_light_evidence_and_old_both_theme_evidence_are_reusable(self):
        evidence = {"schema": 2, "passed": {"shopping": BASE}}
        self.assertEqual(scope.expand_ui_evidence(evidence), evidence["passed"])
        for themes in (["light"], ["light", "dark"]):
            self.assertEqual(scope.expand_ui_evidence({**evidence, "capture_themes": themes}), evidence["passed"])
        self.assertIsNone(scope.expand_ui_evidence({**evidence, "capture_themes": ["dark"]}))

    def test_comment_only_gradle_change_and_workflow_rename(self):
        for path, old, new in (
                ("gradle.properties", "x=1\n# old", "x=1\n# new"),
                (".github/workflows/figma-redesign-apk.yml", "name: Old\non: push", "name: New\non: push")):
            with patch.object(scope, "git", side_effect=[old, new]):
                self.assertEqual(scope.scenario_affected(path, BASE, HEAD), set())
            with patch.object(scope, "git", side_effect=[old, new]):
                self.assertEqual(scope.unit_scenario_affected(path, BASE, HEAD), set())
        with patch.object(scope, "git", side_effect=["x=1", "x=2"]):
            self.assertFalse(scope.nonfunctional_change("gradle.properties", BASE, HEAD))
        with patch.object(scope, "git", side_effect=["name: Old\non: push", "name: New\non: pull_request"]):
            self.assertFalse(scope.nonfunctional_change(".github/workflows/figma-redesign-apk.yml", BASE, HEAD))

    def test_family_scope_is_catalog_only(self):
        self.assertEqual(scope.scenario_affected(scope.BASE + "ui/ProductFamilyCandidates.kt", BASE, HEAD),
                         {"catalog", "catalog-populated"})

    def test_previous_reads_uploaded_evidence_from_pending_run(self):
        def gh(path):
            if "/workflows/" in path:
                self.assertNotIn("status=completed", path)
                return {"workflow_runs": [{"id": 30}, {"id": 29, "status": "in_progress"}, {"id": 28}]}
            self.assertIn("/29/artifacts", path)
            return {"artifacts": [{"name": "ci-unit-evidence", "expired": False},
                                  {"name": "ci-ui-evidence", "expired": False}]}
        def download(*args):
            name = args[args.index("--name") + 1]
            kind = name.split("-")[1]
            payload = {"schema": 1 if kind == "unit" else 2,
                       "passed": {"data" if kind == "unit" else "catalog": BASE}}
            Path(args[args.index("--dir") + 1], kind + "-evidence.json").write_text(json.dumps(payload))
        with patch.dict(scope.os.environ, {"GITHUB_RUN_ID": "30"}), patch.object(scope, "gh", side_effect=gh), patch.object(scope, "run", side_effect=download):
            unit, ui = scope.previous("owner/repo", "beta")
        self.assertEqual(unit, {"data": BASE})
        self.assertEqual(ui, {"catalog": BASE})
        self.assertNotIn("custom-product", ui)

    def test_agent_skills_and_unicode_docs_do_not_invalidate(self):
        for path in (".agents/skills/mobile-ui-ux-designer/scripts/audit_ui.py", "ФУНКЦИОНАЛ_И_ИНТЕРФЕЙС.md"):
            self.assertEqual(scope.scenario_affected(path, BASE, HEAD), set())
            self.assertEqual(scope.unit_scenario_affected(path, BASE, HEAD), set())

    def test_ui_policy_beta_opt_in_and_stable_full(self):
        for requested in (False, True):
            for full_audit in (False, True):
                self.assertEqual(scope.ui_policy("main", requested, full_audit), "full")
                expected = "full" if full_audit else "incremental" if requested else "off"
                self.assertEqual(scope.ui_policy("beta", requested, full_audit), expected)

    def test_default_beta_never_selects_or_claims_ui(self):
        for evidence in ({}, {screen: BASE for screen in scope.SCENARIOS}):
            with patch.object(scope, "selected") as select:
                self.assertEqual(scope.planned_ui(evidence, HEAD, "off"), ([], {}))
                select.assert_not_called()

    def test_full_ui_request_and_stable_ignore_reusable_ui(self):
        evidence = {screen: BASE for screen in scope.SCENARIOS}
        with patch.object(scope, "git") as git:
            screens, keep = scope.planned_ui(evidence, HEAD, "full")
        self.assertEqual(set(screens), scope.SCENARIOS)
        self.assertFalse(keep)
        git.assert_not_called()

    def test_explicit_incremental_ui_checks_missing_scenarios(self):
        screens, keep = scope.planned_ui({}, HEAD, "incremental")
        self.assertEqual(set(screens), scope.SCENARIOS)
        self.assertFalse(keep)

    def test_default_beta_fetches_only_jvm_evidence(self):
        def gh(path):
            if "/workflows/" in path:
                return {"workflow_runs": [{"id": 29}]}
            self.assertIn("/29/artifacts", path)
            return {"artifacts": [{"name": "ci-unit-evidence", "expired": False},
                                  {"name": "ci-ui-evidence", "expired": False}]}
        def download(*args):
            self.assertEqual(args[args.index("--name") + 1], "ci-unit-evidence")
            Path(args[args.index("--dir") + 1], "unit-evidence.json").write_text(
                json.dumps({"schema": 1, "passed": {"data": BASE}}))
        with patch.dict(scope.os.environ, {"GITHUB_RUN_ID": "30"}), patch.object(scope, "gh", side_effect=gh), patch.object(scope, "run", side_effect=download):
            unit, ui = scope.previous("owner/repo", "beta", include_ui=False)
        self.assertEqual(unit, {"data": BASE})
        self.assertEqual(ui, {})

    def test_unknown_migration_remains_full(self):
        self.assertEqual(scope.scenario_affected("supabase/migrations/new.sql", BASE, HEAD), scope.SCENARIOS)

    def test_failed_group_does_not_reuse(self):
        rows = [{"theme": t, "screen": n, "status": "captured"}
                for t in ("light", "dark") for names in scope.UI.values() for n in names]
        rows[0]["status"] = "not_reached"
        result = scope.groups_from_manifest({"commit": BASE, "auth_complete": True, "screens": rows}, BASE)
        self.assertNotIn("onboarding", result)


if __name__ == "__main__":
    unittest.main()
