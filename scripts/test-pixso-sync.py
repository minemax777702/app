import copy
import importlib.util
import json
import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("pixso_sync", ROOT / "scripts/pixso-sync.py")
sync = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sync)

class GatewayFailure(Exception):
    def __init__(self, status):
        self.response = SimpleNamespace(status_code=status)


class GatewayRetryTests(unittest.IsolatedAsyncioTestCase):
    async def test_retry_before_write(self):
        error = ExceptionGroup("MCP", [GatewayFailure(504)])
        with patch.object(sync, "run_once", AsyncMock(side_effect=[error, 0])) as run, \
             patch.object(sync.asyncio, "sleep", AsyncMock()):
            self.assertEqual(await sync.run(None), 0)
            self.assertEqual(run.await_count, 2)

    async def test_no_retry_after_write(self):
        async def failed(args, state):
            state["write_started"] = True
            raise GatewayFailure(504)
        with patch.object(sync, "run_once", AsyncMock(side_effect=failed)) as run:
            with self.assertRaises(GatewayFailure):
                await sync.run(None)
            self.assertEqual(run.await_count, 1)

    async def test_conflict_not_retried(self):
        with patch.object(sync, "run_once", AsyncMock(side_effect=GatewayFailure(403))) as run:
            with self.assertRaises(GatewayFailure):
                await sync.run(None)
            self.assertEqual(run.await_count, 1)


class ResultEnvelopeTests(unittest.TestCase):
    def setUp(self):
        self.snapshot = {"schema": 1, "tokens": {}, "targets": {}, "components": {}, "pages": []}

    def test_remote_structured_content_envelope(self):
        wrapped = {"content": [{"type": "text", "text": json.dumps(self.snapshot)}]}
        result = SimpleNamespace(isError=False, structuredContent=wrapped, content=[])
        self.assertEqual(sync.validate_snapshot(sync.result_json(result)), self.snapshot)

    def test_direct_and_double_encoded_results(self):
        for structured, content in (
            (self.snapshot, []),
            (None, [SimpleNamespace(type="text", text=json.dumps(json.dumps(self.snapshot)))]),
        ):
            result = SimpleNamespace(isError=False, structuredContent=structured, content=content)
            self.assertEqual(sync.validate_snapshot(sync.result_json(result)), self.snapshot)

    def test_error_and_incomplete_snapshot_fail_closed(self):
        for value in ({"verified": False}, {"error": "failed"},
                      {"content": [{"type": "text", "text": '{"verified":false}'}]}):
            with self.assertRaises(RuntimeError):
                sync.result_json(SimpleNamespace(isError=False, structuredContent=value, content=[]))
        with self.assertRaises(RuntimeError):
            sync.validate_snapshot({"schema": 1, "tokens": {}})
        self.assertEqual(sync.result_json(SimpleNamespace(isError=False,
            structuredContent={"verified": True, "count": 1}, content=[]))["count"], 1)


class SyncTests(unittest.TestCase):
    def setUp(self):
        self.base = sync.load(sync.BASELINE)
        self.live = copy.deepcopy(self.base)
        self.source = sync.THEME.read_text(encoding="utf-8")
        self.code = sync.code_values(self.source)

    def test_canonical_registry(self):
        registry = sync.load(sync.REGISTRY)
        cfg = sync.config(registry)
        targets = {x["key"]: x["frame_id"] for x in cfg["targets"]}
        self.assertEqual(len(targets), len(cfg["targets"]))
        self.assertEqual(len(set(targets.values())), len(targets))
        # A new registered frame legitimately precedes the approved baseline.
        # compare() detects additions/removals; do not advance it in this test.
        for screen in registry["screens"]:
            self.assertEqual(screen["frame_id"], targets[screen["target_key"]])
            self.assertEqual(screen["theme_mode"], cfg["modes"][screen["theme"]])

    def test_new_target_requires_review(self):
        self.live["targets"]["new-store-scenario"] = {"id": "new", "hash": "new"}
        report, _ = sync.compare(self.base, self.live, self.code)
        self.assertTrue(report["blocked"])
        self.assertIn("new-store-scenario", report["structural"]["targets"])

    def test_initial_mapping(self):
        for token, modes in self.code.items():
            self.assertIn(token, self.base["tokens"])
            for mode, value in modes.items():
                self.assertRegex(value, r"^[0-9A-F]{6}$")

    def test_roundtrip(self):
        self.assertEqual(sync.code_values(sync.render(self.source, self.base["tokens"])), {
            token: {mode: self.base["tokens"][token][mode] for mode in modes}
            for token, modes in self.code.items()
        })

    def test_design_to_code(self):
        name = "Theme/Background"
        code = {k: {m: self.base["tokens"][k][m] for m in v} for k, v in self.code.items()}
        self.live["tokens"][name]["light"] = "112233"
        report, merged = sync.compare(self.base, self.live, code)
        self.assertFalse(report["blocked"])
        self.assertEqual(len(report["pulls"]), 1)
        self.assertEqual(sync.code_values(sync.render(self.source, merged))[name]["light"], "112233")

    def test_code_to_design(self):
        name = "Theme/Surface"
        code = {k: {m: self.base["tokens"][k][m] for m in v} for k, v in self.code.items()}
        code[name]["dark"] = "445566"
        report, merged = sync.compare(self.base, self.live, code)
        self.assertFalse(report["blocked"])
        self.assertEqual(len(report["pushes"]), 1)
        self.assertEqual(merged[name]["dark"], "445566")

    def test_conflicting_edit(self):
        name = "Theme/Surface"
        code = {k: {m: self.base["tokens"][k][m] for m in v} for k, v in self.code.items()}
        self.live["tokens"][name]["dark"] = "112233"
        code[name]["dark"] = "445566"
        report, _ = sync.compare(self.base, self.live, code)
        self.assertTrue(report["blocked"])
        self.assertEqual(len(report["conflicts"]), 1)

    def test_structural_and_unmapped_changes_block(self):
        self.live["targets"][next(iter(self.live["targets"]))]["hash"] = "edited"
        self.live["tokens"]["Theme/Scrim"]["dark"] = "222222"
        report, _ = sync.compare(self.base, self.live, self.code)
        self.assertTrue(report["blocked"])
        self.assertTrue(report["structural"]["targets"])
        self.assertTrue(report["unmapped"])

if __name__ == "__main__":
    unittest.main()
