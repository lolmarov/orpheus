"""Tests for the Qobuz account adapter (login, search, quality ladder, privacy)."""
import hashlib
import json
import shutil
import tempfile
import unittest
import urllib.parse
from pathlib import Path
from unittest import mock

import app as app_module
from accounts import Accounts
from auth import AuthStore
from qobuz_account import QobuzAccount
from test_sources import OWNER_TOKEN, wsgi_call

CONFIG = {"app_id": "950096963", "secrets": ["secret-one"]}
TIME = 1_700_000_000.0


class Clock:
    def __init__(self, value=TIME):
        self.value = value

    def __call__(self):
        return self.value

    def advance(self, seconds):
        self.value += seconds
        return self.value


class FakeQobuz:
    def __init__(self):
        self.calls = []
        self.login_status = 200
        self.login_body = {"user_auth_token": "tok-123", "user": {
            "email": "owner@mail.ru",
            "credential": {"label": "Sublime Hi-Res", "parameters": {"label": "Qobuz Studio"}},
            "subscription": {"end_date": "2027-01-11", "offer": "studio", "is_canceled": False}}}
        self.user_status = 200
        self.user_body = {
            "email": "owner@mail.ru",
            "credential": {"label": "Sublime Hi-Res", "parameters": {"label": "Qobuz Studio"}},
            "subscription": {"end_date": "2027-01-11", "offer": "studio", "is_canceled": False}}
        self.expected_secrets = {"secret-one"}
        self.search_status = 200
        self.search_items = [{
            "id": "track-1", "isrc": "USABC1234567", "title": "Song", "version": "",
            "duration": 180, "performer": {"name": "Artist"}, "streamable": True,
            "maximum_bit_depth": 24, "maximum_sampling_rate": 96,
        }]
        self.search_by_query = None
        self.file_status_override = None
        self.file_status_by_track = {}
        self.file_formats = {
            6: {"url": "https://cdn-1.qobuz.com/track-1.flac?sig=1", "bit_depth": 16,
                "sampling_rate": 44.1, "duration": 180},
        }

    def __call__(self, method, url, headers=None, body=None, timeout=0):
        self.calls.append({"method": method, "url": url, "headers": dict(headers or {}), "body": body})
        parts = urllib.parse.urlsplit(url)
        if parts.path.endswith("/user/login"):
            return self.login_status, json.dumps(self.login_body).encode("utf-8")
        if parts.path.endswith("/user/get"):
            return self.user_status, json.dumps(self.user_body).encode("utf-8")
        if parts.path.endswith("/catalog/search"):
            query = urllib.parse.parse_qs(parts.query).get("query", [""])[0]
            if self.search_by_query is not None:
                items = self.search_by_query.get(query, [])
            else:
                items = self.search_items
            return self.search_status, json.dumps({"tracks": {"items": items}}).encode("utf-8")
        if parts.path.endswith("/track/getFileUrl"):
            query = urllib.parse.parse_qs(parts.query)
            track_id = query["track_id"][0]
            fmt = int(query["format_id"][0])
            ts = query.get("request_ts", [""])[0]
            sig = query.get("request_sig", [""])[0]
            valid_sig = any(
                sig == hashlib.md5(
                    f"trackgetFileUrlformat_id{fmt}intentstreamtrack_id{track_id}{ts}{sec}".encode("utf-8")
                ).hexdigest()
                for sec in self.expected_secrets
            )
            if not ts or not valid_sig:
                return 400, json.dumps({"message": "Invalid Request Signature"}).encode("utf-8")
            if self.file_status_override is not None:
                return self.file_status_override, json.dumps({"message": "override"}).encode("utf-8")
            if track_id in self.file_status_by_track:
                return self.file_status_by_track[track_id], json.dumps({"message": "restricted"}).encode("utf-8")
            payload = self.file_formats.get(fmt)
            if payload is None:
                return 400, json.dumps({"message": "not available"}).encode("utf-8")
            return 200, json.dumps(payload).encode("utf-8")
        return 404, b"{}"


