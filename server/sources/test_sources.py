"""Comprehensive tests for server/sources gateway, adapters, auth, and extension E2E."""
import hashlib
import io
import json
import os
import shutil
import subprocess
import tempfile
import threading
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from wsgiref.simple_server import WSGIRequestHandler, make_server

from adapters import TestSourceAdapter, UnconnectedPlaceholderAdapter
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


def wsgi_call(app, method, path, body=None, auth=None, content_type="application/json", headers=None):
    raw = b"" if body is None else (body if isinstance(body, bytes) else json.dumps(body).encode("utf-8"))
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
    if content_type is not None and body is not None:
        environ["CONTENT_TYPE"] = content_type
    if auth is not None:
        environ["HTTP_AUTHORIZATION"] = auth
    for k, v in (headers or {}).items():
        environ["HTTP_" + k.upper().replace("-", "_")] = v

    captured = {}

    def start_response(status, response_headers):
        captured["status"] = status
        captured["headers"] = response_headers

    chunks = app(environ, start_response)
    data = b"".join(chunks)
    if hasattr(chunks, "close"):
        chunks.close()
    ctype = dict((k.lower(), v) for k, v in captured["headers"]).get("content-type", "")
    parsed = json.loads(data.decode("utf-8")) if ("application/json" in ctype and data) else data
    return int(captured["status"].split()[0]), parsed, dict((k.lower(), v) for k, v in captured["headers"])


class GatewayBaseTest(unittest.TestCase):
    def setUp(self):
        self.clock = Clock()
        self.tmpdir = tempfile.mkdtemp(prefix="orpheus_sources_test_")
        self.store = AuthStore(
            owner_token_hash=hashlib.sha256(OWNER_TOKEN.encode("utf-8")).hexdigest(),
            state_path=Path(self.tmpdir) / "devices.json",
            clock=self.clock,
        )
        self.test_adapter = TestSourceAdapter(clock=self.clock)
        self.qobuz_placeholder = UnconnectedPlaceholderAdapter("qobuz_account", "Qobuz", "lossless")
        self.tidal_placeholder = UnconnectedPlaceholderAdapter("tidal_account", "Tidal", "lossless")
        self.app = create_app(
            auth_store=self.store,
            adapters=[self.test_adapter, self.qobuz_placeholder, self.tidal_placeholder],
            clock=self.clock,
        )

    def tearDown(self):
        shutil.rmtree(self.tmpdir, ignore_errors=True)

    def owner_auth(self, token=OWNER_TOKEN):
        return "Bearer " + token

    def pair_device(self, label="Pixel 8"):
        code, body, _ = wsgi_call(
            self.app, "POST", "/owner/devices/pair", {"label": label}, auth=self.owner_auth()
        )
        self.assertEqual(code, 200, body)
        c2, claimed, _ = wsgi_call(
            self.app, "POST", "/v1/pair/claim", {"pair_code": body["pair_code"], "device_name": label}
        )
        self.assertEqual(c2, 200, claimed)
        return claimed["device_id"], claimed["device_token"]


