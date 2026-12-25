"""Tests for remote streaming sources: grant proxy, priority fan-out, negative cache."""
import hashlib
import io
import json
import shutil
import tempfile
import threading
import unittest
from pathlib import Path

import app as app_module
import upstream
from adapters import ResolveOutcome
from app import create_app
from auth import AuthStore

OWNER_TOKEN = "OwnerSecretToken_1234567890_ABCDEF"
TIME = 1_700_000_000.0


class Clock:
    def __init__(self, value=TIME):
        self.value = value
        self._lock = threading.Lock()

    def __call__(self):
        with self._lock:
            return self.value

    def advance(self, seconds):
        with self._lock:
            self.value += seconds
            return self.value


def wsgi_call(app, method, path, body=None, auth=None, headers=None):
    raw = b"" if body is None else json.dumps(body).encode("utf-8")
    environ = {
        "REQUEST_METHOD": method,
        "PATH_INFO": path,
        "SERVER_NAME": "127.0.0.1",
        "SERVER_PORT": "19188",
        "SERVER_PROTOCOL": "HTTP/1.1",
        "wsgi.version": (1, 0),
        "wsgi.url_scheme": "http",
        "wsgi.input": io.BytesIO(raw),
        "wsgi.errors": io.StringIO(),
        "wsgi.multithread": True,
        "wsgi.multiprocess": False,
        "wsgi.run_once": False,
        "CONTENT_LENGTH": str(len(raw)),
    }
    if body is not None:
        environ["CONTENT_TYPE"] = "application/json"
    if auth is not None:
        environ["HTTP_AUTHORIZATION"] = auth
    for key, value in (headers or {}).items():
        environ["HTTP_" + key.upper().replace("-", "_")] = value

    captured = {}

    def start_response(status, response_headers):
        captured["status"] = status
        captured["headers"] = response_headers

    chunks = app(environ, start_response)
    data = b"".join(chunks)
    if hasattr(chunks, "close"):
        chunks.close()
    header_map = {k.lower(): v for k, v in captured["headers"]}
    ctype = header_map.get("content-type", "")
    parsed = json.loads(data.decode("utf-8")) if ("application/json" in ctype and data) else data
    return int(captured["status"].split()[0]), parsed, header_map


class FakeUpstream:
    def __init__(self, status=200, data=b"FLACDATA", headers=None):
        self.status = status
        self._data = data
        self._pos = 0
        self.headers = {"Content-Length": str(len(data))} if status == 200 else {}
        self.headers.update(dict(headers or {}))
        self.closed = False

    def header(self, name, default=""):
        for key, value in self.headers.items():
            if key.lower() == name.lower():
                return value
        return default

    def read(self, size=65536):
        chunk = self._data[self._pos:self._pos + size]
        self._pos += len(chunk)
        return chunk

    def close(self):
        self.closed = True


class StreamingAdapter:
    def __init__(self, source_id="qobuz_account", label="Qobuz"):
        self.id = source_id
        self.label = label
        self.configured = True
        self.state = "connected"
        self.calls = 0
        self.trust_seen = []
        self.outcome = None
        self.media_url = "https://cdn-1.qobuz.com/track/1.flac?signature=abc"
        self.upstream_headers = {"User-Agent": "Orpheus/1.0"}
        self.host_suffixes = ("qobuz.com",)

    def status(self):
        return {"id": self.id, "label": self.label, "state": self.state,
                "state_label": self.state, "capabilities": ["flac"],
                "account_mask": "q***@mail", "can_connect": True}

    def resolve(self, query, trust_scope="owner_granted"):
        self.calls += 1
        self.trust_seen.append(trust_scope)
        if trust_scope != "owner_granted":
            return ResolveOutcome(ok=False, http_status=403, error_code="download_forbidden",
                                  source_id=self.id)
        if self.outcome is not None:
            result = self.outcome
            result.source_id = self.id
            return result
        return ResolveOutcome(
            ok=True, source_id=self.id, provider=self.label, fmt="flac",
            bit_depth=24, sample_rate=96000, duration_ms=180000, track_key="qobuz:1",
            content_type="audio/flac", media_url=self.media_url,
            upstream_host_suffixes=self.host_suffixes, upstream_headers=self.upstream_headers,
            upstream_expires_at=TIME + 3600, size=len(b"FLACDATA"), quality_id="cd",
        )

    def is_grant_authorized(self, track_key, media_sha256, trust_scope):
        return trust_scope == "owner_granted"