class QobuzBase(unittest.TestCase):
    def setUp(self):
        self.tmpdir = Path(tempfile.mkdtemp(prefix="qobuz_test_")).resolve()
        self.clock = Clock()
        self.http = FakeQobuz()
        self.account = QobuzAccount("qobuz_account", "Qobuz", CONFIG, self.tmpdir,
                                    clock=self.clock, http=self.http)

    def tearDown(self):
        shutil.rmtree(self.tmpdir, ignore_errors=True)

    def connect(self):
        started, code = self.account.connect_start()
        self.assertEqual(code, 200, started)
        op_id = started["operation"]["op_id"]
        return self.account.connect_complete(op_id, {"email": "owner@mail.ru", "password": "p@ss"})

    def query(self, **extra):
        payload = {"catalog_id": "qobuz:track-1", "isrc": "USABC1234567", "title": "Song",
                   "artist": "Artist", "version": "", "duration_ms": 180000, "quality": "cd"}
        payload.update(extra)
        return payload


class LoginTests(QobuzBase):
    def test_connect_start_offers_password_method(self):
        body, code = self.account.connect_start()
        self.assertEqual(code, 200)
        self.assertEqual(body["operation"]["method"], "password")
        self.assertEqual(body["operation"]["fields"], ["email", "password"])
        self.assertNotIn("verification_url", body["operation"])

    def test_login_stores_token_and_mask_only(self):
        body, code = self.connect()
        self.assertEqual(code, 200, body)
        status = body["source"]
        self.assertEqual(status["state"], "connected")
        self.assertEqual(status["available_quality"], "hires")
        self.assertIn("hi-res", status["capabilities"])
        self.assertIn("mp3-320", status["capabilities"])
        self.assertEqual(status["account_mask"], "o*****@mail.ru")
        self.assertEqual(status["subscription_plan"], "Qobuz Studio")
        self.assertEqual(status["subscription_expires_at"], "2027-01-11")
        self.assertFalse(status["subscription_canceled"])
        self.assertFalse(status["subscription_is_rolling"])
        stored = json.loads((self.tmpdir / "qobuz_account.qobuz.json").read_text(encoding="utf-8"))
        self.assertNotIn("password", json.dumps(stored).lower())
        self.assertNotIn("p@ss", json.dumps(stored))
        self.assertEqual(stored["user_token"], "tok-123")

    def test_wrong_password_keeps_previous_binding(self):
        body, code = self.connect()
        self.assertEqual(code, 200)
        self.http.login_status = 401
        self.http.login_body = {"message": "Wrong password"}
        op_id = self.account.connect_start()[0]["operation"]["op_id"]
        body, code = self.account.connect_complete(op_id, {"email": "owner@mail.ru", "password": "bad"})
        self.assertEqual(code, 409, body)
        self.assertEqual(body["error"], "invalid_credentials")
        self.assertEqual(self.account.status()["state"], "connected")
        # Password never lands in query string.
        login_calls = [c for c in self.http.calls if "/user/login" in c["url"]]
        self.assertTrue(login_calls)
        self.assertEqual(login_calls[-1]["method"], "POST")
        self.assertNotIn("bad", login_calls[-1]["url"])

        self.http.login_status = 403
        self.http.login_body = {"message": "Password login disabled"}
        op_id = self.account.connect_start()[0]["operation"]["op_id"]
        body, code = self.account.connect_complete(op_id, {"email": "owner@mail.ru", "password": "bad"})
        self.assertEqual(code, 409, body)
        self.assertEqual(body["error"], "password_login_disabled")

    def test_token_only_login_uses_user_get_and_detects_cd_tier(self):
        self.http.user_body = {
            "email": "cd@mail.ru",
            "credential": {"label": "Studio", "parameters": {"lossless_streaming": True, "hires_streaming": False}},
        }
        op_id = self.account.connect_start()[0]["operation"]["op_id"]
        body, code = self.account.connect_complete(op_id, {"token": "browser_session_token_123456"})
        self.assertEqual(code, 200, body)
        self.assertEqual(body["source"]["state"], "connected")
        self.assertEqual(body["source"]["available_quality"], "cd")
        self.assertEqual(body["source"]["account_mask"], "c***@mail.ru")
        self.assertTrue(any("/user/get" in c["url"] for c in self.http.calls))

    def test_bad_email_is_rejected_before_any_http(self):
        op_id = self.account.connect_start()[0]["operation"]["op_id"]
        before = len(self.http.calls)
        body, code = self.account.connect_complete(op_id, {"email": "nope", "password": "p"})
        self.assertEqual(code, 400, body)
        self.assertEqual(len(self.http.calls), before)

    def test_cancel_moves_nowhere(self):
        body, code = self.account.connect_cancel("op_unknown")
        self.assertEqual(code, 200)
        self.assertEqual(body["cancelled"], False)

    def test_token_stays_connected_past_local_window_until_qobuz_rejects(self):
        self.connect()
        old_exp = self.account.status()["session_expires_at"]
        self.clock.advance(40 * 24 * 3600)
        # Local timestamp alone must NOT disconnect an active Qobuz token.
        self.assertEqual(self.account.status()["state"], "connected")
        outcome = self.account.resolve(self.query())
        self.assertTrue(outcome.ok, outcome)
        # Successful check refreshes the rolling expiry timestamp.
        check = self.account.check()
        self.assertTrue(check["ok"], check)
        self.assertGreater(self.account.status()["session_expires_at"], old_exp)
        # Real 401 from Qobuz still expires and clears the session.
        self.http.user_status = 401
        check2 = self.account.check()
        self.assertFalse(check2["ok"])
        self.assertEqual(check2["error_code"], "session_expired")
        self.assertEqual(self.account.status()["state"], "not_connected")