class OwnerAndPlaceholderTests(GatewayBaseTest):
    def test_health_is_minimal_and_unauthenticated(self):
        code, body, _ = wsgi_call(self.app, "GET", "/health")
        self.assertEqual(code, 200)
        self.assertEqual(body["ok"], True)
        self.assertEqual(body["service"], "orpheus-sources")
        self.assertNotIn("devices", body)
        self.assertNotIn("sources", body)

    def test_owner_requires_owner_token_and_rejects_device_token(self):
        _, dev_tok = self.pair_device("Phone A")
        for path in ("/owner/status", "/owner/sources", "/owner/devices", "/owner/events"):
            code, _, _ = wsgi_call(self.app, "GET", path)
            self.assertEqual(code, 401)
            code2, _, _ = wsgi_call(self.app, "GET", path, auth="Bearer " + dev_tok)
            self.assertEqual(code2, 401)

    def test_device_endpoints_reject_owner_token(self):
        code, _, _ = wsgi_call(self.app, "GET", "/v1/status", auth=self.owner_auth())
        self.assertEqual(code, 401)

    def test_unconnected_placeholders_report_not_connected(self):
        code, body, _ = wsgi_call(self.app, "GET", "/owner/sources", auth=self.owner_auth())
        self.assertEqual(code, 200)
        by_id = {s["id"]: s for s in body["sources"]}
        for pid in ("qobuz_account", "tidal_account"):
            self.assertEqual(by_id[pid]["state"], "not_connected")
            self.assertEqual(by_id[pid]["state_label"], "Аккаунт не подключён")
            self.assertEqual(by_id[pid]["capabilities"], [])
        c_chk, chk_body, _ = wsgi_call(
            self.app, "POST", "/owner/sources/qobuz_account/check", {}, auth=self.owner_auth()
        )
        self.assertEqual(c_chk, 200)
        self.assertEqual(chk_body["check"]["ok"], False)
        self.assertEqual(chk_body["check"]["error_code"], "not_connected")

    def test_connect_cancel_keeps_prior_working_binding(self):
        # TestSourceAdapter starts connected as test***@orpheus.local
        code, start_body, _ = wsgi_call(
            self.app, "POST", "/owner/sources/test_source/connect/start", {}, auth=self.owner_auth()
        )
        self.assertEqual(code, 200)
        op_id = start_body["operation"]["op_id"]

        code_cancel, cancel_body, _ = wsgi_call(
            self.app, "POST", "/owner/sources/test_source/connect/cancel", {"op_id": op_id}, auth=self.owner_auth()
        )
        self.assertEqual(code_cancel, 200)
        self.assertEqual(cancel_body["source"]["state"], "connected")
        self.assertIsNotNone(cancel_body["source"]["account_mask"])

        # Disconnect then reconnect via start + complete
        c_disc, disc_body, _ = wsgi_call(
            self.app, "POST", "/owner/sources/test_source/disconnect", {}, auth=self.owner_auth()
        )
        self.assertEqual(c_disc, 200)
        self.assertEqual(disc_body["source"]["state"], "not_connected")
        self.assertEqual(disc_body["source"]["state_label"], "Аккаунт не подключён")

        _, s2, _ = wsgi_call(
            self.app, "POST", "/owner/sources/test_source/connect/start", {}, auth=self.owner_auth()
        )
        c_comp, comp_body, _ = wsgi_call(
            self.app,
            "POST",
            "/owner/sources/test_source/connect/complete",
            {"op_id": s2["operation"]["op_id"], "account_label": "owner@test.local"},
            auth=self.owner_auth(),
        )
        self.assertEqual(c_comp, 200)
        self.assertEqual(comp_body["source"]["state"], "connected")


