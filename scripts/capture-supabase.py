#!/usr/bin/env python3
"""Conservative Supabase requirements for the isolated UI capture APK."""
import base64
import hashlib
import hmac
import os
import sys
import unittest

# Only guest/local journeys that never authenticate or read cloud fixtures.
LOCAL = frozenset("""
shopping notifications add custom-product catalog stores store-edit
store-detail-empty store-product-picker-empty archive statistics stats-filters
stats-stores stats-products stats-trend theme backup updates profile-search-settings
""".split())
CLOUD = frozenset("""
welcome registration profile account account-registration login-form authenticated
cloud-groups group-detail group-list-edit group-remove-member-confirm group-add-member
group-create-user administration admin-user admin-groups security shopping-populated
notifications-populated catalog-populated product-detail store-detail store-product-picker
store-product-price store-product-picker-no-results store-custom-product store-remove-product
archive-populated archive-expanded archive-edit archive-purchase-edit archive-product-picker receipt-create
receipt-print receipt-list receipt-review receipt-missing archive-barcodes receipt-import receipt-create-preview profile-admin-receipt-api statistics-populated
stats-stores-populated stats-products-populated stats-trend-populated
admin-users admin-lists admin-catalog-empty admin-catalog-duplicates admin-alias-create
admin-catalog admin-catalog-duplicates-found admin-alias-edit admin-merge-stores
admin-merge-stores-conflict admin-merge-products admin-merge-products-preview
admin-merge-stores-preview admin-merge-products-conflict admin-mcp admin-mcp-fields
admin-mcp-json admin-mcp-request
""".split())


def mode(ref, screens, adaptive=False):
    selected = {s.strip() for s in screens.split(",") if s.strip()}
    if ref not in {"refs/heads/beta", "refs/heads/refactor/ui-unification"} or adaptive or not selected or selected - (LOCAL | CLOUD):
        return "full"
    return "local" if selected <= LOCAL else "slim"


def local_anon_key():
    # Public, deterministic LOCAL DEVELOPMENT anon JWT, not a hosted project
    # credential. Mirrors Supabase CLI v2.39.2 pkg/config/config.go and apikeys.go.
    # The running disposable stack must return this exact key before any capture.
    def b64(data):
        return base64.urlsafe_b64encode(data).rstrip(b"=")
    payload = b".".join((
        b64(b'{"alg":"HS256","typ":"JWT"}'),
        b64(b'{"iss":"supabase-demo","role":"anon","exp":1983812996}'),
    ))
    signing_key = b"super-secret-jwt-token-with-at-least-32-characters-long"
    return (payload + b"." + b64(hmac.new(signing_key, payload, hashlib.sha256).digest())).decode()


class RequirementsTests(unittest.TestCase):
    def test_guest(self):
        self.assertEqual(mode("refs/heads/beta", "shopping,archive,theme"), "local")

    def test_cloud_and_mixed(self):
        for screen in CLOUD:
            self.assertEqual(mode("refs/heads/beta", screen), "slim")
        self.assertEqual(mode("refs/heads/beta", "shopping,receipt-create"), "slim")

    def test_experimental_visual_scope(self):
        ref = "refs/heads/refactor/ui-unification"
        self.assertEqual(mode(ref, "shopping,receipt-review"), "slim")
        self.assertEqual(mode(ref, "shopping,add"), "local")
        self.assertEqual(mode(ref, "", True), "full")

    def test_conservative(self):
        for ref, screens, adaptive in [
            ("refs/heads/main", "shopping", False),
            ("refs/heads/beta", "", False),
            ("refs/heads/beta", "shopping,future-screen", False),
            ("refs/heads/beta", "shopping", True),
        ]:
            self.assertEqual(mode(ref, screens, adaptive), "full")
        self.assertFalse(LOCAL & CLOUD)

    def test_all_registered_beta_scenarios_are_classified(self):
        import json
        from pathlib import Path
        registry = json.loads((Path(__file__).parent.parent / "design/pixso-sync.json").read_text(encoding="utf-8"))
        registered = {row["screen"] for row in registry["screens"]}
        self.assertEqual(LOCAL | CLOUD, registered)
        self.assertEqual(mode("refs/heads/beta", ",".join(sorted(registered))), "slim")

    def test_public_key_claims(self):
        import json
        claims = json.loads(base64.urlsafe_b64decode(local_anon_key().split(".")[1] + "=="))
        self.assertEqual(claims, {"iss": "supabase-demo", "role": "anon", "exp": 1983812996})


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:] == ["key"]:
        print(local_anon_key())
    elif sys.argv[1:] == ["mode"]:
        print(mode(os.getenv("GITHUB_REF", ""), os.getenv("CAPTURE_SCREENS", ""),
                   os.getenv("ADAPTIVE_AUDIT", "").lower() == "true"))
    else:
        sys.exit("Usage: capture-supabase.py mode|key|--self-test")