class ResolveTests(QobuzBase):
    def setUp(self):
        super().setUp()
        self.connect()

    def test_cd_request_returns_cd_and_hides_upstream(self):
        outcome = self.account.resolve(self.query(quality="cd"))
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.fmt, "flac")
        self.assertEqual(outcome.quality_id, "cd")
        self.assertEqual(outcome.bit_depth, 16)
        self.assertEqual(outcome.sample_rate, 44100)
        self.assertEqual(outcome.content_type, "audio/flac")
        self.assertIn("qobuz.com", outcome.upstream_host_suffixes)
        self.assertEqual(outcome.visibility, "public")
        self.assertTrue(outcome.isrc_matched)

    def test_cd_falls_back_to_hi_res_when_cd_is_missing(self):
        self.http.file_formats.pop(6)
        self.http.file_formats[27] = {"url": "https://cdn-1.qobuz.com/track-1-hires.flac",
                                      "bit_depth": 24, "sampling_rate": 192, "duration": 180}
        outcome = self.account.resolve(self.query(quality="cd"))
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.quality_id, "hi-res")
        self.assertEqual(outcome.bit_depth, 24)
        self.assertEqual(outcome.sample_rate, 192000)

    def test_subscription_without_hires_is_clamped_to_cd(self):
        self.http.login_body = {"user_auth_token": "tok-cd", "user": {
            "email": "owner@mail.ru", "credential": {"label": "Premium"}}}
        self.account.disconnect()
        self.connect()
        self.assertEqual(self.account.status()["available_quality"], "cd")
        self.http.file_formats = {6: {"url": "https://cdn.qobuz.com/cd.flac", "bit_depth": 16,
                                      "sampling_rate": 44.1, "duration": 180}}
        outcome = self.account.resolve(self.query(quality="hi-res"))
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.quality_id, "cd")
        formats_tried = [int(urllib.parse.parse_qs(urllib.parse.urlsplit(call["url"]).query)["format_id"][0])
                         for call in self.http.calls if call["url"].endswith("/getFileUrl")]
        self.assertNotIn(27, formats_tried)

    def test_medium_quality_returns_mp3_320(self):
        self.http.file_formats[5] = {"url": "https://cdn.qobuz.com/track-1.mp3", "bit_depth": 0,
                                     "sampling_rate": 0, "duration": 180}
        outcome = self.account.resolve(self.query(quality="aac320"))
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.fmt, "mp3")
        self.assertEqual(outcome.quality_id, "mp3-320")
        self.assertEqual(outcome.bitrate, 320000)
        self.assertEqual(outcome.content_type, "audio/mpeg")

    def test_unknown_quality_is_refused(self):
        outcome = self.account.resolve(self.query(quality="small"))
        self.assertEqual(outcome.http_status, 422)
        self.assertEqual(outcome.error_code, "quality_unavailable")

    def test_auto_registered_device_gets_the_owner_account(self):
        outcome = self.account.resolve(self.query(), trust_scope="public")
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.visibility, "public", "grant must be usable by the auto-registered device")
        self.assertTrue(self.account.is_grant_authorized(outcome.track_key, "", "public"))

    def test_duration_mismatch_is_reported(self):
        outcome = self.account.resolve(self.query(duration_ms=240000))
        self.assertEqual(outcome.http_status, 422)
        self.assertEqual(outcome.error_code, "duration_mismatch")

    def test_version_mismatch_is_reported(self):
        outcome = self.account.resolve(self.query(version="Live"))
        self.assertEqual(outcome.http_status, 422)
        self.assertEqual(outcome.error_code, "version_mismatch")

    def test_empty_catalog_is_not_found(self):
        self.http.search_items = []
        outcome = self.account.resolve(self.query())
        self.assertEqual(outcome.http_status, 404)
        self.assertEqual(outcome.error_code, "not_found")

    def test_disconnected_account_is_not_used(self):
        self.account.disconnect()
        outcome = self.account.resolve(self.query())
        self.assertEqual(outcome.http_status, 401)

    def test_check_clears_dead_session(self):
        self.http.user_status = 401
        state_file = self.tmpdir / "qobuz_account.qobuz.json"
        self.assertTrue(state_file.exists())
        result = self.account.check()
        self.assertFalse(result["ok"])
        self.assertEqual(result["error_code"], "session_expired")
        self.assertEqual(self.account.status()["state"], "not_connected")
        self.assertFalse(state_file.exists())

    def test_get_file_url_falls_back_to_second_secret_and_caches_it(self):
        account = QobuzAccount(
            "qobuz_multi", "Qobuz",
            {"app_id": "950096963", "secrets": ["bad-secret", "good-secret"]},
            self.tmpdir, clock=self.clock, http=self.http,
        )
        self.assertTrue(account.configured)
        op_id = account.connect_start()[0]["operation"]["op_id"]
        self.assertEqual(account.connect_complete(op_id, {"token": "browser_session_token_abcdef"})[1], 200)
        self.http.expected_secrets = {"good-secret"}
        outcome = account.resolve(self.query(quality="cd"))
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(account._active_secret, "good-secret")

    def test_find_track_skips_unstreamable_and_falls_back_from_isrc(self):
        self.http.search_by_query = {
            "USABC1234567": [{"id": "dead-1", "isrc": "USABC1234567", "title": "Song",
                              "performer": {"name": "Artist"}, "duration": 180, "streamable": False}],
            "Song Artist": [{"id": "live-1", "isrc": "USABC1234567", "title": "Song",
                             "version": "Remastered", "performer": {"name": "Artist"},
                             "duration": 180, "streamable": True}],
        }
        outcome = self.account.resolve(self.query(quality="cd", version=""))
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.track_key, "qobuz:live-1")

    def test_403_on_get_file_url_does_not_wipe_session(self):
        self.http.file_status_override = 403
        outcome = self.account.resolve(self.query(quality="cd"))
        self.assertFalse(outcome.ok)
        self.assertEqual(outcome.http_status, 403)
        self.assertEqual(outcome.error_code, "download_forbidden")
        self.assertEqual(self.account.status()["state"], "connected")

    def test_hires_request_returning_16_44_reports_cd_quality_id(self):
        self.http.file_formats[27] = {
            "url": "https://cdn-1.qobuz.com/track-1-16.flac",
            "bit_depth": 16, "sampling_rate": 44.1, "duration": 180,
        }
        outcome = self.account.resolve(self.query(quality="hi-res"))
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.bit_depth, 16)
        self.assertEqual(outcome.sample_rate, 44100)
        self.assertEqual(outcome.quality_id, "cd")

    def test_check_probes_flac_magic_when_probe_hook_enabled(self):
        probed = QobuzAccount(
            "qobuz_account", "Qobuz", CONFIG, self.tmpdir,
            clock=self.clock, http=self.http,
            probe_stream=lambda _url: (206, b"fLaC\x80\x00\x00\x22" + b"\x00" * 8),
        )
        self.http.search_by_query = {
            "Get Lucky Daft Punk": [{
                "id": "track-gl", "isrc": "USQX91300108", "title": "Get Lucky", "version": "",
                "duration": 369, "performer": {"name": "Daft Punk"}, "streamable": True,
            }]
        }
        result = probed.check()
        self.assertTrue(result["ok"])
        self.assertTrue(result["file_check_ok"])

    def test_multi_candidate_fallback_when_first_release_returns_403(self):
        self.http.search_items = [
            {"id": "track-1", "isrc": "USABC1234567", "title": "Song", "version": "",
             "duration": 180, "performer": {"name": "Artist"}, "streamable": True},
            {"id": "track-2", "isrc": "USABC1234567", "title": "Song", "version": "Remastered",
             "duration": 181, "performer": {"name": "Artist"}, "streamable": True},
        ]
        self.http.file_status_by_track = {"track-1": 403}
        outcome = self.account.resolve(self.query(quality="cd"))
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.track_key, "qobuz:track-2")

    def test_clean_query_and_album_artist_matching(self):
        self.http.search_by_query = {
            "Song Artist": [{
                "id": "track-alb", "isrc": "USNEW0000001", "title": "Song", "version": "",
                "duration": 180, "performer": {"name": "Guest"},
                "album": {"artist": {"name": "Artist"}}, "streamable": True,
            }]
        }
        outcome = self.account.resolve(self.query(
            isrc="", title="Song (feat. Guest) - Remastered", artist="Artist, Other", version="",
        ))
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.track_key, "qobuz:track-alb")
        search_queries = [
            urllib.parse.parse_qs(urllib.parse.urlsplit(c["url"]).query).get("query", [""])[0]
            for c in self.http.calls if "/catalog/search" in c["url"]
        ]
        self.assertIn("Song Artist", search_queries)

    def test_bilingual_title_matching(self):
        self.http.search_items = [{
            "id": "track-jp", "isrc": "JP0000000001", "title": "Hoshi No Arika", "version": "",
            "duration": 260, "performer": {"name": "Falcom Sound Team jdk"}, "streamable": True,
        }]
        outcome = self.account.resolve(self.query(
            isrc="", title="星の在り処 - Hoshi No Arika",
            artist="Falcom Sound Team jdk", duration_ms=260000, version="",
        ))
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.track_key, "qobuz:track-jp")

    def test_wide_duration_window_matches_within_45s_and_rejects_60s(self):
        self.http.search_items = [{
            "id": "track-wide", "isrc": "USABC1234567", "title": "Song", "version": "",
            "duration": 210, "performer": {"name": "Artist"}, "streamable": True,
        }]
        outcome = self.account.resolve(self.query(isrc="", duration_ms=180000))
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.track_key, "qobuz:track-wide")

        too_far = self.account.resolve(self.query(isrc="", duration_ms=150000))
        self.assertFalse(too_far.ok)
        self.assertEqual(too_far.http_status, 422)
        self.assertEqual(too_far.error_code, "duration_mismatch")

    def test_isrc_with_invalid_duration_falls_back_to_meta_search(self):
        self.http.search_by_query = {
            "USABC1234567": [{
                "id": "wrong-dur", "isrc": "USABC1234567", "title": "Song", "version": "",
                "duration": 120, "performer": {"name": "Artist"}, "streamable": True,
            }],
            "Song Artist": [{
                "id": "good-alb", "isrc": "USABC9999999", "title": "Song", "version": "",
                "duration": 182, "performer": {"name": "Artist"}, "streamable": True,
            }],
        }
        outcome = self.account.resolve(self.query(duration_ms=180000))
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.track_key, "qobuz:good-alb")