class StreamingBaseTest(unittest.TestCase):
    def setUp(self):
        self.clock = Clock()
        self.tmpdir = tempfile.mkdtemp(prefix="orpheus_stream_test_")
        self.store = AuthStore(
            owner_token_hash=hashlib.sha256(OWNER_TOKEN.encode("utf-8")).hexdigest(),
            state_path=Path(self.tmpdir) / "devices.json",
            clock=self.clock,
        )
        self.adapters = []
        self.open_calls = []
        self.fake_upstream = FakeUpstream()
        self._original_open = upstream.open_stream
        test_self = self

        def fake_open(url, suffixes, headers=None, range_header="", timeout=20.0, resolve=None,
                      max_redirects=3):
            test_self.open_calls.append({
                "url": url, "suffixes": tuple(suffixes), "headers": dict(headers or {}),
                "range": range_header, "timeout": timeout,
            })
            return test_self.fake_upstream

        upstream.open_stream = fake_open
        self.app = create_app(auth_store=self.store, adapters=self.adapters, clock=self.clock)

    def tearDown(self):
        upstream.open_stream = self._original_open
        shutil.rmtree(self.tmpdir, ignore_errors=True)

    def owner_auth(self):
        return "Bearer " + OWNER_TOKEN

    def pair_device(self, label="Pixel 8"):
        code, body, _ = wsgi_call(self.app, "POST", "/owner/devices/pair", {"label": label},
                                  auth=self.owner_auth())
        self.assertEqual(code, 200, body)
        c2, claimed, _ = wsgi_call(self.app, "POST", "/v1/pair/claim",
                                    {"pair_code": body["pair_code"], "device_name": label})
        self.assertEqual(c2, 200, claimed)
        return claimed["device_id"], claimed["device_token"]

    def resolve(self, token, body=None, quality="cd", **extra):
        payload = {"catalogId": "qobuz:1", "isrc": "USABC1234567", "title": "Song",
                   "artist": "Artist", "durationMs": 180000, "quality": quality}
        payload.update(extra)
        return wsgi_call(self.app, "POST", "/v1/resolve", payload, auth="Bearer " + token)

    def rebuild_app(self):
        self.app = create_app(auth_store=self.store, adapters=self.adapters, clock=self.clock)


class GrantProxyTests(StreamingBaseTest):
    def test_streaming_grant_proxies_bytes_and_never_exposes_upstream(self):
        self.adapters.append(StreamingAdapter())
        self.rebuild_app()
        _, token = self.pair_device()

        code, body, _ = self.resolve(token)
        self.assertEqual(code, 200, body)
        self.assertEqual(body["format"], "flac")
        self.assertEqual(body["bit_depth"], 24)
        self.assertEqual(body["quality"], "cd")
        self.assertIn("/v1/grants/", body["grant_url"])
        self.assertNotIn("qobuz.com", json.dumps(body))
        self.assertEqual(body["expires_in"], 900)

        code, data, headers = wsgi_call(self.app, "GET", body["grant_url"], auth="Bearer " + token)
        self.assertEqual(code, 200, data)
        self.assertEqual(data, b"FLACDATA")
        self.assertEqual(headers["content-type"], "audio/flac")
        self.assertEqual(self.open_calls[0]["url"], "https://cdn-1.qobuz.com/track/1.flac?signature=abc")
        self.assertEqual(self.open_calls[0]["suffixes"], ("qobuz.com",))
        self.assertNotIn("cookie", {k.lower() for k in self.open_calls[0]["headers"]})

    def test_range_is_forwarded_and_206_is_relayed(self):
        self.adapters.append(StreamingAdapter())
        self.rebuild_app()
        _, token = self.pair_device()
        _, body, _ = self.resolve(token)

        self.fake_upstream = FakeUpstream(status=206, data=b"RANGED", headers={
            "Content-Range": "bytes 100-105/5000", "Accept-Ranges": "bytes"})
        code, data, headers = wsgi_call(self.app, "GET", body["grant_url"], auth="Bearer " + token,
                                        headers={"Range": "bytes=100-105"})
        self.assertEqual(code, 206, data)
        self.assertEqual(data, b"RANGED")
        self.assertEqual(headers["content-range"], "bytes 100-105/5000")
        self.assertEqual(self.open_calls[0]["range"], "bytes=100-105")

    def test_invalid_range_header_is_not_forwarded(self):
        self.adapters.append(StreamingAdapter())
        self.rebuild_app()
        _, token = self.pair_device()
        _, body, _ = self.resolve(token)
        wsgi_call(self.app, "GET", body["grant_url"], auth="Bearer " + token,
                  headers={"Range": "bytes=0-1,4-5"})
        self.assertEqual(self.open_calls[0]["range"], "")

    def test_upstream_error_maps_to_gateway_error(self):
        self.adapters.append(StreamingAdapter())
        self.rebuild_app()
        _, token = self.pair_device()
        _, body, _ = self.resolve(token)

        def failing_open(*args, **kwargs):
            raise upstream.UpstreamError("upstream_timeout")

        upstream.open_stream = failing_open
        code, payload, _ = wsgi_call(self.app, "GET", body["grant_url"], auth="Bearer " + token)
        self.assertEqual(code, 504, payload)
        self.assertEqual(payload["error"], "upstream_timeout")

    def test_expired_upstream_link_is_not_proxied(self):
        adapter = StreamingAdapter()
        self.adapters.append(adapter)
        self.rebuild_app()
        _, token = self.pair_device()
        _, body, _ = self.resolve(token)
        self.clock.advance(7200)
        code, payload, _ = wsgi_call(self.app, "GET", body["grant_url"], auth="Bearer " + token)
        self.assertEqual(code, 410, payload)
        self.assertEqual(self.open_calls, [])

    def test_other_device_cannot_use_the_grant(self):
        self.adapters.append(StreamingAdapter())
        self.rebuild_app()
        _, token = self.pair_device("First")
        _, other = self.pair_device("Second")
        _, body, _ = self.resolve(token)
        code, payload, _ = wsgi_call(self.app, "GET", body["grant_url"], auth="Bearer " + other)
        self.assertEqual(code, 403, payload)