class DevicePairingAndSecurityTests(GatewayBaseTest):
    def test_one_time_pair_code_cannot_be_reused_and_revocation_blocks_access(self):
        c1, pbody, _ = wsgi_call(
            self.app, "POST", "/owner/devices/pair", {"label": "Phone 1"}, auth=self.owner_auth()
        )
        self.assertEqual(c1, 200)
        pair_code = pbody["pair_code"]

        c2, claimed, _ = wsgi_call(
            self.app, "POST", "/v1/pair/claim", {"pair_code": pair_code, "device_name": "Phone 1"}
        )
        self.assertEqual(c2, 200)
        dev_id = claimed["device_id"]
        dev_tok = claimed["device_token"]

        # Reuse fails
        c3, _, _ = wsgi_call(
            self.app, "POST", "/v1/pair/claim", {"pair_code": pair_code, "device_name": "Attacker"}
        )
        self.assertEqual(c3, 401)

        # Device resolves track and gets grant
        c4, res_body, _ = wsgi_call(
            self.app,
            "POST",
            "/v1/resolve",
            {
                "catalogId": "test:track-1",
                "isrc": "USTEST0000001",
                "title": "Orpheus Signal",
                "artist": "Test Artist",
                "version": "",
                "durationMs": 180000,
                "quality": "hi-res",
            },
            auth="Bearer " + dev_tok,
        )
        self.assertEqual(c4, 200, res_body)
        grant_url = res_body["grant_url"]

        # Revoke device
        c5, rev_body, _ = wsgi_call(
            self.app, "POST", f"/owner/devices/{dev_id}/revoke", {}, auth=self.owner_auth()
        )
        self.assertEqual(c5, 200)
        self.assertEqual(rev_body["device"]["revoked"], True)

        # Revoked device cannot resolve, check status, or fetch previously issued grant (403 device_revoked)
        c_st, b_st, _ = wsgi_call(self.app, "GET", "/v1/status", auth="Bearer " + dev_tok)
        self.assertEqual(c_st, 403)
        self.assertEqual(b_st["error"], "device_revoked")
        c_res, b_res, _ = wsgi_call(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "test:track-1", "title": "Orpheus Signal", "artist": "Test Artist", "durationMs": 180000, "quality": "hi-res"},
            auth="Bearer " + dev_tok,
        )
        self.assertEqual(c_res, 403)
        self.assertEqual(b_res["error"], "device_revoked")
        c_gr, b_gr, _ = wsgi_call(self.app, "GET", grant_url, auth="Bearer " + dev_tok)
        self.assertEqual(c_gr, 403)
        self.assertEqual(b_gr["error"], "device_revoked")

    def test_grant_is_scoped_to_issuing_device_and_expires(self):
        _, tok_a = self.pair_device("Device A")
        _, tok_b = self.pair_device("Device B")

        c, body, _ = wsgi_call(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "test:track-1", "title": "Orpheus Signal", "artist": "Test Artist", "durationMs": 180000, "quality": "hi-res"},
            auth="Bearer " + tok_a,
        )
        self.assertEqual(c, 200)
        grant_url = body["grant_url"]

        # Device B cannot use Device A's grant
        c_b, _, _ = wsgi_call(self.app, "GET", grant_url, auth="Bearer " + tok_b)
        self.assertEqual(c_b, 403)

        # Device A can fetch synthetic FLAC bytes before expiry
        c_a, flac_bytes, _ = wsgi_call(self.app, "GET", grant_url, auth="Bearer " + tok_a)
        self.assertEqual(c_a, 200)
        self.assertTrue(flac_bytes.startswith(b"fLaC"))

        # After expiry, grant is rejected
        self.clock.advance(body["expires_in"] + 5)
        c_exp, _, _ = wsgi_call(self.app, "GET", grant_url, auth="Bearer " + tok_a)
        self.assertEqual(c_exp, 410)

    def test_refuses_arbitrary_url_fields_and_never_leaks_provider_secrets(self):
        _, dev_tok = self.pair_device("Phone")
        c, body, _ = wsgi_call(
            self.app,
            "POST",
            "/v1/resolve",
            {
                "catalogId": "test:track-1",
                "title": "Orpheus Signal",
                "artist": "Test Artist",
                "durationMs": 180000,
                "quality": "hi-res",
                "url": "https://evil.example/steal",
            },
            auth="Bearer " + dev_tok,
        )
        self.assertEqual(c, 400)
        self.assertEqual(body["error"], "arbitrary_url_rejected")

        # Successful response must never include cookies or provider secrets
        c2, ok_body, hdrs = wsgi_call(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "test:track-1", "title": "Orpheus Signal", "artist": "Test Artist", "durationMs": 180000, "quality": "hi-res"},
            auth="Bearer " + dev_tok,
        )
        self.assertEqual(c2, 200)
        self.assertNotIn("set-cookie", hdrs)
        self.assertNotIn("cookies", ok_body)
        self.assertNotIn("provider_token", ok_body)


