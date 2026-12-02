"""Tests for disposable Android capture recovery. No ADB/device required."""
import importlib.util
import shlex
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("capture_ui", Path(__file__).with_name("capture-ui.py"))
capture = importlib.util.module_from_spec(spec)
spec.loader.exec_module(capture)

def dialog(title, button_id="android:id/aerr_close", package="android"):
    root = ET.Element("hierarchy")
    ET.SubElement(root, "node", {"package": "android", "resource-id": "android:id/alertTitle", "text": title})
    ET.SubElement(root, "node", {"package": package, "resource-id": button_id, "clickable": "true",
                                 "enabled": "true", "bounds": "[70,1170][1010,1296]"})
    return root

class CaptureTests(unittest.TestCase):
    def test_capture_theme_policy(self):
        for branch in ("beta", "main", "refactor/ui-unification"):
            for full in ("false", "true"):
                with self.subTest(branch=branch, full=full), patch.dict(
                        capture.os.environ, {"GITHUB_REF_NAME": branch, "FULL_UI_AUDIT": full}):
                    self.assertEqual(capture.capture_themes(), ("light",))

    def test_manual_product_route_uses_current_action(self):
        with patch.object(capture, "SELECTED", {"custom-product"}), patch.object(capture, "shell"), patch.object(capture, "start"), patch.object(capture, "capture", return_value=False), patch.object(capture, "route", return_value=True), patch.object(capture, "child") as child:
            capture.run_theme("light")
        child.assert_called_once_with("custom-product", ("Добавить вручную",), ("Название товара", "Свой товар"))

    def test_selected_scenario_does_not_request_unrelated_routes(self):
        with patch.object(capture, "SELECTED", {"archive-populated"}):
            self.assertTrue(capture.wants("archive-populated", "archive-expanded"))
            self.assertFalse(capture.wants("archive-expanded"))
            self.assertFalse(capture.wants("store-product-picker", "store-product-price"))

    def test_admin_capture_selection_is_independent(self):
        names = capture.ADMIN_CAPTURE_SCENARIOS
        self.assertEqual(len(names), len(set(names)))
        with patch.object(capture, "SELECTED", {"admin-catalog-duplicates"}):
            with patch.object(capture, "capture_admin_scenario") as run:
                capture.capture_admin_routes()
            run.assert_called_once_with("admin-catalog-duplicates")

    def test_mcp_capture_uses_default_without_focusing_keyboard(self):
        for name, tab in (("admin-mcp-fields", "Поля"),
                          ("admin-mcp-json", "JSON"),
                          ("admin-mcp-request", "Запрос")):
            with patch.object(capture, "wait_visible", return_value=True), patch.object(capture, "scroll_until_visible", return_value=True) as scroll, patch.object(capture, "tap_action", return_value=True) as tap, patch.object(capture, "fill_field") as fill, patch.object(capture, "back") as back, patch.object(capture, "capture_mcp_result", return_value=True) as result:
                self.assertTrue(capture.capture_admin_mcp(name))
                scroll.assert_any_call("milk")
                tap.assert_any_call("Выполнить запрос")
                if tab != "Поля":
                    tap.assert_any_call(tab)
                result.assert_called_once_with(name, tab)
                fill.assert_not_called()
                back.assert_not_called()

    def test_mcp_content_requires_actual_response_or_sent_query(self):
        tabs = {"Поля", "JSON", "Запрос"}
        for tab in tabs:
            self.assertFalse(capture.mcp_response_matches(tabs, tab))
        self.assertTrue(capture.mcp_response_matches({"response.jsonrpc", "2.0"}, "Поля"))
        self.assertTrue(capture.mcp_response_matches({'{"response":{"jsonrpc": "2.0"}}'}, "JSON"))
        self.assertFalse(capture.mcp_response_matches({'{"name": "storefront_products_search", "query": "wrong"}'}, "Запрос"))
        self.assertTrue(capture.mcp_response_matches({'{"name": "storefront_products_search", "query": "milk"}'}, "Запрос"))

    def test_action_target_ignores_matching_edit_field(self):
        root = ET.Element("hierarchy")
        ET.SubElement(root, "node", {"package": capture.PKG, "class": "android.widget.EditText",
            "text": "Яйца С0", "clickable": "true", "enabled": "true", "bounds": "[95,344][896,470]"})
        row = ET.SubElement(root, "node", {"package": capture.PKG, "class": "android.view.View",
            "clickable": "true", "enabled": "true", "bounds": "[53,1026][1027,1205]"})
        ET.SubElement(row, "node", {"package": capture.PKG, "class": "android.widget.TextView",
            "text": "Яйца С0", "clickable": "false", "enabled": "true", "bounds": "[243,1061][408,1115]"})
        self.assertEqual(capture.action_target(root, "Яйца С0"), (540, 1115))
        row.set("enabled", "false")
        self.assertIsNone(capture.action_target(root, "Яйца С0"))

    def test_stats_tab_target_excludes_navigation_and_requires_selected_state(self):
        root = ET.Element("hierarchy")
        def node(label, bounds, tag="", selected=False):
            return ET.SubElement(root, "node", {"package": capture.PKG, "text": label,
                "clickable": "true", "enabled": "true", "selected": str(selected).lower(),
                "resource-id": tag, "bounds": bounds})
        node("Обзор", "[10,200][100,260]", "stats-tab-0-selected", True)
        target = node("Товары", "[200,200][290,260]", "stats-tab-2-idle")
        node("Товары", "[200,1000][290,1060]", selected=True)
        self.assertEqual(capture.selected_stats_tab(root, "Товары"), (245, 230, False))
        target.set("resource-id", "stats-tab-2-selected")
        self.assertEqual(capture.selected_stats_tab(root, "Товары"), (245, 230, True))
        root.remove(target)
        self.assertIsNone(capture.selected_stats_tab(root, "Товары"))

    def test_verified_input_recovers_partial_delivery(self):
        qr = "t=20261129T1200&s=199.98&fn=9990000000000002&i=988&fp=123456790&n=1"
        value = ""
        chunks = []
        def field(_):
            return ET.Element("node", {"text": value, "focused": "true", "bounds": "[95,1885][985,2011]"})
        def shell(*args):
            nonlocal value
            if args[:2] == ("input", "text"):
                part = shlex.split(args[2])[0]
                chunks.append(part)
                value += part[:3] if len(chunks) == 1 else part
        with patch.object(capture, "edit_field", side_effect=field), patch.object(capture, "shell", side_effect=shell), patch.object(capture.time, "sleep"):
            self.assertTrue(capture.fill_verified_ascii(0, qr))
        self.assertEqual(value, qr)
        self.assertTrue(all(len(chunk) <= 8 for chunk in chunks))

    def test_verified_input_rejects_mismatched_text(self):
        value = ""
        def field(_):
            return ET.Element("node", {"text": value, "focused": "true", "bounds": "[95,1885][985,2011]"})
        def shell(*args):
            nonlocal value
            if args[:2] == ("input", "text"):
                value += "wrong"
        with patch.object(capture, "edit_field", side_effect=field), patch.object(capture, "shell", side_effect=shell), patch.object(capture.time, "sleep"):
            self.assertFalse(capture.fill_verified_ascii(0, "t=20261129"))

    def test_receipt_api_fixture_never_runs_on_regular_device(self):
        with patch.object(capture, "SELECTED", {"receipt-import"}), patch.object(capture, "FIXTURE", False), patch.object(capture, "shell") as shell:
            with self.assertRaisesRegex(RuntimeError, "disposable"):
                capture.capture_receipt_api_scenarios()
            shell.assert_not_called()

    def test_receipt_capture_requires_all_context_markers(self):
        root = ET.Element("hierarchy")
        ET.SubElement(root, "node", {"package": capture.PKG, "text": "Сверка чека"})
        with patch.object(capture, "hierarchy", return_value=(b"", root)), patch.object(capture, "capture") as save, patch.object(capture, "records", []):
            self.assertFalse(capture.capture_exact("receipt-review", ("Сверка чека", "Разница")))
            save.assert_not_called()
            self.assertEqual(capture.records[0]["status"], "not_reached")

    def test_recognize_launcher_anr(self):
        self.assertEqual(capture.launcher_close_target(dialog("Pixel Launcher isn't responding")), (540, 1233))

    def test_recognize_google_sdk_setup_anr(self):
        self.assertEqual(capture.launcher_close_target(dialog("com.google.android.googlesdksetup isn't responding")), (540, 1233))

    def test_do_not_dismiss_other_google_anr(self):
        self.assertIsNone(capture.launcher_close_target(dialog("com.google.android.gms isn't responding")))

    def test_do_not_dismiss_app_anr(self):
        self.assertIsNone(capture.launcher_close_target(dialog("Список покупок isn't responding")))

    def test_do_not_dismiss_unknown_dialog(self):
        self.assertIsNone(capture.launcher_close_target(dialog("Allow camera access?")))

    def test_require_native_close_button(self):
        self.assertIsNone(capture.launcher_close_target(dialog("Pixel Launcher isn't responding", "android:id/aerr_wait")))
        self.assertIsNone(capture.launcher_close_target(dialog("Pixel Launcher isn't responding", package="com.mok.buylist.capture")))

    def test_fresh_hierarchy_error_never_reads_old_xml(self):
        with patch.object(capture, "shell", side_effect=["", "ERROR: could not get idle state"]) as shell, patch.object(capture, "adb") as adb:
            with self.assertRaises(RuntimeError):
                capture.hierarchy()
            shell.assert_any_call("rm", "-f", "/sdcard/buylist-ui.xml")
            adb.assert_not_called()

    def test_no_recovery_on_non_fixture(self):
        with patch.object(capture, "FIXTURE", False), patch.object(capture, "shell") as shell:
            self.assertFalse(capture.disposable_emulator())
            shell.assert_not_called()

    def test_recovery_requires_emulator(self):
        with patch.object(capture, "FIXTURE", True), patch.object(capture, "shell", return_value="0"):
            self.assertFalse(capture.disposable_emulator())

    def test_launcher_recovery_then_app(self):
        app = ET.Element("hierarchy")
        ET.SubElement(app, "node", {"package": capture.PKG})
        with patch.object(capture, "disposable_emulator", return_value=True), patch.object(capture, "shell", return_value="Status: ok") as shell, patch.object(capture, "hierarchy", side_effect=[(b"", dialog("Pixel Launcher isn't responding")), (b"", app)]), patch.object(capture, "save_launch_diagnostics") as diag, patch.object(capture.time, "sleep"):
            capture.start()
            shell.assert_any_call("input", "tap", "540", "1233")
            diag.assert_called_once()

    def test_app_anr_fails_without_clicking(self):
        with patch.object(capture, "disposable_emulator", return_value=True), patch.object(capture, "shell", return_value="Status: ok") as shell, patch.object(capture, "hierarchy", return_value=(b"", dialog("Список покупок isn't responding"))), patch.object(capture, "save_launch_diagnostics"), patch.object(capture.time, "sleep"):
            with self.assertRaisesRegex(RuntimeError, "System error dialog"):
                capture.start()
            self.assertFalse(any(call.args[:2] == ("input", "tap") for call in shell.call_args_list))

if __name__ == "__main__":
    unittest.main()