class ConfigTests(unittest.TestCase):
    def test_unconfigured_account_cannot_connect(self):
        tmp = Path(tempfile.mkdtemp(prefix="qobuz_cfg_"))
        try:
            account = QobuzAccount("qobuz_account", "Qobuz", {}, tmp, clock=Clock())
            self.assertFalse(account.configured)
            body, code = account.connect_start()
            self.assertEqual(code, 409)
            self.assertEqual(body["error"], "provider_unconfigured")
            self.assertFalse(account.status()["can_connect"])
        finally:
            shutil.rmtree(tmp, ignore_errors=True)

    def test_configured_flag_true_when_config_valid(self):
        tmp = Path(tempfile.mkdtemp(prefix="qobuz_cfg_ok_"))
        try:
            account = QobuzAccount("qobuz_account", "Qobuz", CONFIG, tmp, clock=Clock())
            self.assertTrue(account.configured)
        finally:
            shutil.rmtree(tmp, ignore_errors=True)


class EndToEndGatewayTests(unittest.TestCase):
    def test_owner_token_login_to_device_resolve_and_proxy_stream(self):
        tmp = Path(tempfile.mkdtemp(prefix="qobuz_e2e_")).resolve()
        try:
            music = tmp / "music"
            music.mkdir()
            (tmp / "providers.json").write_text(json.dumps({"qobuz": CONFIG}), encoding="utf-8")
            fake_qobuz = FakeQobuz()
            clock = Clock()
            accounts = Accounts(tmp, tmp / "providers.json", music)
            qobuz = accounts.items["qobuz_account"]
            qobuz._http = fake_qobuz
            qobuz._clock = clock
            self.assertTrue(qobuz.configured)

            auth = AuthStore(owner_token_hash=hashlib.sha256(OWNER_TOKEN.encode()).hexdigest(), clock=clock)
            app = app_module.create_app(auth, accounts=accounts, clock=clock)

            owner_hdr = "Bearer " + OWNER_TOKEN
            code, started, _ = wsgi_call(app, "POST", "/owner/sources/qobuz_account/connect/start", {}, owner_hdr)
            self.assertEqual(code, 200, started)
            op_id = started["operation"]["op_id"]

            code, completed, _ = wsgi_call(
                app, "POST", "/owner/sources/qobuz_account/connect/complete",
                {"op_id": op_id, "token": "browser_session_token_999999"}, owner_hdr,
            )
            self.assertEqual(code, 200, completed)
            self.assertEqual(completed["source"]["state"], "connected")

            code, pair, _ = wsgi_call(app, "POST", "/owner/devices/pair", {"label": "Phone"}, owner_hdr)
            self.assertEqual(code, 200, pair)
            code, dev, _ = wsgi_call(app, "POST", "/v1/pair/claim", {"pair_code": pair["pair_code"]})
            self.assertEqual(code, 200, dev)
            dev_hdr = "Bearer " + dev["device_token"]

            code, res, _ = wsgi_call(
                app, "POST", "/v1/resolve",
                {"isrc": "USABC1234567", "title": "Song", "artist": "Artist", "durationMs": 180000, "quality": "cd"},
                dev_hdr,
            )
            self.assertEqual(code, 200, res)
            self.assertEqual(res["format"], "flac")
            self.assertEqual(res["quality"], "cd")
            self.assertNotIn("qobuz.com", json.dumps(res))

            class _ChunkedUpstream:
                status = 200
                def __init__(self, data):
                    self._data = data
                    self._pos = 0
                def header(self, name, default=""):
                    return default
                def read(self, size=65536):
                    chunk = self._data[self._pos:self._pos + size]
                    self._pos += len(chunk)
                    return chunk
                def close(self):
                    pass

            with mock.patch("upstream.open_stream", return_value=_ChunkedUpstream(b"fLaC" + b"X" * 128)):
                code, stream_body, headers = wsgi_call(app, "GET", res["grant_url"], None, dev_hdr)
            self.assertEqual(code, 200)
            self.assertEqual(stream_body, b"fLaC" + b"X" * 128)
            self.assertNotIn("content-length", headers)
        finally:
            shutil.rmtree(tmp, ignore_errors=True)