class FailureInjectionAndSingleFlightTests(GatewayBaseTest):
    def test_single_flight_coalesced_refresh_on_expired_session(self):
        _, dev_tok = self.pair_device("Concurrent Phone")
        self.test_adapter.set_session_expired(True)

        def do_resolve():
            return wsgi_call(
                self.app,
                "POST",
                "/v1/resolve",
                {"catalogId": "test:track-1", "title": "Orpheus Signal", "artist": "Test Artist", "durationMs": 180000, "quality": "hi-res"},
                auth="Bearer " + dev_tok,
            )

        with ThreadPoolExecutor(max_workers=5) as pool:
            results = [f.result(5) for f in [pool.submit(do_resolve) for _ in range(5)]]

        for code, body, _ in results:
            self.assertEqual(code, 200, body)
        self.assertEqual(self.test_adapter.refresh_count, 1, "Concurrent expired sessions must coalesce into ONE refresh")

    def test_failure_injections_and_version_matching(self):
        _, dev_tok = self.pair_device("Test Phone")
        req = {"catalogId": "test:track-1", "title": "Orpheus Signal", "artist": "Test Artist", "durationMs": 180000, "quality": "hi-res"}

        # 401
        self.test_adapter.inject_failure("401", count=1)
        c, b, _ = wsgi_call(self.app, "POST", "/v1/resolve", req, auth="Bearer " + dev_tok)
        self.assertEqual(c, 401)
        self.assertEqual(b["error"], "unauthorized")

        # 403
        self.test_adapter.inject_failure("403", count=1)
        c, b, _ = wsgi_call(self.app, "POST", "/v1/resolve", req, auth="Bearer " + dev_tok)
        self.assertEqual(c, 403)
        self.assertEqual(b["error"], "forbidden")

        # 429 + Retry-After
        self.test_adapter.inject_failure("429", count=1, retry_after=37)
        c, b, hdrs = wsgi_call(self.app, "POST", "/v1/resolve", req, auth="Bearer " + dev_tok)
        self.assertEqual(c, 429)
        self.assertEqual(b["error"], "rate_limited")
        self.assertEqual(hdrs.get("retry-after"), "37")

        # download_forbidden
        c, b, _ = wsgi_call(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "test:track-3-forbidden", "title": "Orpheus Restricted", "artist": "Test Artist", "durationMs": 165000, "quality": "hi-res"},
            auth="Bearer " + dev_tok,
        )
        self.assertEqual(c, 403)
        self.assertEqual(b["error"], "download_forbidden")

        # version_mismatch
        c, b, _ = wsgi_call(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "test:track-1", "title": "Orpheus Signal", "artist": "Test Artist", "version": "Live", "durationMs": 180000, "quality": "hi-res"},
            auth="Bearer " + dev_tok,
        )
        self.assertEqual(c, 422)
        self.assertEqual(b["error"], "version_mismatch")

        # AAC-only track asked for hi-res FLAC -> quality_unavailable
        c, b, _ = wsgi_call(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "test:track-2-aac", "title": "Orpheus Lossy Only", "artist": "Test Artist", "durationMs": 150000, "quality": "hi-res"},
            auth="Bearer " + dev_tok,
        )
        self.assertEqual(c, 422)
        self.assertEqual(b["error"], "quality_unavailable")

        # timeout
        self.test_adapter.inject_failure("timeout", count=1)
        c, b, _ = wsgi_call(self.app, "POST", "/v1/resolve", req, auth="Bearer " + dev_tok)
        self.assertEqual(c, 504)
        self.assertEqual(b["error"], "upstream_timeout")

    def test_sanitized_owner_status_and_events_contain_no_titles_urls_or_secrets(self):
        _, dev_tok = self.pair_device("Audit Phone")
        secret_title = "SuperSecretPrivateTrackTitleXYZ"
        wsgi_call(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "test:track-99", "title": secret_title, "artist": "PrivateArtistABC", "durationMs": 180000, "quality": "hi-res"},
            auth="Bearer " + dev_tok,
        )
        self.test_adapter.inject_failure("429", count=1, retry_after=15)
        wsgi_call(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "test:track-1", "title": secret_title, "artist": "Test Artist", "durationMs": 180000, "quality": "hi-res"},
            auth="Bearer " + dev_tok,
        )

        c1, st, _ = wsgi_call(self.app, "GET", "/owner/status", auth=self.owner_auth())
        self.assertEqual(c1, 200)
        self.assertIn("version", st)
        self.assertIn("uptime_s", st)
        self.assertEqual(st["device_count"], 1)
        self.assertGreaterEqual(st["errors_1h"].get("rate_limited", 0), 1)

        c2, ev, _ = wsgi_call(self.app, "GET", "/owner/events", auth=self.owner_auth())
        self.assertEqual(c2, 200)
        self.assertTrue(len(ev["events"]) >= 2)
        dumped = json.dumps(st) + json.dumps(ev)
        self.assertNotIn(secret_title, dumped)
        self.assertNotIn("PrivateArtistABC", dumped)
        self.assertNotIn(dev_tok, dumped)
        self.assertNotIn(OWNER_TOKEN, dumped)
        for item in ev["events"]:
            self.assertTrue(item.get("id"))

    def test_per_device_rate_and_concurrency_caps(self):
        self.store.download_quotas_enabled = True
        _, dev_tok = self.pair_device("Rate Phone")
        # Concurrency cap (max 2 concurrent)
        started = threading.Event()
        release = threading.Event()
        self.test_adapter.set_slow_gate(started, release)
        req = {"catalogId": "test:track-1", "title": "Orpheus Signal", "artist": "Test Artist", "durationMs": 180000, "quality": "hi-res"}

        with ThreadPoolExecutor(max_workers=4) as pool:
            f1 = pool.submit(wsgi_call, self.app, "POST", "/v1/resolve", req, "Bearer " + dev_tok)
            f2 = pool.submit(wsgi_call, self.app, "POST", "/v1/resolve", req, "Bearer " + dev_tok)
            self.assertTrue(started.wait(2))
            # Wait briefly until both slots are entered
            deadline = time.monotonic() + 2.0
            while time.monotonic() < deadline and self.store.active_requests_for_test() < 2:
                time.sleep(0.01)
            c3, b3, _ = wsgi_call(self.app, "POST", "/v1/resolve", req, auth="Bearer " + dev_tok)
            release.set()
            self.assertEqual(c3, 429)
            self.assertEqual(b3["error"], "rate_limited")
            self.assertEqual(b3.get("reason"), "device_concurrency_limit")
            self.assertEqual(f1.result(5)[0], 200)
            self.assertEqual(f2.result(5)[0], 200)

        # Sliding 30 req/min rate limit per device (2 already consumed above)
        _, tok2 = self.pair_device("Burst Phone")
        for _ in range(30):
            c_ok, _, _ = wsgi_call(self.app, "POST", "/v1/resolve", req, auth="Bearer " + tok2)
            self.assertEqual(c_ok, 200)
        c_lim, b_lim, h_lim = wsgi_call(self.app, "POST", "/v1/resolve", req, auth="Bearer " + tok2)
        self.assertEqual(c_lim, 429)
        self.assertEqual(b_lim["error"], "rate_limited")
        self.assertEqual(b_lim.get("reason"), "device_rate_limit")
        self.assertTrue(int(h_lim.get("retry-after", "0")) > 0)

        # After 61 seconds, rate limit resets
        self.clock.advance(61)
        c_after, _, _ = wsgi_call(self.app, "POST", "/v1/resolve", req, auth="Bearer " + tok2)
        self.assertEqual(c_after, 200)


