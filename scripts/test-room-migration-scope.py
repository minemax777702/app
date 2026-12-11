#!/usr/bin/env python3
import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("room_scope", Path(__file__).with_name("room-migration-scope.py"))
room = importlib.util.module_from_spec(spec)
spec.loader.exec_module(room)


class RoomScopeTest(unittest.TestCase):
    head = "c" * 40
    cancelled = "b" * 40
    verified = "a" * 40

    def runs(self):
        return [
            dict(id=2, head_sha=self.cancelled, status="completed"),
            dict(id=1, head_sha=self.verified, status="completed"),
        ]

    def jobs(self, run_id):
        return [dict(name="room-migrations", status="completed",
                     conclusion="success" if run_id == 1 else "cancelled")]

    def test_sql_only_commit_does_not_hide_unverified_android_changes(self):
        def changed(base, head):
            self.assertEqual(self.verified, base)
            return ["app/src/main/java/Repository.kt", "supabase/migrations/new.sql"]
        self.assertTrue(room.needs_room(False, self.head, self.runs(), self.jobs,
                                        lambda *_: True, changed)[0])

    def test_verified_android_code_can_be_reused_for_sql_only_changes(self):
        self.assertFalse(room.needs_room(False, self.head, self.runs(), self.jobs,
                                         lambda *_: True,
                                         lambda *_: ["supabase/migrations/new.sql"])[0])

    def test_missing_skipped_or_divergent_evidence_forces_tests(self):
        self.assertTrue(room.needs_room(False, self.head, [], self.jobs,
                                        lambda *_: True, lambda *_: [])[0])
        self.assertTrue(room.needs_room(False, self.head, self.runs(), self.jobs,
                                        lambda *_: False, lambda *_: [])[0])
        self.assertTrue(room.needs_room(False, self.head, self.runs(),
                                        lambda _: [dict(name="room-migrations",status="completed",conclusion="skipped")],
                                        lambda *_: True, lambda *_: [])[0])

    def test_release_always_runs_and_successful_job_survives_workflow_cancellation(self):
        self.assertTrue(room.needs_room(True, self.head, self.runs(), self.jobs,
                                        lambda *_: True, lambda *_: [])[0])
        self.assertFalse(room.needs_room(False, self.head, self.runs(),
                                         lambda _: [dict(name="room-migrations",status="completed",conclusion="success")],
                                         lambda *_: True, lambda *_: [])[0])


if __name__ == "__main__":
    unittest.main()
