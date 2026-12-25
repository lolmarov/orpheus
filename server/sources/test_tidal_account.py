"""Tests for the TIDAL account adapter (device login, search, quality ladder)."""
import json
import shutil
import tempfile
import unittest
import urllib.parse
from pathlib import Path

from tidal_account import TidalAccount

CONFIG = {"client_id": "tidal-client", "scope": "r_usr w_usr", "country_code": "US"}
TIME = 1_700_000_000.0


class Clock:
    def __init__(self, value=TIME):
        self.value = value

    def __call__(self):
        return self.value

    def advance(self, seconds):
        self.value += seconds
        return self.value


class FakeTidal:
    def __init__(self):
        self.calls = []
        self.token_queue = [{"error": "authorization_pending"}]
        self.token_ok = {"access_token": "tok-1", "refresh_token": "ref-1", "expires_in": 3600}
        self.search_items = [{
            "id": 777, "title": "Song", "version": "", "duration": 180,
            "isrc": "USABC1234567", "artists": [{"name": "Artist"}],
        }]
        self.search_status = 200
        self.stream = {
            "LOSSLESS": {"manifestMimeType": "application/vnd.tidal.bts",
                         "manifest": json.dumps({"urls": ["https://cdn-1.tidal.com/track.flac"]})},
            "HI_RES_LOSSLESS": {"manifestMimeType": "application/dash+xml",
                                "manifest": json.dumps({"urls": ["https://cdn.tidal.com/a", "https://cdn.tidal.com/b"]})},
            "HIGH": {"manifestMimeType": "application/vnd.tidal.bts",
                     "manifest": json.dumps({"urls": ["https://cdn-1.tidal.com/track.m4a"]})},
        }

    def __call__(self, method, url, headers=None, body=None, timeout=0):
        self.calls.append({"method": method, "url": url, "headers": dict(headers or {}), "body": body})
        parts = urllib.parse.urlsplit(url)
        if parts.path.endswith("/device_authorization"):
            return 200, json.dumps({
                "deviceCode": "dev-1", "userCode": "ABCD", "verificationUri": "https://link.tidal.com",
                "expiresIn": 300,
            }).encode("utf-8")
        if parts.path.endswith("/oauth2/token"):
            if self.token_queue:
                return 400, json.dumps(self.token_queue.pop(0)).encode("utf-8")
            return 200, json.dumps(self.token_ok).encode("utf-8")
        if parts.path.endswith("/search/tracks"):
            return self.search_status, json.dumps({"items": self.search_items}).encode("utf-8")
        if "/playbackinfopostpaywall" in parts.path:
            query = urllib.parse.parse_qs(parts.query)
            audio = query["audioquality"][0]
            payload = self.stream.get(audio)
            if payload is None:
                return 404, b"{}"
            return 200, json.dumps(payload).encode("utf-8")
        if parts.path.endswith("/sessions"):
            return 200, json.dumps({"countryCode": "US"}).encode("utf-8")
        return 404, b"{}"


class TidalBase(unittest.TestCase):
    def setUp(self):
        self.tmpdir = Path(tempfile.mkdtemp(prefix="tidal_test_")).resolve()
        self.clock = Clock()
        self.http = FakeTidal()
        self.account = TidalAccount("tidal_account", "TIDAL", CONFIG, self.tmpdir,
                                    clock=self.clock, http=self.http,
                                    sleep=self.clock.advance)

    def tearDown(self):
        shutil.rmtree(self.tmpdir, ignore_errors=True)

    def connect(self):
        started, code = self.account.connect_start()
        self.assertEqual(code, 200, started)
        body, code = self.account.connect_complete(started["operation"]["op_id"], {})
        self.assertEqual(code, 200, body)
        return body

    def query(self, **extra):
        payload = {"catalog_id": "tidal:777", "isrc": "USABC1234567", "title": "Song",
                   "artist": "Artist", "version": "", "duration_ms": 180000, "quality": "cd"}
        payload.update(extra)
        return payload


