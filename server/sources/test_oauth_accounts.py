"""Mocked, network-free tests for OAuthAccount (TIDAL PKCE + Deezer approved app)."""
import base64
import hashlib
import json
import os
import stat
import tempfile
import threading
import time
import unittest
import urllib.parse
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from unittest import mock

import oauth_accounts
from oauth_accounts import OAuthAccount

REAL_HTTP_POST_FORM = oauth_accounts._http_post_form
REFRESH_COOLDOWN_S = 30
assert REFRESH_COOLDOWN_S == oauth_accounts.REFRESH_FAILURE_COOLDOWN_S

TIDAL_CONFIG = {
    "client_id": "tidal-client-1",
    "client_secret": "tidal-client-secret-1",
    "redirect_uri": "https://owner.example/oauth/callback",
    "scope": "user.read",
}
DEEZER_CONFIG = {
    "client_id": "deezer-app-1",
    "client_secret": "deezer-app-secret-1",
    "redirect_uri": "https://owner.example/oauth/callback",
    "scope": "basic_access,email",
}


class FakeClock:
    def __init__(self, value=1_700_000_000.0):
        self.value = value
        self._lock = threading.Lock()

    def __call__(self):
        with self._lock:
            return self.value

    def advance(self, seconds):
        with self._lock:
            self.value += seconds


def _query(url: str) -> dict:
    return urllib.parse.parse_qs(urllib.parse.urlsplit(url).query)


def _json_body(obj) -> tuple[int, bytes]:
    return 200, json.dumps(obj).encode("utf-8")