class _QuietHandler(WSGIRequestHandler):
    def log_message(self, format, *args):
        pass


class ExtensionEndToEndHttpTests(GatewayBaseTest):
    def test_main_js_resolves_against_live_local_server_sources_and_handles_errors(self):
        _, dev_tok = self.pair_device("E2E Node Device")
        server = make_server("127.0.0.1", 0, self.app, handler_class=_QuietHandler)
        port = server.server_port
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            base_url = f"http://127.0.0.1:{port}"
            main_js = Path(__file__).resolve().parents[2] / "our-extensions" / "lossless" / "main.js"
            script = r"""
const assert = require('assert');
const { execFileSync } = require('child_process');
const path = require('path');

const baseUrl = process.env.GW_URL;
const token = process.env.GW_TOKEN;
const mode = process.env.TEST_MODE;

function curlReq(spec) {
  const method = (spec.method || 'GET').toUpperCase();
  const url = spec.url;
  if (!url.startsWith(baseUrl)) {
    return { status: 404, ok: false, body: '{}', headers: {}, json: () => ({}) };
  }
  const args = ['-s', '-i', '-m', '5', '-X', method];
  for (const [k, v] of Object.entries(spec.headers || {})) {
    args.push('-H', k + ': ' + v);
  }
  if (method === 'POST' && spec.body !== undefined) {
    args.push('-H', 'Content-Type: application/json');
    args.push('--data-binary', JSON.stringify(spec.body));
  }
  args.push(url);
  const raw = execFileSync('curl', args, { encoding: 'utf8' });
  const split = raw.indexOf('\r\n\r\n') >= 0 ? '\r\n\r\n' : '\n\n';
  const idx = raw.indexOf(split);
  const head = raw.slice(0, idx);
  const body = raw.slice(idx + split.length);
  const status = parseInt((head.split(/\r?\n/)[0].match(/\s(\d{3})\b/) || [])[1] || '0', 10);
  const headers = {};
  for (const line of head.split(/\r?\n/).slice(1)) {
    const p = line.indexOf(':');
    if (p > 0) headers[line.slice(0, p).trim().toLowerCase()] = line.slice(p + 1).trim();
  }
  return { status, ok: status >= 200 && status < 300, body, headers, json: () => { try { return JSON.parse(body); } catch { return null; } } };
}

const hooks = {};
const events = {};
const notifications = [];
global.myspoti = {
  apiVersion: 1,
  extension: { id: 'dev.mark.lossless', name: 'Lossless sources', version: '4.4.0' },
  features: ['audio.manifest', 'audio.expires', 'audio.quality', 'audio.source', 'audio.ahead', 'http.all', 'status', 'results', 'util.sleep'],
  provide(n, f) { hooks[n] = f; },
  on(n, f) { events[n] = f; },
  log() {},
  notify(m) { notifications.push(m); },
  settings: {
    get: (k) => ({ strict_artist: true, skip_when_no_flac: false, gateway_url: baseUrl, gateway_token: token })[k],
  },
  storage: { get: () => null, set() {}, remove() {} },
  http: {
    get: (u, o) => curlReq({ method: 'GET', url: u, headers: o && o.headers }),
    post: (u, b, o) => curlReq({ method: 'POST', url: u, body: b, headers: o && o.headers }),
    all: (specs) => specs.map((s) => curlReq(s)),
  },
  util: { sleep() {}, base64Encode: (s) => Buffer.from(s).toString('base64'), base64Decode: (s) => Buffer.from(s, 'base64').toString('utf8') },
};

require(process.env.MAIN_JS);

if (mode === 'ok') {
  events['setting']({ key: 'check' });
  assert(notifications[0].includes('Сервер Orpheus: работает (FLAC-источников: 1)'), 'Check failed: ' + notifications[0]);
  const dl = hooks['download-source']({
    id: 'test:track-1', title: 'Orpheus Signal', artist: 'Test Artist', durationMs: 180000, isrc: 'USTEST0000001', quality: 'hi-res',
  });
  assert.strictEqual(dl.files[0].format, 'flac');
  assert.strictEqual(dl.files[0].bitDepth, 24);
  assert.strictEqual(dl.files[0].sampleRate, 96000);
  assert(dl.files[0].url.startsWith(baseUrl + '/v1/grants/'));
  // Fetch the synthetic grant via curl using returned headers to verify end-to-end grant authorization
  const grantResp = curlReq({ method: 'GET', url: dl.files[0].url, headers: dl.files[0].headers });
  assert.strictEqual(grantResp.status, 200);
  assert(grantResp.body.startsWith('fLaC'));
} else if (mode === 'rate_limited') {
  const dl = hooks['download-source']({
    id: 'test:track-1', title: 'Orpheus Signal', artist: 'Test Artist', durationMs: 180000, quality: 'hi-res',
  });
  assert.strictEqual(dl.outcome, 'rate-limited');
  assert(dl.retryAfterMs >= 25000);
} else if (mode === 'revoked') {
  const dl = hooks['download-source']({
    id: 'test:track-1', title: 'Orpheus Signal', artist: 'Test Artist', durationMs: 180000, quality: 'hi-res',
  });
  assert.strictEqual(dl.outcome, 'sign-in');
} else if (mode === 'forbidden_403') {
  const dl = hooks['download-source']({
    id: 'test:track-1', title: 'Orpheus Signal', artist: 'Test Artist', durationMs: 180000, quality: 'hi-res',
  });
  // Generic 403 ("forbidden", not explicit device_revoked) must surface as server-down, never false device_revoked!
  assert.strictEqual(dl.outcome, 'server-down');
  const au = hooks['audio-source']({
    id: 'test:track-1', title: 'Orpheus Signal', artist: 'Test Artist', durationMs: 180000, ahead: false,
  });
  assert.strictEqual(au, null);
} else if (mode === 'version_mismatch') {
  const dl = hooks['download-source']({
    id: 'test:track-1', title: 'Orpheus Signal (Live)', artist: 'Test Artist', durationMs: 180000, quality: 'hi-res',
  });
  assert(!dl.files || !dl.files.some((f) => f.format === 'flac'));
} else if (mode === 'download_forbidden') {
  const dl = hooks['download-source']({
    id: 'test:track-3-forbidden', title: 'Orpheus Restricted', artist: 'Test Artist', durationMs: 165000, quality: 'hi-res',
  });
  assert(!dl.files || !dl.files.some((f) => f.format === 'flac'));
} else if (mode === 'timeout') {
  const dl = hooks['download-source']({
    id: 'test:track-1', title: 'Orpheus Signal', artist: 'Test Artist', durationMs: 180000, quality: 'hi-res',
  });
  assert(dl.outcome === 'server-down' || dl.outcome === 'network', 'Unexpected timeout outcome: ' + dl.outcome);
}
console.log('E2E_OK_' + mode);
"""
            env = dict(os.environ, GW_URL=base_url, GW_TOKEN=dev_tok, MAIN_JS=str(main_js), TEST_MODE="ok")
            out = subprocess.check_output(["node", "-e", script], env=env, text=True)
            self.assertIn("E2E_OK_ok", out)

            out_vm = subprocess.check_output(["node", "-e", script], env=dict(env, TEST_MODE="version_mismatch"), text=True)
            self.assertIn("E2E_OK_version_mismatch", out_vm)

            out_df = subprocess.check_output(["node", "-e", script], env=dict(env, TEST_MODE="download_forbidden"), text=True)
            self.assertIn("E2E_OK_download_forbidden", out_df)

            self.test_adapter.inject_failure("403", count=1)
            out_403 = subprocess.check_output(["node", "-e", script], env=dict(env, TEST_MODE="forbidden_403"), text=True)
            self.assertIn("E2E_OK_forbidden_403", out_403)

            self.test_adapter.inject_failure("timeout", count=1)
            out_to = subprocess.check_output(["node", "-e", script], env=dict(env, TEST_MODE="timeout"), text=True)
            self.assertIn("E2E_OK_timeout", out_to)

            self.test_adapter.inject_failure("429", count=1, retry_after=25)
            out_rl = subprocess.check_output(["node", "-e", script], env=dict(env, TEST_MODE="rate_limited"), text=True)
            self.assertIn("E2E_OK_rate_limited", out_rl)

            # Revoke device and verify extension receives sign-in outcome
            dev_id = list(self.store.list_devices())[0]["device_id"]
            wsgi_call(self.app, "POST", f"/owner/devices/{dev_id}/revoke", {}, auth=self.owner_auth())
            out_rev = subprocess.check_output(["node", "-e", script], env=dict(env, TEST_MODE="revoked"), text=True)
            self.assertIn("E2E_OK_revoked", out_rev)
        finally:
            server.shutdown()
            server.server_close()