class PriorityTests(StreamingBaseTest):
    def test_first_priority_winning_source_is_used(self):
        first = StreamingAdapter("qobuz_account", "Qobuz")
        second = StreamingAdapter("tidal_account", "TIDAL")
        first.media_url = "https://cdn.qobuz.com/a.flac"
        second.media_url = "https://cdn.tidal.com/b.flac"
        second.host_suffixes = ("tidal.com",)
        self.adapters.extend([first, second])
        self.rebuild_app()
        _, token = self.pair_device()

        code, body, _ = self.resolve(token)
        self.assertEqual(code, 200, body)
        self.assertEqual(body["source_id"], "qobuz_account")
        self.assertEqual(first.calls, 1)
        self.assertEqual(second.calls, 1)

    def test_second_source_is_used_when_first_misses(self):
        first = StreamingAdapter("qobuz_account", "Qobuz")
        second = StreamingAdapter("tidal_account", "TIDAL")
        first.outcome = ResolveOutcome(ok=False, http_status=404, error_code="not_found")
        second.media_url = "https://cdn.tidal.com/b.flac"
        second.host_suffixes = ("tidal.com",)
        self.adapters.extend([first, second])
        self.rebuild_app()
        _, token = self.pair_device()

        code, body, _ = self.resolve(token)
        self.assertEqual(code, 200, body)
        self.assertEqual(body["source_id"], "tidal_account")

    def test_single_source_does_not_spawn_fan_out(self):
        adapter = StreamingAdapter()
        self.adapters.append(adapter)
        self.rebuild_app()
        _, token = self.pair_device()
        code, _, _ = self.resolve(token)
        self.assertEqual(code, 200)
        self.assertEqual(adapter.calls, 1)

    def test_not_found_is_cached_per_source_and_expires(self):
        adapter = StreamingAdapter()
        adapter.outcome = ResolveOutcome(ok=False, http_status=404, error_code="not_found")
        self.adapters.append(adapter)
        self.rebuild_app()
        _, token = self.pair_device()

        self.assertEqual(self.resolve(token)[0], 404)
        self.assertEqual(self.resolve(token)[0], 404)
        self.assertEqual(adapter.calls, 1)
        self.clock.advance(700)
        self.assertEqual(self.resolve(token)[0], 404)
        self.assertEqual(adapter.calls, 2)

    def test_public_device_is_denied_by_the_adapter(self):
        self.adapters.append(StreamingAdapter())
        self.rebuild_app()
        token = _auto_register(self.app, "install-stream-01")
        self.assertIsNotNone(token)
        code, payload, _ = self.resolve(token)
        self.assertEqual(code, 403, payload)
        self.assertEqual(payload["error"], "download_forbidden")
        self.assertEqual(self.adapters[0].trust_seen, ["public"])

    def test_low_quality_never_reaches_the_server_sources(self):
        adapter = StreamingAdapter()
        self.adapters.append(adapter)
        self.rebuild_app()
        _, token = self.pair_device()
        code, payload, _ = self.resolve(token, quality="small")
        self.assertEqual(code, 422, payload)
        self.assertEqual(payload["error"], "quality_unavailable")
        self.assertEqual(adapter.calls, 0)


def _keypair():
    from test_auto_install import generate_keypair
    return generate_keypair()


def _auto_register(app, installation_id):
    """Minimal auto-registration through the real endpoints."""
    from test_auto_install import build_install_sign_payload, generate_keypair, sign_p256_sha256
    priv, pem = generate_keypair()
    code, challenge, _ = wsgi_call(app, "POST", "/v1/install/challenge")
    if code != 200:
        return None
    signature = sign_p256_sha256(
        priv, build_install_sign_payload("register", challenge["challenge_id"], challenge["nonce"],
                                         installation_id, ""))
    code, registered, _ = wsgi_call(app, "POST", "/v1/install/register", {
        "installation_id": installation_id,
        "public_key_pem": pem,
        "challenge_id": challenge["challenge_id"],
        "signature": signature,
    })
    if code != 200:
        return None
    return registered.get("access_token")


if __name__ == "__main__":
    unittest.main()