class OAuthAccountTests(unittest.TestCase):
    def setUp(self):
        # State lives in a TemporaryDirectory under the environment TEMP/TMP, so the
        # repository stays clean; cleanup happens in addCleanup below.
        self._tmp = tempfile.TemporaryDirectory(prefix="test_oauth_")
        self.state_dir = Path(self._tmp.name)
        self.clock = FakeClock()
        # No test may reach the network: fail loudly if the HTTP seam is called unexpectedly.
        self._http_patch = mock.patch.object(
            oauth_accounts, "_http_post_form", side_effect=AssertionError("unexpected HTTP")
        )
        self.http = self._http_patch.start()
        self.addCleanup(self._http_patch.stop)
        self.addCleanup(self._tmp.cleanup)

    def _make(self, provider="tidal", source_id="acc1", config=None, state_dir=None):
        cfg = dict(TIDAL_CONFIG if provider == "tidal" else DEEZER_CONFIG)
        if config is not None:
            cfg = config
        return OAuthAccount(
            source_id,
            provider,
            "Owner Account",
            cfg,
            state_dir if state_dir is not None else self.state_dir,
            clock=self.clock,
        )

    def _stage(self, adapter):
        resp, code = adapter.connect_start()
        self.assertEqual(code, 200)
        op = resp["operation"]
        query = _query(op["verification_url"])
        state = query["state"][0]
        self.assertTrue(adapter.callback(state, "auth-code-1"))
        return op, state

    # ── status, config, metadata-only contract ──────────────────────────────
    def test_status_missing_config_and_metadata_only(self):
        adapter = self._make(config={})
        st = adapter.status()
        self.assertFalse(adapter.configured)
        self.assertFalse(st["configured"])
        self.assertEqual(st["provider_id"], "tidal")
        self.assertFalse(st["can_connect"])
        self.assertEqual(st["role"], "metadata")
        self.assertEqual(st["state"], "not_connected")
        self.assertEqual(st["capabilities"], [])
        self.assertIn("метадан", st["note"].lower())
        self.assertIn("не настроен", st["note"].lower())
        self.assertEqual(st["id"], "acc1")
        for key in (
            "label", "account_mask", "session_expires_at", "last_check_at",
            "last_check_ok", "last_error_code", "last_error_detail",
        ):
            self.assertIn(key, st)

        res = adapter.check()
        self.assertFalse(res["ok"])
        self.assertEqual(res["error_code"], "provider_unconfigured")
        self.assertFalse(res["catalog_ok"])
        self.assertFalse(res["file_check_ok"])

        outcome = adapter.resolve({"title": "anything"})
        self.assertFalse(outcome.ok)
        self.assertEqual(outcome.error_code, "metadata_only")
        self.assertEqual(outcome.source_id, "acc1")
        self.assertFalse(outcome.media_bytes)
        self.assertNotIn("flac", (outcome.detail + json.dumps(st)).lower())

        _, code = adapter.connect_start()
        self.assertEqual(code, 409)

    def test_deezer_requires_secret_and_redirect_validation(self):
        no_secret = dict(DEEZER_CONFIG)
        no_secret.pop("client_secret")
        adapter = self._make("deezer", config=no_secret)
        self.assertFalse(adapter.status()["can_connect"])
        self.assertIn("не настроен", adapter.status()["note"].lower())

        for bad_redirect in (
            "http://owner.example/oauth/callback",
            "https://owner.example/callback",
            "https://owner.example/oauth/callback?x=1",
            "https://owner.example/oauth/callback#frag",
            "https://user:pw@owner.example/oauth/callback",
            "not-a-url",
            "",
        ):
            cfg = dict(TIDAL_CONFIG, redirect_uri=bad_redirect)
            self.assertFalse(self._make(config=cfg).status()["can_connect"], bad_redirect)

        valid = self._make(config=TIDAL_CONFIG)
        st = valid.status()
        self.assertTrue(st["can_connect"])
        self.assertIn("Только метаданные", st["note"])
        self.assertNotIn("не настроен", st["note"].lower())
        self.assertFalse(st["configured"])

    def test_redirect_uri_tailscale_production_allowed(self):
        redirect = "https://owner.tail123.ts.net:9443/oauth/callback"
        for provider in ("tidal", "deezer"):
            adapter = self._make(provider, config=dict(
                TIDAL_CONFIG if provider == "tidal" else DEEZER_CONFIG, redirect_uri=redirect,
            ))
            self.assertTrue(adapter.status()["can_connect"], provider)
            self.assertEqual(adapter._config["redirect_uri"], redirect)
            resp, code = adapter.connect_start()
            self.assertEqual(code, 200)
            q = _query(resp["operation"]["verification_url"])
            self.assertEqual(q["redirect_uri"], [redirect])
            self.assertEqual(self.http.call_count, 0)

    def test_redirect_uri_non_9443_port_forbidden(self):
        for bad_redirect in (
            "https://owner.tail123.ts.net:10000/oauth/callback",
            "https://owner.example:10000/oauth/callback",
            # Only Tailscale HTTPS ports are allowed beyond the default scheme port.
            "https://owner.example:9443/oauth/callback",
            "https://owner.tail123.ts.net:443/oauth/callback",
            "https://owner.tail123.ts.net:9443.evil.example/oauth/callback",
            "https://evil.example/oauth/callback?next=owner.tail123.ts.net:9443",
        ):
            cfg = dict(TIDAL_CONFIG, redirect_uri=bad_redirect)
            adapter = self._make(config=cfg)
            st = adapter.status()
            self.assertFalse(st["can_connect"], bad_redirect)
            self.assertIn("не настроен", st["note"].lower())
            _, code = adapter.connect_start()
            self.assertEqual(code, 409, bad_redirect)
        self.assertEqual(self.http.call_count, 0)

    def test_redirect_uri_username_and_fragment_invalid(self):
        for bad_redirect in (
            "https://user@owner.example/oauth/callback",
            "https://user:@owner.example/oauth/callback",
            "https://:pw@owner.example/oauth/callback",
            "https://user:pw@owner.tail123.ts.net:9443/oauth/callback",
            "https://user@owner.tail123.ts.net:9443/oauth/callback",
            "https://owner.example/oauth/callback#",
            "https://owner.example/oauth/callback#x",
            "https://owner.tail123.ts.net:9443/oauth/callback#frag",
            "https://owner.tail123.ts.net:9443/oauth/callback?#frag",
        ):
            cfg = dict(TIDAL_CONFIG, redirect_uri=bad_redirect)
            adapter = self._make(config=cfg)
            self.assertFalse(adapter.status()["can_connect"], bad_redirect)
        self.assertEqual(self.http.call_count, 0)

    def test_constructor_rejects_bad_ids(self):
        with self.assertRaises(ValueError):
            self._make(source_id="../escape")
        with self.assertRaises(ValueError):
            self._make(provider="unknown")
        with self.assertRaises(ValueError):
            self._make(source_id="")

    # ── TIDAL PKCE flow ────────────────────────────────────────────────────
    def test_tidal_pkce_flow_commit_and_persistence(self):
        calls = []

        def fake_http(url, fields, timeout=10.0):
            calls.append((url, dict(fields), timeout))
            return _json_body(
                {
                    "access_token": "tidal-access-secret-1",
                    "refresh_token": "tidal-refresh-secret-1",
                    "expires_in": 3600,
                    "token_type": "Bearer",
                }
            )

        self.http.side_effect = fake_http
        adapter = self._make()

        resp, code = adapter.connect_start()
        self.assertEqual(code, 200)
        self.assertEqual(set(resp), {"operation"})
        op = resp["operation"]
        self.assertEqual(set(op), {"op_id", "source_id", "verification_url", "expires_in"})
        self.assertEqual(op["source_id"], "acc1")
        self.assertGreater(op["expires_in"], 0)
        self.assertLessEqual(op["expires_in"], 600)
        self.assertEqual(self.http.call_count, 0)

        parts = urllib.parse.urlsplit(op["verification_url"])
        self.assertEqual(parts.scheme, "https")
        self.assertEqual(parts.netloc, "login.tidal.com")
        self.assertEqual(parts.path, "/authorize")
        q = _query(op["verification_url"])
        self.assertEqual(q["response_type"], ["code"])
        self.assertEqual(q["client_id"], ["tidal-client-1"])
        self.assertEqual(q["redirect_uri"], ["https://owner.example/oauth/callback"])
        self.assertEqual(q["scope"], ["user.read"])
        self.assertEqual(q["code_challenge_method"], ["S256"])
        state = q["state"][0]
        self.assertGreaterEqual(len(state), 43)

        verifier = adapter._ops[op["op_id"]]["code_verifier"]
        expected_challenge = (
            base64.urlsafe_b64encode(hashlib.sha256(verifier.encode("ascii")).digest())
            .rstrip(b"=")
            .decode("ascii")
        )
        self.assertEqual(q["code_challenge"], [expected_challenge])
        self.assertTrue(43 <= len(verifier) <= 128)

        # Wrong state fails closed and stages nothing; callback never performs HTTP.
        self.assertFalse(adapter.callback("A" * 43, "auth-code-1"))
        self.assertFalse(adapter.status()["state"] == "connected")
        self.assertEqual(self.http.call_count, 0)
        complete_resp, complete_code = adapter.connect_complete(op["op_id"], {})
        self.assertEqual(complete_code, 409)
        self.assertEqual(complete_resp["error"], "authorization_pending")

        self.assertTrue(adapter.callback(state, "auth-code-1"))
        self.assertEqual(self.http.call_count, 0)
        # One-use state: a second callback is rejected.
        self.assertFalse(adapter.callback(state, "auth-code-2"))
        # Staging alone does not connect or exchange.
        self.assertEqual(adapter.status()["state"], "not_connected")
        self.assertEqual(self.http.call_count, 0)

        res, st_code = adapter.connect_complete(op["op_id"], {"access_token": "attacker"})
        self.assertEqual(st_code, 200)
        self.assertEqual(self.http.call_count, 1)
        self.assertEqual(len(calls), 1)
        url, fields, timeout = calls[0]
        self.assertEqual(url, oauth_accounts.TIDAL_TOKEN_URL)
        self.assertEqual(fields["grant_type"], "authorization_code")
        self.assertEqual(fields["client_id"], "tidal-client-1")
        self.assertEqual(fields["redirect_uri"], "https://owner.example/oauth/callback")
        self.assertEqual(fields["code"], "auth-code-1")
        self.assertEqual(fields["code_verifier"], verifier)
        self.assertEqual(fields["client_secret"], "tidal-client-secret-1")
        self.assertNotIn("state", fields)
        self.assertLessEqual(timeout, oauth_accounts.HTTP_TIMEOUT_S)

        source = res["source"]
        self.assertFalse(source["configured"])
        self.assertEqual(source["state"], "connected")
        self.assertEqual(source["provider_id"], "tidal")
        self.assertEqual(source["capabilities"], [])
        self.assertFalse(source["can_connect"] is None)
        self.assertEqual(source["session_expires_at"], self.clock.value + 3600)

        token_file = self.state_dir / "acc1.oauth.json"
        self.assertTrue(token_file.is_file())
        self.assertEqual(list(self.state_dir.iterdir()), [token_file])
        if os.name == "posix":
            self.assertEqual(stat.S_IMODE(token_file.stat().st_mode), 0o600)
        stored = json.loads(token_file.read_text(encoding="utf-8"))
        self.assertEqual(stored["access_token"], "tidal-access-secret-1")
        self.assertEqual(stored["refresh_token"], "tidal-refresh-secret-1")
        self.assertEqual(stored["expires_at"], self.clock.value + 3600)

        # No raw secrets/codes in outputs.
        check = adapter.check()
        self.assertTrue(check["ok"])
        self.assertFalse(check["catalog_ok"])
        self.assertFalse(check["file_check_ok"])
        self.assertTrue(check["metadata_only"])
        self.assertIn("метадан", check["detail"].lower())
        self.assertNotIn("flac", json.dumps(check).lower())
        outputs = json.dumps([res, adapter.status(), check])
        for secret in (
            "tidal-access-secret-1", "tidal-refresh-secret-1", "auth-code-1",
            "tidal-client-secret-1",
        ):
            self.assertNotIn(secret, outputs)

        # Operation is consumed: another completion must not call the provider.
        again, again_code = adapter.connect_complete(op["op_id"], {})
        self.assertEqual(again_code, 409)
        self.assertEqual(self.http.call_count, 1)

        # A new instance for the same account reloads server-side credentials.
        reloaded = self._make()
        st = reloaded.status()
        self.assertEqual(st["state"], "connected")
        self.assertFalse(st["configured"])
        self.assertEqual(st["capabilities"], [])

    def test_tidal_without_optional_secret(self):
        cfg = dict(TIDAL_CONFIG)
        cfg.pop("client_secret")
        self.http.side_effect = None
        self.http.return_value = _json_body({"access_token": "tok", "expires_in": 600})
        adapter = self._make(config=cfg)
        op, _ = self._stage(adapter)
        res, code = adapter.connect_complete(op["op_id"], {})
        self.assertEqual(code, 200)
        self.assertEqual(res["source"]["state"], "connected")
        sent = self.http.call_args.args[1]
        self.assertNotIn("client_secret", sent)
        # Response without refresh_token is still a valid metadata-only connection.

    # ── pending / cancel preserves existing ─────────────────────────────────
    def test_cancel_preserves_existing_account(self):
        self.http.side_effect = None
        self.http.return_value = _json_body(
            {"access_token": "old-access", "refresh_token": "old-refresh", "expires_in": 3600}
        )
        adapter = self._make()
        op1, _ = self._stage(adapter)
        _, code = adapter.connect_complete(op1["op_id"], {})
        self.assertEqual(code, 200)
        token_file = self.state_dir / "acc1.oauth.json"
        before = token_file.read_bytes()
        self.http.reset_mock()
        self.http.return_value = _json_body(
            {"access_token": "new-access", "refresh_token": "new-refresh", "expires_in": 3600}
        )

        # A reconnect operation can be started while an account is connected.
        resp, start_code = adapter.connect_start()
        self.assertEqual(start_code, 200)
        op2 = resp["operation"]
        self.assertNotEqual(op2["op_id"], op1["op_id"])
        state2 = _query(op2["verification_url"])["state"][0]
        self.assertTrue(adapter.callback(state2, "new-code"))
        self.assertEqual(token_file.read_bytes(), before)

        cancel_resp, cancel_code = adapter.connect_cancel(op2["op_id"])
        self.assertEqual(cancel_code, 200)
        self.assertTrue(cancel_resp["cancelled"])
        self.assertEqual(cancel_resp["source"]["state"], "connected")
        self.assertEqual(token_file.read_bytes(), before)
        self.assertEqual(self.http.call_count, 0)

        # Cancelled op cannot be completed and its state was consumed.
        _, code = adapter.connect_complete(op2["op_id"], {})
        self.assertEqual(code, 409)
        self.assertFalse(adapter.callback(state2, "new-code"))
        self.assertEqual(self.http.call_count, 0)

        # Unknown cancel is harmless.
        cancel2, c2 = adapter.connect_cancel("op_missing")
        self.assertEqual(c2, 200)
        self.assertFalse(cancel2["cancelled"])
        self.assertEqual(adapter.status()["state"], "connected")

    def test_cancel_pending_before_callback(self):
        adapter = self._make()
        resp, _ = adapter.connect_start()
        op = resp["operation"]
        state = _query(op["verification_url"])["state"][0]
        cancel_resp, cancel_code = adapter.connect_cancel(op["op_id"])
        self.assertEqual(cancel_code, 200)
        self.assertTrue(cancel_resp["cancelled"])
        self.assertEqual(cancel_resp["source"]["state"], "not_connected")
        self.assertFalse(adapter.callback(state, "auth-code-1"))
        _, complete_code = adapter.connect_complete(op["op_id"], {})
        self.assertEqual(complete_code, 409)
        self.assertFalse((self.state_dir / "acc1.oauth.json").exists())

    # ── denial / wrong state / expiry ───────────────────────────────────────
    def test_denial_wrong_state_expiry(self):
        adapter = self._make()
        resp, _ = adapter.connect_start()
        op = resp["operation"]
        state = _query(op["verification_url"])["state"][0]

        self.assertFalse(adapter.callback("wrong-state-value-that-is-long-enough", "code"))
        self.assertFalse(adapter.callback("", "code"))
        self.assertFalse(adapter.callback(None, "code"))
        self.assertFalse(adapter.callback(state, None))
        # Wrong state did not consume the pending operation; still pending.
        _, code = adapter.connect_complete(op["op_id"], {})
        self.assertEqual(code, 409)

        # User denial (no code) fails closed and consumes the operation.
        self.assertFalse(adapter.callback(state, ""))
        resp_after, code_after = adapter.connect_complete(op["op_id"], {})
        self.assertEqual(code_after, 409)
        self.assertEqual(resp_after["error"], "invalid_operation")

        # Malformed code also fails closed.
        resp2, _ = adapter.connect_start()
        op2 = resp2["operation"]
        state2 = _query(op2["verification_url"])["state"][0]
        self.assertFalse(adapter.callback(state2, "bad code\x00"))
        _, code2 = adapter.connect_complete(op2["op_id"], {})
        self.assertEqual(code2, 409)

        # Expired state cannot be staged.
        resp3, _ = adapter.connect_start()
        op3 = resp3["operation"]
        state3 = _query(op3["verification_url"])["state"][0]
        self.clock.advance(601)
        self.assertFalse(adapter.callback(state3, "code-3"))
        _, code3 = adapter.connect_complete(op3["op_id"], {})
        self.assertEqual(code3, 409)

        # Staged code that expires before completion is not exchanged.
        resp4, _ = adapter.connect_start()
        op4 = resp4["operation"]
        state4 = _query(op4["verification_url"])["state"][0]
        self.assertTrue(adapter.callback(state4, "code-4"))
        self.clock.advance(601)
        _, code4 = adapter.connect_complete(op4["op_id"], {})
        self.assertEqual(code4, 409)
        self.assertEqual(self.http.call_count, 0)
        self.assertEqual(adapter.status()["state"], "not_connected")

    def test_pending_operations_are_bounded(self):
        adapter = self._make()
        ops = []
        for _ in range(oauth_accounts.MAX_PENDING_OPS):
            resp, code = adapter.connect_start()
            self.assertEqual(code, 200)
            ops.append(resp["operation"])
        resp, code = adapter.connect_start()
        self.assertEqual(code, 409)
        self.assertEqual(resp["error"], "too_many_operations")
        states = [_query(o["verification_url"])["state"][0] for o in ops]
        self.assertEqual(len(set(states)), len(states))
        self.assertEqual(len({o["op_id"] for o in ops}), len(ops))

    # ── Deezer ──────────────────────────────────────────────────────────────
    def test_deezer_flow_and_expiry(self):
        calls = []

        def fake_http(url, fields, timeout=10.0):
            calls.append((url, dict(fields)))
            return _json_body({"access_token": "deezer-token-secret", "expires": 3600})

        self.http.side_effect = fake_http
        adapter = self._make("deezer", config=DEEZER_CONFIG)
        resp, code = adapter.connect_start()
        self.assertEqual(code, 200)
        op = resp["operation"]
        url = op["verification_url"]
        parts = urllib.parse.urlsplit(url)
        self.assertEqual((parts.scheme, parts.netloc, parts.path), (
            "https", "connect.deezer.com", "/oauth/auth.php",
        ))
        q = _query(url)
        self.assertEqual(q["app_id"], ["deezer-app-1"])
        self.assertEqual(q["redirect_uri"], ["https://owner.example/oauth/callback"])
        self.assertEqual(q["perms"], ["basic_access,email"])
        state = q["state"][0]
        self.assertGreaterEqual(len(state), 43)
        self.assertNotIn("response_type", q)
        self.assertNotIn("code_challenge", q)

        self.assertFalse(adapter.callback("B" * 43, "dz-code-1"))
        self.assertEqual(self.http.call_count, 0)
        self.assertTrue(adapter.callback(state, "dz-code-1"))
        self.assertEqual(self.http.call_count, 0)
        self.assertFalse(adapter.callback(state, "dz-code-2"))

        res, st_code = adapter.connect_complete(op["op_id"], {})
        self.assertEqual(st_code, 200)
        self.assertEqual(self.http.call_count, 1)
        sent_url, fields = calls[0]
        self.assertEqual(sent_url, oauth_accounts.DEEZER_TOKEN_URL)
        self.assertEqual(fields, {
            "app_id": "deezer-app-1",
            "secret": "deezer-app-secret-1",
            "code": "dz-code-1",
            "output": "json",
        })
        source = res["source"]
        self.assertEqual(source["provider_id"], "deezer")
        self.assertEqual(source["state"], "connected")
        self.assertFalse(source["configured"])
        self.assertEqual(source["capabilities"], [])
        token_file = self.state_dir / "acc1.oauth.json"
        stored = json.loads(token_file.read_text(encoding="utf-8"))
        self.assertEqual(stored["access_token"], "deezer-token-secret")
        self.assertIsNone(stored["refresh_token"])
        outputs = json.dumps([res, adapter.status(), adapter.check()])
        for secret in ("deezer-token-secret", "deezer-app-secret-1", "dz-code-1"):
            self.assertNotIn(secret, outputs)

        # Deezer tokens have no refresh flow: expired -> False, no HTTP, metadata-only check.
        self.clock.advance(3601)
        self.assertFalse(adapter.refresh_session())
        self.assertEqual(self.http.call_count, 1)
        self.assertEqual(adapter.status()["state"], "expired")
        check = adapter.check()
        self.assertFalse(check["ok"])
        self.assertEqual(check["error_code"], "session_expired")
        self.assertIn("истекла", check["detail"].lower())
        self.assertNotIn("deezer-token-secret", json.dumps(check))

    def test_failed_exchange_is_generic_and_preserves_existing(self):
        self.http.side_effect = None
        self.http.return_value = _json_body(
            {"access_token": "existing-access", "refresh_token": "existing-refresh", "expires_in": 3600}
        )
        adapter = self._make()
        op1, _ = self._stage(adapter)
        _, code = adapter.connect_complete(op1["op_id"], {})
        self.assertEqual(code, 200)
        token_file = self.state_dir / "acc1.oauth.json"
        before = token_file.read_bytes()

        raw_error = b'{"error":"invalid_grant","error_description":"provider-raw-detail-xyz"}'
        self.http.return_value = (400, raw_error)
        op2, _ = self._stage(adapter)
        res, code = adapter.connect_complete(op2["op_id"], {})
        self.assertEqual(code, 409)
        self.assertEqual(res["error"], "authorization_failed")
        text = json.dumps(res)
        for leaked in (
            "provider-raw-detail-xyz", "auth-code-1", "tidal-client-secret-1",
            "existing-access", "existing-refresh", raw_error.decode("utf-8"),
        ):
            self.assertNotIn(leaked, text)
        self.assertEqual(token_file.read_bytes(), before)
        self.assertEqual(adapter.status()["state"], "connected")

        # Malformed / non-JSON / tokenless response also fails generically.
        for bad in (
            (200, b"not json"),
            (200, b"[]"),
            (200, b'{"access_token": ""}'),
            (500, b'{"error":"server_error"}'),
            (200, b"{" + b"x" * (oauth_accounts.MAX_BODY_BYTES + 10) + b"}"),
        ):
            self.http.return_value = bad
            op, _ = self._stage(adapter)
            res, code = adapter.connect_complete(op["op_id"], {})
            self.assertEqual(code, 409)
            self.assertEqual(res["error"], "authorization_failed")
            self.assertEqual(token_file.read_bytes(), before)

        # Transport exception is converted to the same generic failure.
        self.http.side_effect = RuntimeError("socket secret detail")
        op, _ = self._stage(adapter)
        res, code = adapter.connect_complete(op["op_id"], {})
        self.assertEqual(code, 409)
        self.assertNotIn("socket secret detail", json.dumps(res))

    # ── refresh single-flight ───────────────────────────────────────────────
    def test_refresh_single_flight_success_and_failure(self):
        self.http.side_effect = None
        self.http.return_value = _json_body(
            {"access_token": "access-0", "refresh_token": "refresh-0", "expires_in": 60}
        )
        adapter = self._make()
        op, _ = self._stage(adapter)
        _, code = adapter.connect_complete(op["op_id"], {})
        self.assertEqual(code, 200)
        self.clock.advance(61)

        refresh_calls = []
        lock = threading.Lock()

        def fake_refresh(url, fields, timeout=10.0):
            with lock:
                refresh_calls.append((url, dict(fields)))
            time.sleep(0.1)
            return _json_body(
                {"access_token": "access-1", "refresh_token": "refresh-1", "expires_in": 3600}
            )

        self.http.side_effect = fake_refresh
        with ThreadPoolExecutor(max_workers=6) as pool:
            results = list(pool.map(lambda _: adapter.refresh_session(), range(6)))
        self.assertEqual(results, [True] * 6)
        self.assertEqual(len(refresh_calls), 1)
        url, fields = refresh_calls[0]
        self.assertEqual(url, oauth_accounts.TIDAL_TOKEN_URL)
        self.assertEqual(fields["grant_type"], "refresh_token")
        self.assertEqual(fields["refresh_token"], "refresh-0")
        self.assertEqual(fields["client_id"], "tidal-client-1")
        self.assertEqual(fields["client_secret"], "tidal-client-secret-1")
        stored = json.loads((self.state_dir / "acc1.oauth.json").read_text(encoding="utf-8"))
        self.assertEqual(stored["access_token"], "access-1")
        self.assertEqual(stored["refresh_token"], "refresh-1")
        self.assertEqual(stored["expires_at"], self.clock.value + 3600)
        self.assertEqual(adapter.status()["state"], "connected")

        # Valid token: no refresh call at all.
        self.assertTrue(adapter.refresh_session())
        self.assertEqual(len(refresh_calls), 1)

        # Expired again, provider fails: concurrent callers share one failed attempt.
        self.clock.advance(3601)
        fail_calls = []

        def fake_fail(url, fields, timeout=10.0):
            with lock:
                fail_calls.append(dict(fields))
            time.sleep(0.1)
            return 400, b'{"error":"invalid_grant","error_description":"raw-refresh-detail"}'

        self.http.side_effect = fake_fail
        with ThreadPoolExecutor(max_workers=4) as pool:
            results = list(pool.map(lambda _: adapter.refresh_session(), range(4)))
        self.assertEqual(results, [False] * 4)
        self.assertEqual(len(fail_calls), 1)
        # Old credentials remain on disk, still expired; nothing leaks.
        stored = json.loads((self.state_dir / "acc1.oauth.json").read_text(encoding="utf-8"))
        self.assertEqual(stored["access_token"], "access-1")
        check = adapter.check()
        self.assertFalse(check["ok"])
        self.assertEqual(check["error_code"], "session_expired")
        self.assertEqual(adapter.status()["state"], "expired")
        text = json.dumps([check, adapter.status(), stored])
        for secret in ("raw-refresh-detail", "refresh-1", "access-1", "refresh-0"):
            self.assertNotIn(secret, json.dumps([check, adapter.status()]))
        self.assertEqual(len(fail_calls), 1)  # check() did not start another refresh storm

    def test_failed_refresh_cooldown_expires_after_30s_then_retry_once(self):
        self.http.side_effect = None
        self.http.return_value = _json_body(
            {"access_token": "access-0", "refresh_token": "refresh-0", "expires_in": 60}
        )
        adapter = self._make()
        op, _ = self._stage(adapter)
        _, code = adapter.connect_complete(op["op_id"], {})
        self.assertEqual(code, 200)
        token_file = self.state_dir / "acc1.oauth.json"
        before = token_file.read_bytes()
        self.clock.advance(61)

        attempts = []

        def fake_refresh(url, fields, timeout=10.0):
            attempts.append(dict(fields))
            if len(attempts) == 1:
                return 400, b'{"error":"invalid_grant","error_description":"raw-refresh-detail"}'
            return _json_body(
                {"access_token": "access-1", "refresh_token": "refresh-1", "expires_in": 3600}
            )

        self.http.side_effect = fake_refresh

        # First failure starts the cooldown; credentials stay untouched.
        self.assertFalse(adapter.refresh_session())
        self.assertEqual(len(attempts), 1)
        self.assertEqual(adapter.status()["state"], "expired")
        self.assertEqual(token_file.read_bytes(), before)

        # During the cooldown every caller fails fast without any HTTP call.
        self.clock.advance(REFRESH_COOLDOWN_S - 1)
        self.assertFalse(adapter.refresh_session())
        check = adapter.check()
        self.assertFalse(check["ok"])
        self.assertEqual(check["error_code"], "session_expired")
        self.assertFalse(adapter.refresh_session())
        self.assertEqual(len(attempts), 1)
        self.assertEqual(token_file.read_bytes(), before)

        # Exactly 30s after the failure the cooldown has expired: one retry is allowed.
        self.clock.advance(1)
        self.assertTrue(adapter.refresh_session())
        self.assertEqual(len(attempts), 2)
        self.assertEqual(attempts[1]["grant_type"], "refresh_token")
        self.assertEqual(attempts[1]["refresh_token"], "refresh-0")
        stored = json.loads(token_file.read_text(encoding="utf-8"))
        self.assertEqual(stored["access_token"], "access-1")
        self.assertEqual(stored["refresh_token"], "refresh-1")
        self.assertEqual(stored["expires_at"], self.clock.value + 3600)
        st = adapter.status()
        self.assertEqual(st["state"], "connected")
        self.assertIsNone(st["last_error_code"])

        # Success clears the cooldown: the valid session needs no further HTTP.
        self.assertTrue(adapter.refresh_session())
        self.assertEqual(len(attempts), 2)
        self.assertNotIn("raw-refresh-detail", json.dumps([st, adapter.check()]))

    def test_check_refreshes_expired_tidal(self):
        self.http.side_effect = None
        self.http.return_value = _json_body(
            {"access_token": "a0", "refresh_token": "r0", "expires_in": 30}
        )
        adapter = self._make()
        op, _ = self._stage(adapter)
        _, code = adapter.connect_complete(op["op_id"], {})
        self.assertEqual(code, 200)
        self.clock.advance(31)
        self.assertEqual(adapter.status()["state"], "expired")

        self.http.return_value = _json_body({"access_token": "a1", "expires_in": 3600})
        check = adapter.check()
        self.assertTrue(check["ok"])
        self.assertTrue(check["metadata_only"])
        self.assertFalse(check["catalog_ok"])
        self.assertFalse(check["file_check_ok"])
        self.assertEqual(adapter.status()["state"], "connected")
        stored = json.loads((self.state_dir / "acc1.oauth.json").read_text(encoding="utf-8"))
        self.assertEqual(stored["access_token"], "a1")
        # Refresh response without rotation keeps the old refresh token.
        self.assertEqual(stored["refresh_token"], "r0")
        self.assertNotIn("a1", json.dumps(check))
        self.assertNotIn("r0", json.dumps(adapter.status()))

        # The refreshed token persists across instances.
        self.assertEqual(self._make().status()["state"], "connected")

    # ── disconnect ──────────────────────────────────────────────────────────
    def test_disconnect_deletes_credentials_locally(self):
        self.http.side_effect = None
        self.http.return_value = _json_body(
            {"access_token": "access-x", "refresh_token": "refresh-x", "expires_in": 3600}
        )
        adapter = self._make()
        op1, _ = self._stage(adapter)
        _, code = adapter.connect_complete(op1["op_id"], {})
        self.assertEqual(code, 200)
        pending_resp, _ = adapter.connect_start()
        pending_op = pending_resp["operation"]
        pending_state = _query(pending_op["verification_url"])["state"][0]
        token_file = self.state_dir / "acc1.oauth.json"
        self.assertTrue(token_file.is_file())
        self.http.reset_mock()

        st = adapter.disconnect()
        self.assertEqual(st["state"], "not_connected")
        self.assertEqual(st["account_mask"], None)
        self.assertEqual(st["session_expires_at"], None)
        self.assertFalse(st["configured"])
        self.assertFalse(token_file.exists())
        self.assertEqual(self.http.call_count, 0)  # local revocation only
        self.assertFalse(adapter.callback(pending_state, "code"))
        _, complete_code = adapter.connect_complete(pending_op["op_id"], {})
        self.assertEqual(complete_code, 409)
        self.assertFalse(adapter.check()["ok"])
        self.assertEqual(adapter.status()["state"], "not_connected")
        self.assertEqual(self._make().status()["state"], "not_connected")
        # Repeated disconnect is harmless.
        self.assertEqual(adapter.disconnect()["state"], "not_connected")

    # ── independent accounts ────────────────────────────────────────────────
    def test_independent_accounts_same_directory(self):
        def fake_http(url, fields, timeout=10.0):
            if fields.get("client_id") == "client-a" or fields.get("app_id") == "app-b":
                if url == oauth_accounts.DEEZER_TOKEN_URL:
                    return _json_body({"access_token": "token-b", "expires": 3600})
                return _json_body({"access_token": "token-a", "refresh_token": "refresh-a", "expires_in": 3600})
            return 400, b'{"error":"bad"}'

        self.http.side_effect = fake_http
        a = self._make("tidal", "account-a", dict(
            TIDAL_CONFIG, client_id="client-a", client_secret="secret-a",
        ))
        b = self._make("deezer", "account-b", dict(
            DEEZER_CONFIG, client_id="app-b", client_secret="secret-b",
        ))
        op_a_resp, _ = a.connect_start()
        op_b_resp, _ = b.connect_start()
        op_a, op_b = op_a_resp["operation"], op_b_resp["operation"]
        state_a = _query(op_a["verification_url"])["state"][0]
        state_b = _query(op_b["verification_url"])["state"][0]
        self.assertNotEqual(state_a, state_b)
        self.assertNotEqual(op_a["op_id"], op_b["op_id"])

        # Interleaved staging stays isolated per account.
        self.assertTrue(a.callback(state_a, "code-a"))
        self.assertTrue(b.callback(state_b, "code-b"))
        _, code_a = a.connect_complete(op_a["op_id"], {})
        _, code_b = b.connect_complete(op_b["op_id"], {})
        self.assertEqual((code_a, code_b), (200, 200))
        self.assertEqual(a.status()["state"], "connected")
        self.assertEqual(b.status()["state"], "connected")
        file_a = self.state_dir / "account-a.oauth.json"
        file_b = self.state_dir / "account-b.oauth.json"
        self.assertTrue(file_a.is_file() and file_b.is_file())
        self.assertEqual(json.loads(file_a.read_text(encoding="utf-8"))["access_token"], "token-a")
        self.assertEqual(json.loads(file_b.read_text(encoding="utf-8"))["access_token"], "token-b")

        # Cross-account state/op ids do not work on the other instance.
        self.assertFalse(a.callback(state_b, "code-b"))
        _, cross = a.connect_complete(op_b["op_id"], {})
        self.assertEqual(cross, 409)

        # Disconnecting one account does not affect the other.
        a.disconnect()
        self.assertEqual(a.status()["state"], "not_connected")
        self.assertFalse(file_a.exists())
        self.assertEqual(b.status()["state"], "connected")
        self.assertTrue(file_b.is_file())
        self.assertTrue(b.check()["ok"])

        # The other account's state/op cannot be replayed on the disconnected one.
        self.assertFalse(a.callback(state_b, "code-b-again"))

        # Two live instances of the same account are independent objects; disconnect
        # on one clears that instance and its file, and a new instance has no session.
        c = self._make("deezer", "account-c", dict(DEEZER_CONFIG, client_id="app-b", client_secret="secret-c"))
        op_c, _ = self._stage(c)
        _, code_c = c.connect_complete(op_c["op_id"], {})
        self.assertEqual(code_c, 200)
        c.disconnect()
        self.assertEqual(self._make("deezer", "account-c", dict(
            DEEZER_CONFIG, client_id="app-b", client_secret="secret-c"
        )).status()["state"], "not_connected")
        self.assertEqual(b.status()["state"], "connected")

    # ── hardening of the HTTP seam ──────────────────────────────────────────
    def test_fixed_domains_and_no_redirects(self):
        for good in (oauth_accounts.TIDAL_TOKEN_URL, oauth_accounts.DEEZER_TOKEN_URL):
            oauth_accounts._validate_endpoint(good)
        for bad in (
            "http://auth.tidal.com/v1/oauth2/token",
            "https://evil.example/oauth2/token",
            "https://auth.tidal.com.evil.example/v1/oauth2/token",
            "https://auth.tidal.com:443/v1/oauth2/token",
            "https://auth.tidal.com/v1/oauth2/token?x=1",
            "https://auth.tidal.com/other",
            "https://user@auth.tidal.com/v1/oauth2/token",
        ):
            with self.assertRaises(ValueError, msg=bad):
                oauth_accounts._validate_endpoint(bad)

        # The real transport seam refuses non-fixed endpoints before opening anything.
        with mock.patch.object(oauth_accounts.urllib.request, "build_opener") as opener:
            with self.assertRaises(ValueError):
                REAL_HTTP_POST_FORM("https://evil.example/token", {"a": "b"})
            opener.assert_not_called()
        # Redirect handler explicitly refuses redirects.
        handler = oauth_accounts._NoRedirectHandler()
        self.assertIsNone(handler.redirect_request(None, None, 302, "Found", {}, "https://evil.example/"))
        # The patched HTTP seam was never called in this test either.
        self.assertEqual(self.http.call_count, 0)


if __name__ == "__main__":
    unittest.main()