class SecurityValidationAndPersistenceTests(GatewayBaseTest):
    def test_negative_content_length_and_non_finite_duration_return_400(self):
        _, dev_tok = self.pair_device("Validation Phone")
        # Negative CONTENT_LENGTH must return 400 without calling read(-1)
        out = []
        status_box = []
        self.app(
            {
                "REQUEST_METHOD": "POST",
                "PATH_INFO": "/v1/resolve",
                "CONTENT_TYPE": "application/json",
                "CONTENT_LENGTH": "-5",
                "HTTP_AUTHORIZATION": "Bearer " + dev_tok,
                "wsgi.input": io.BytesIO(b"{}"),
            },
            lambda s, h: status_box.append(int(s.split(" ", 1)[0])),
        )
        self.assertEqual(status_box[0], 400)

        # NaN durationMs must return 400 cleanly
        bad_payload = b'{"catalogId":"test:track-1","title":"Orpheus Signal","durationMs":NaN}'
        status_nan = []
        resp_nan = self.app(
            {
                "REQUEST_METHOD": "POST",
                "PATH_INFO": "/v1/resolve",
                "CONTENT_TYPE": "application/json",
                "CONTENT_LENGTH": str(len(bad_payload)),
                "HTTP_AUTHORIZATION": "Bearer " + dev_tok,
                "wsgi.input": io.BytesIO(bad_payload),
            },
            lambda s, h: status_nan.append(int(s.split(" ", 1)[0])),
        )
        self.assertEqual(status_nan[0], 400)
        self.assertEqual(json.loads(b"".join(resp_nan).decode())["error"], "bad_request")

    def test_error_precedence_preserves_401_over_subsequent_404(self):
        class Stub404Adapter(TestSourceAdapter):
            def __init__(self, clock):
                super().__init__(clock=clock)
                self.id = "stub_404"
                self.configured = True

            def resolve(self, query):
                from adapters import ResolveOutcome
                return ResolveOutcome(ok=False, http_status=404, error_code="track_not_found", detail="not found", source_id=self.id)

        first = TestSourceAdapter(clock=self.clock)
        first.id = "first_401"
        first.inject_failure("401", count=1)
        second = Stub404Adapter(clock=self.clock)
        app = create_app(self.store, adapters=[first, second], clock=self.clock)

        _, dev_tok = self.pair_device("Precedence Phone")
        code, body, _ = wsgi_call(
            app,
            "POST",
            "/v1/resolve",
            {"catalogId": "test:track-1", "title": "Orpheus Signal", "artist": "Test Artist", "durationMs": 180000, "quality": "hi-res"},
            auth="Bearer " + dev_tok,
        )
        self.assertEqual(code, 401)
        self.assertEqual(body["error"], "unauthorized")

    def test_pair_code_persists_across_store_instances_for_manage_cli(self):
        cli_store = AuthStore(state_path=self.store.state_path, clock=self.clock)
        created = cli_store.create_pair_code("CLI Phone")
        # Separate running service store reading the same state_path
        daemon_store = AuthStore(owner_token_hash=self.store.owner_token_hash, state_path=self.store.state_path, clock=self.clock)
        claimed, err_code = daemon_store.claim_pair_code(created["pair_code"], "CLI Phone")
        self.assertIsNone(err_code)
        self.assertEqual(claimed["label"], "CLI Phone")
        self.assertTrue(claimed["device_token"])


if __name__ == "__main__":
    unittest.main()