class LoginTests(TidalBase):
    def test_device_start_exposes_link_and_code(self):
        started, code = self.account.connect_start()
        self.assertEqual(code, 200)
        op = started["operation"]
        self.assertEqual(op["method"], "device")
        self.assertEqual(op["user_code"], "ABCD")
        self.assertEqual(op["verification_url"], "https://link.tidal.com")
        self.assertNotIn("password", json.dumps(started).lower())

    def test_complete_polls_until_confirmed_and_stores_token(self):
        body = self.connect()
        self.assertEqual(body["source"]["state"], "connected")
        self.assertEqual(len(self.http.calls) >= 3, True)
        stored = json.loads((self.tmpdir / "tidal_account.tidal.json").read_text(encoding="utf-8"))
        self.assertEqual(stored["access_token"], "tok-1")

    def test_denied_login_is_reported(self):
        self.http.token_queue = [{"error": "access_denied"}]
        started, _ = self.account.connect_start()
        body, code = self.account.connect_complete(started["operation"]["op_id"], {})
        self.assertEqual(code, 409, body)
        self.assertEqual(body["error"], "authorization_failed")
        self.assertEqual(self.account.status()["state"], "not_connected")

    def test_unknown_operation_is_rejected(self):
        body, code = self.account.connect_complete("op_nope", {})
        self.assertEqual(code, 409)
        self.assertEqual(body["error"], "invalid_operation")

    def test_check_clears_dead_session(self):
        self.connect()
        handler = self.http

        def dead(method, url, headers=None, body=None, timeout=0):
            parts = urllib.parse.urlsplit(url)
            if parts.path.endswith("/sessions"):
                return 401, b"{}"
            return handler(method, url, headers=headers, body=body, timeout=timeout)

        self.account._http = dead
        result = self.account.check()
        self.assertFalse(result["ok"])
        self.assertEqual(result["error_code"], "session_expired")
        self.assertEqual(self.account.status()["state"], "not_connected")


class ResolveTests(TidalBase):
    def setUp(self):
        super().setUp()
        self.connect()

    def test_cd_returns_direct_flac(self):
        outcome = self.account.resolve(self.query(quality="cd"))
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.fmt, "flac")
        self.assertEqual(outcome.quality_id, "cd")
        self.assertEqual(outcome.bit_depth, 16)
        self.assertEqual(outcome.media_url, "https://cdn-1.tidal.com/track.flac")
        self.assertIn("tidal.com", outcome.upstream_host_suffixes)
        self.assertEqual(outcome.visibility, "private")

    def test_segmented_stream_falls_back_to_next_ladder_step(self):
        outcome = self.account.resolve(self.query(quality="cd"))
        self.assertTrue(outcome.ok, outcome)
        # HI_RES_LOSSLESS in the fixture is segmented, so CD ladder lands on it last only if direct.
        tried = [urllib.parse.parse_qs(urllib.parse.urlsplit(c["url"]).query)["audioquality"][0]
                 for c in self.http.calls if "playbackinfopostpaywall" in c["url"]]
        self.assertEqual(tried[0], "LOSSLESS")

    def test_segmented_only_quality_is_refused(self):
        self.http.stream = {"LOSSLESS": self.http.stream["HI_RES_LOSSLESS"],
                            "HI_RES_LOSSLESS": self.http.stream["HI_RES_LOSSLESS"]}
        outcome = self.account.resolve(self.query(quality="cd"))
        self.assertFalse(outcome.ok)
        self.assertEqual(outcome.error_code, "quality_unavailable")

    def test_medium_returns_aac_320(self):
        outcome = self.account.resolve(self.query(quality="aac320"))
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.fmt, "m4a")
        self.assertEqual(outcome.quality_id, "aac-320")
        self.assertEqual(outcome.bitrate, 320000)

    def test_cd_subscription_never_asks_for_hi_res(self):
        self.http.token_ok = {"access_token": "tok-2", "refresh_token": "r2", "expires_in": 3600}
        self.account.disconnect()
        self.connect()
        self.assertEqual(self.account.status()["available_quality"], "cd")
        self.account.resolve(self.query(quality="hi-res"))
        tried = [urllib.parse.parse_qs(urllib.parse.urlsplit(c["url"]).query)["audioquality"][0]
                 for c in self.http.calls if "playbackinfopostpaywall" in c["url"]]
        self.assertNotIn("HI_RES_LOSSLESS", tried)

    def test_foreign_device_is_denied(self):
        outcome = self.account.resolve(self.query(), trust_scope="public")
        self.assertEqual(outcome.http_status, 403)

    def test_duration_mismatch(self):
        outcome = self.account.resolve(self.query(duration_ms=300000))
        self.assertEqual(outcome.http_status, 422)
        self.assertEqual(outcome.error_code, "duration_mismatch")

    def test_empty_search_is_not_found(self):
        self.http.search_items = []
        outcome = self.account.resolve(self.query())
        self.assertEqual(outcome.http_status, 404)

    def test_disconnected_account_is_not_used(self):
        self.account.disconnect()
        outcome = self.account.resolve(self.query())
        self.assertEqual(outcome.http_status, 401)

    def test_unconfigured_account_cannot_connect(self):
        account = TidalAccount("tidal_account", "TIDAL", {}, self.tmpdir, clock=self.clock)
        body, code = account.connect_start()
        self.assertEqual(code, 409)
        self.assertEqual(body["error"], "provider_unconfigured")


if __name__ == "__main__":
    unittest.main()
