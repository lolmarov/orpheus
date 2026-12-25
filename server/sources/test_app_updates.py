"""Tests for server-side Orpheus app self-update endpoints and storage."""
from __future__ import annotations

import hashlib
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from app import create_app, restricted
from app_updates import AppUpdateStore
from auth import AuthStore

OWNER_TOKEN = "owner_secret_token_for_tests_1234567890"


def _make_fake_apk(tag: bytes = b"v1") -> tuple[bytes, str]:
    # Valid ZIP local header prefix followed by deterministic payload.
    data = b"PK\x03\x04" + b"\x14\x00\x00\x00" + (tag * 1024)
    return data, hashlib.sha256(data).hexdigest()


def _wsgi_call(app, method: str, path: str, *, query: str = "", body: bytes = b"", headers: dict | None = None):
    raw_headers = headers or {}
    env = {
        "REQUEST_METHOD": method,
        "PATH_INFO": path,
        "QUERY_STRING": query,
        "CONTENT_LENGTH": str(len(body)) if body else raw_headers.get("CONTENT_LENGTH", "0"),
        "wsgi.input": io.BytesIO(body),
        "REMOTE_ADDR": "203.0.113.10",
    }
    if "Content-Type" in raw_headers:
        env["CONTENT_TYPE"] = raw_headers["Content-Type"]
    for k, v in raw_headers.items():
        if k.lower() in ("content-type", "content-length"):
            continue
        env["HTTP_" + k.upper().replace("-", "_")] = v

    captured = {}

    def start_response(status, resp_headers):
        captured["status"] = int(status.split(" ", 1)[0])
        captured["headers"] = {k.lower(): v for k, v in resp_headers}

    chunks = []
    resp = app(env, start_response)
    try:
        for chunk in resp:
            chunks.append(chunk)
    finally:
        if hasattr(resp, "close"):
            resp.close()
    return captured["status"], captured["headers"], b"".join(chunks)


class AppUpdatesTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        owner_hash = hashlib.sha256(OWNER_TOKEN.encode("utf-8")).hexdigest()
        self.store = AuthStore(owner_token_hash=owner_hash, state_path=self.root / "devices.json")
        self.updates = AppUpdateStore(self.root / "releases")
        self.app = create_app(self.store, updates_store=self.updates)
        self.public_app = restricted(self.app, public=True)
        self.owner_hdr = {"Authorization": f"Bearer {OWNER_TOKEN}"}

    def tearDown(self):
        self._tmp.cleanup()

    def _upload_and_publish(self, version_code=700, version_name="0.7.0", abi="arm64-v8a", tag=b"700", mandatory=False, min_sup=0, channel="stable"):
        apk, sha = _make_fake_apk(tag)
        st, _, raw = _wsgi_call(
            self.app,
            "PUT",
            f"/owner/app/releases/{version_code}/{abi}.apk",
            body=apk,
            headers={
                **self.owner_hdr,
                "Content-Type": "application/vnd.android.package-archive",
                "X-Expected-SHA256": sha,
            },
        )
        self.assertEqual(st, 200, raw)
        payload = json.dumps({
            "version_code": version_code,
            "version_name": version_name,
            "channel": channel,
            "summary": f"Release {version_name}",
            "highlights": ["One", "Two"],
            "changelog_md": "### Новое\n- Обновления в приложении",
            "min_supported_version_code": min_sup,
            "mandatory": mandatory,
            "apks": {abi: sha},
        }).encode("utf-8")
        st, _, raw = _wsgi_call(
            self.app,
            "POST",
            "/owner/app/release/publish",
            body=payload,
            headers={**self.owner_hdr, "Content-Type": "application/json"},
        )
        self.assertEqual(st, 200, raw)
        return apk, sha

    def test_empty_release_returns_no_update(self):
        st, _, raw = _wsgi_call(self.public_app, "GET", "/v1/app/update", query="versionCode=601&abi=arm64-v8a")
        self.assertEqual(st, 200)
        data = json.loads(raw)
        self.assertFalse(data["update_available"])
        self.assertIsNone(data["latest"])

    def test_publish_check_etag_and_304(self):
        _apk, sha = self._upload_and_publish(700, "0.7.0")
        st, hdrs, raw = _wsgi_call(self.public_app, "GET", "/v1/app/update", query="versionCode=601&abi=arm64-v8a")
        self.assertEqual(st, 200)
        data = json.loads(raw)
        self.assertTrue(data["update_available"])
        self.assertEqual(data["latest"]["version_code"], 700)
        self.assertEqual(data["latest"]["apk"]["url"], "/v1/app/releases/700/arm64-v8a.apk")
        self.assertEqual(data["latest"]["apk"]["sha256"], sha)
        etag = hdrs["etag"]
        st2, _, raw2 = _wsgi_call(
            self.public_app,
            "GET",
            "/v1/app/update",
            query="versionCode=601&abi=arm64-v8a",
            headers={"If-None-Match": etag},
        )
        self.assertEqual(st2, 304)
        self.assertEqual(raw2, b"")

        # Same version -> update_available False, latest still returned for What's New.
        st3, _, raw3 = _wsgi_call(self.public_app, "GET", "/v1/app/update", query="versionCode=700&abi=arm64-v8a")
        self.assertEqual(st3, 200)
        d3 = json.loads(raw3)
        self.assertFalse(d3["update_available"])
        self.assertEqual(d3["latest"]["version_name"], "0.7.0")

    def test_abi_selection_and_universal_fallback(self):
        self._upload_and_publish(700, "0.7.0", abi="arm64-v8a")
        st, _, raw = _wsgi_call(self.public_app, "GET", "/v1/app/update", query="versionCode=601&abi=armeabi-v7a")
        self.assertEqual(st, 200)
        self.assertFalse(json.loads(raw)["update_available"])

        self._upload_and_publish(701, "0.7.1", abi="universal", tag=b"701")
        st2, _, raw2 = _wsgi_call(self.public_app, "GET", "/v1/app/update", query="versionCode=601&abi=armeabi-v7a")
        self.assertEqual(st2, 200)
        d2 = json.loads(raw2)
        self.assertTrue(d2["update_available"])
        self.assertEqual(d2["latest"]["apk"]["abi"], "universal")

    def test_range_if_range_head_and_416(self):
        apk, sha = self._upload_and_publish(700, "0.7.0")
        st_h, hdrs_h, body_h = _wsgi_call(self.public_app, "HEAD", "/v1/app/releases/700/arm64-v8a.apk")
        self.assertEqual(st_h, 200)
        self.assertEqual(body_h, b"")
        self.assertEqual(int(hdrs_h["content-length"]), len(apk))
        self.assertEqual(hdrs_h["content-type"], "application/vnd.android.package-archive")

        st_r, hdrs_r, body_r = _wsgi_call(
            self.public_app,
            "GET",
            "/v1/app/releases/700/arm64-v8a.apk",
            headers={"Range": "bytes=10-59", "If-Range": f'"{sha}"'},
        )
        self.assertEqual(st_r, 206)
        self.assertEqual(body_r, apk[10:60])
        self.assertEqual(hdrs_r["content-range"], f"bytes 10-59/{len(apk)}")

        # If-Range mismatch serves full 200 OK.
        st_m, _, body_m = _wsgi_call(
            self.public_app,
            "GET",
            "/v1/app/releases/700/arm64-v8a.apk",
            headers={"Range": "bytes=10-59", "If-Range": '"0000"'},
        )
        self.assertEqual(st_m, 200)
        self.assertEqual(body_m, apk)

        st_bad, _, _ = _wsgi_call(
            self.public_app,
            "GET",
            "/v1/app/releases/700/arm64-v8a.apk",
            headers={"Range": "bytes=999999-"},
        )
        self.assertEqual(st_bad, 416)

    def test_security_owner_isolation_and_path_traversal(self):
        # Owner routes blocked completely on public listener.
        st, _, _ = _wsgi_call(self.public_app, "GET", "/owner/app/release", headers=self.owner_hdr)
        self.assertEqual(st, 404)
        st_noauth, _, _ = _wsgi_call(self.app, "GET", "/owner/app/release")
        self.assertEqual(st_noauth, 401)

        # Path traversal & invalid ABI rejected.
        for bad_path in (
            "/v1/app/releases/../secrets.apk",
            "/v1/app/releases/700/x86_64.apk",
            "/v1/app/releases/abc/arm64-v8a.apk",
        ):
            st_t, _, _ = _wsgi_call(self.public_app, "GET", bad_path)
            self.assertIn(st_t, (400, 404), bad_path)

        # Non-ZIP and bad SHA rejected on upload.
        st_zip, _, _ = _wsgi_call(
            self.app,
            "PUT",
            "/owner/app/releases/700/arm64-v8a.apk",
            body=b"NOT_AN_APK_FILE_AT_ALL",
            headers={**self.owner_hdr, "Content-Type": "application/vnd.android.package-archive"},
        )
        self.assertEqual(st_zip, 400)

        apk, _sha = _make_fake_apk(b"abc")
        st_sha, _, _ = _wsgi_call(
            self.app,
            "PUT",
            "/owner/app/releases/700/arm64-v8a.apk",
            body=apk,
            headers={
                **self.owner_hdr,
                "Content-Type": "application/vnd.android.package-archive",
                "X-Expected-SHA256": "0" * 64,
            },
        )
        self.assertEqual(st_sha, 422)

    def test_rollback_and_delete(self):
        self._upload_and_publish(700, "0.7.0", tag=b"700")
        self._upload_and_publish(710, "0.7.1", tag=b"710")

        st, _, raw = _wsgi_call(self.public_app, "GET", "/v1/app/update", query="versionCode=601&abi=arm64-v8a")
        self.assertEqual(json.loads(raw)["latest"]["version_code"], 710)

        st_rb, _, raw_rb = _wsgi_call(self.app, "POST", "/owner/app/release/rollback", headers=self.owner_hdr)
        self.assertEqual(st_rb, 200, raw_rb)
        st2, _, raw2 = _wsgi_call(self.public_app, "GET", "/v1/app/update", query="versionCode=601&abi=arm64-v8a")
        self.assertEqual(st2, 200)
        self.assertEqual(json.loads(raw2)["latest"]["version_code"], 700)

        st_del, _, _ = _wsgi_call(self.app, "DELETE", "/owner/app/release", headers=self.owner_hdr)
        self.assertEqual(st_del, 200)
        st3, _, raw3 = _wsgi_call(self.public_app, "GET", "/v1/app/update", query="versionCode=601&abi=arm64-v8a")
        self.assertEqual(st3, 200)
        self.assertFalse(json.loads(raw3)["update_available"])

    def test_mandatory_via_min_supported(self):
        self._upload_and_publish(700, "0.7.0", min_sup=650)
        _, _, raw_old = _wsgi_call(self.public_app, "GET", "/v1/app/update", query="versionCode=601&abi=arm64-v8a")
        self.assertTrue(json.loads(raw_old)["latest"]["mandatory"])
        _, _, raw_ok = _wsgi_call(self.public_app, "GET", "/v1/app/update", query="versionCode=660&abi=arm64-v8a")
        self.assertFalse(json.loads(raw_ok)["latest"]["mandatory"])


if __name__ == "__main__":
    unittest.main()