class QobuzMatchingParityTests(QobuzBase):
    def test_performers_plus_suffix_and_oembed_recovery(self):
        self.account.connect_complete(self.account.connect_start()[0]["operation"]["op_id"], {
            "email": "owner@mail.ru", "password": "pw",
        })
        calls = []

        def custom_http(method, url, headers=None, body=None, timeout=0):
            calls.append(url)
            if "youtube.com/oembed" in url:
                if "REALRMX1234" in url:
                    return 200, json.dumps({"title": "Real Song (Official Club Remix)"}).encode("utf-8")
                return 200, json.dumps({"title": "Skrillex & Damian Marley - Make It Bun Dem [OFFICIAL VIDEO]"}).encode("utf-8")
            parts = urllib.parse.urlsplit(url)
            if parts.path.endswith("/catalog/search"):
                q = urllib.parse.parse_qs(parts.query).get("query", [""])[0]
                if q == "DEMON'S SHOT Aiobahn":
                    return 200, json.dumps({"tracks": {"items": [{
                        "id": "452299157", "title": "DEMON'S SHOT (feat. DEMONDICE)", "duration": 255,
                        "performer": {"name": "Aiobahn"}, "streamable": True,
                        "performers": "Aiobahn, MainArtist - DEMONDICE, FeaturedArtist - Someone, Composer",
                    }]}}).encode("utf-8")
                if q.startswith("Make It Bun Dem ") and "remix" not in q.lower():
                    return 200, json.dumps({"tracks": {"items": [{
                        "id": "6314860", "title": "Make It Bun Dem", "duration": 214,
                        "performer": {"name": "Skrillex"}, "streamable": True,
                        "performers": "Skrillex, MainArtist - Damian Marley, FeaturedArtist",
                    }]}}).encode("utf-8")
                if q.startswith("Real Song "):
                    return 200, json.dumps({"tracks": {"items": [{
                        "id": "777", "title": "Real Song", "duration": 200,
                        "performer": {"name": "Artist"}, "streamable": True,
                    }]}}).encode("utf-8")
                if q == "Suisoh":
                    return 200, json.dumps({"tracks": {"items": [{
                        "id": "295848880", "title": "BAKENOHANA", "duration": 195,
                        "performer": {"name": "Suisoh"}, "streamable": True,
                    }]}}).encode("utf-8")
                return 200, json.dumps({"tracks": {"items": []}}).encode("utf-8")
            return self.http(method, url, headers=headers, body=body, timeout=timeout)

        self.account._http = custom_http

        shot = self.account.resolve({
            "title": "DEMON'S SHOT (feat. DEMONDICE)",
            "artist": "Aiobahn +81",
            "duration_ms": 255000,
            "quality": "cd",
        })
        self.assertTrue(shot.ok, shot)
        self.assertEqual(shot.track_key, "qobuz:452299157")

        bun = self.account.resolve({
            "catalog_id": "ytmusic:track:BGpzGu9Yp6Y",
            "title": "Make It Bun Dem (Electro Body trance remix by Sthilmann)",
            "artist": "Skrillex, Damian Marley",
            "duration_ms": 214000,
            "quality": "cd",
        })
        self.assertTrue(bun.ok, bun)
        self.assertEqual(bun.track_key, "qobuz:6314860")

        # Real remix must NOT be stripped down to the original.
        real_rmx = self.account.resolve({
            "catalog_id": "ytmusic:track:REALRMX1234",
            "title": "Real Song (Club Remix)",
            "artist": "Artist",
            "duration_ms": 200000,
            "quality": "cd",
        })
        self.assertFalse(real_rmx.ok, "Real remix must not match original")

        # Non-Latin JP -> EN unique duration fallback (+-4s).
        jp = self.account.resolve({
            "title": "化けの花",
            "artist": "Suisoh",
            "duration_ms": 195000,
            "quality": "cd",
        })
        self.assertTrue(jp.ok, jp)
        self.assertEqual(jp.track_key, "qobuz:295848880")


if __name__ == "__main__":
    unittest.main()



