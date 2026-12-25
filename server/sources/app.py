"""Orpheus Server Source Gateway. Isolated from Hermes and orpheus-dj."""
from __future__ import annotations

import hashlib
import inspect
import ipaddress
import json
import math
import os
import re
import secrets
import threading
import time
from collections import Counter, OrderedDict, deque
from concurrent.futures import ThreadPoolExecutor, wait
from http import HTTPStatus
from pathlib import Path
from urllib.parse import parse_qs

import upstream
from adapters import ResolveOutcome, TestSourceAdapter, UnconnectedPlaceholderAdapter
from app_updates import AppUpdateError, AppUpdateStore, FileRangeStream
from auth import AuthStore

VERSION = "0.5.0"
RESOLVE_TOTAL_BUDGET_S = 3.5
MAX_BODY = 16384
MAX_PUBLISH_BODY = 65536
CONFIG = Path("/etc/orpheus-sources")
STATE_DIR = Path(os.environ.get("ORPHEUS_SOURCES_STATE_DIR", "/var/lib/orpheus-sources"))
RELEASES_DIR = Path(os.environ.get("ORPHEUS_RELEASES_DIR", str(STATE_DIR / "releases")))
FORBIDDEN_URL_KEYS = {"url", "target_url", "fetch_url", "media_url", "download_url", "stream_url"}
VALID_QUALITIES = {"hi-res", "cd", "small", "flac", "lossy", "aac320"}
_RANGE_RE = re.compile(r"^bytes=(\d{0,18})-(\d{0,18})$")
_LOOPBACK_ADDRS = frozenset({"127.0.0.1", "::1"})
_MAX_TELEMETRY_HISTORY = 10000
_FILE_HASH_CACHE_MAX = 512

# Unified error codes for events & outage telemetry
_UNIFIED_ERROR_MAP = {
    "not_found": "not_found",
    "track_not_found": "not_found",
    "grant_not_found": "not_found",
    "device_not_found": "not_found",
    "source_not_found": "not_found",
    "version_mismatch": "version_mismatch",
    "isrc_mismatch": "version_mismatch",
    "download_forbidden": "download_forbidden",
    "forbidden": "download_forbidden",
    "grant_device_mismatch": "download_forbidden",
    "session_expired": "session_expired",
    "unauthorized": "session_expired",
    "device_revoked": "device_revoked",
    "rate_limited": "rate_limited",
    "device_rate_limit": "rate_limited",
    "device_concurrency_limit": "rate_limited",
    "ip_rate_limit": "rate_limited",
    "ip_challenge_rate_limit": "rate_limited",
    "ip_register_rate_limit": "rate_limited",
    "ip_refresh_rate_limit": "rate_limited",
    "source_rate_limit": "rate_limited",
    "source_concurrency_limit": "rate_limited",
    "global_rate_limit": "rate_limited",
    "global_concurrency_limit": "rate_limited",
    "device_volume_limit": "rate_limited",
    "ip_volume_limit": "rate_limited",
    "source_volume_limit": "rate_limited",
    "global_volume_limit": "rate_limited",
    "pair_rate_limit": "rate_limited",
    "busy": "rate_limited",
    "network_error": "network_error",
    "upstream_timeout": "network_error",
    "service_unavailable": "service_unavailable",
    "upstream_unavailable": "service_unavailable",
    "not_connected": "service_unavailable",
    "catalog_unavailable": "service_unavailable",
    "catalog_invalid": "service_unavailable",
    "auto_register_disabled": "service_unavailable",
    "source_disabled": "service_unavailable",
    "no_download_source": "service_unavailable",
}

_OUTAGE_CODES = {"rate_limited", "network_error", "service_unavailable"}


def _normalize_error_code(code: str) -> str:
    if not code:
        return ""
    return _UNIFIED_ERROR_MAP.get(code, code)


def _truthy_env(name: str) -> bool:
    return (os.environ.get(name) or "").strip().lower() in ("1", "true", "yes", "on")


def _validate_ip(candidate: str) -> str | None:
    text = (candidate or "").strip()
    if not text or len(text) > 64:
        return None
    try:
        return ipaddress.ip_address(text).compressed
    except ValueError:
        return None


def _extract_client_ip(env: dict, trust_proxy_header: bool) -> str:
    remote_raw = (env.get("REMOTE_ADDR") or "").strip()
    remote_ip = _validate_ip(remote_raw)
    if trust_proxy_header and remote_ip in _LOOPBACK_ADDRS:
        xff = (env.get("HTTP_X_FORWARDED_FOR") or "").strip()
        if xff:
            # Rightmost hop is appended by the trusted loopback reverse proxy.
            rightmost = xff.split(",")[-1].strip()
            parsed = _validate_ip(rightmost)
            if parsed is not None:
                return parsed
        real_ip = _validate_ip(env.get("HTTP_X_REAL_IP") or "")
        if real_ip is not None:
            return real_ip
    if remote_ip is not None:
        return remote_ip
    if remote_raw and len(remote_raw) <= 64:
        return remote_raw
    return "unknown"


def _parse_byte_range(range_header: str, total_size: int) -> tuple[int, int] | None:
    """Parse a single HTTP byte range header. Returns (start, end) inclusive, or None if unsatisfiable."""
    if total_size <= 0:
        return None
    m = _RANGE_RE.fullmatch(range_header.strip())
    if not m:
        return None
    start_s, end_s = m.group(1), m.group(2)
    if not start_s and not end_s:
        return None
    try:
        if start_s and not end_s:
            start = int(start_s)
            if start >= total_size:
                return None
            return start, total_size - 1
        if not start_s and end_s:
            suffix = int(end_s)
            if suffix <= 0:
                return None
            start = max(0, total_size - suffix)
            return start, total_size - 1
        start = int(start_s)
        end = int(end_s)
    except ValueError:
        return None
    if start > end or start >= total_size:
        return None
    return start, min(end, total_size - 1)


class _GrantStream:
    """WSGI iterable that guarantees idempotent fd close and concurrency slot release."""

    def __init__(self, file_obj, remaining: int, release_cb):
        self._file = file_obj
        self._remaining = remaining
        self._release_cb = release_cb
        self._closed = False

    def __iter__(self):
        return self

    def __next__(self) -> bytes:
        if self._closed or self._remaining <= 0:
            self.close()
            raise StopIteration
        try:
            chunk = self._file.read(min(64 * 1024, self._remaining))
        except BaseException:
            self.close()
            raise
        if not chunk:
            self.close()
            raise StopIteration
        self._remaining -= len(chunk)
        if self._remaining <= 0:
            self.close()
        return chunk

    def close(self) -> None:
        if self._closed:
            return
        self._closed = True
        f = self._file
        self._file = None
        cb = self._release_cb
        self._release_cb = None
        try:
            if f is not None:
                f.close()
        finally:
            if cb is not None:
                cb()

    def __del__(self) -> None:
        self.close()


class _FileHashCache:
    """Thread-safe bounded LRU cache mapping (st_dev, st_ino, st_size, st_mtime_ns) -> sha256 hex."""

    def __init__(self, maxsize: int = _FILE_HASH_CACHE_MAX):
        self._lock = threading.Lock()
        self._maxsize = max(1, int(maxsize))
        self._items: OrderedDict[tuple[int, int, int, int], str] = OrderedDict()

    def get(self, key: tuple[int, int, int, int]) -> str | None:
        with self._lock:
            val = self._items.get(key)
            if val is not None:
                self._items.move_to_end(key)
            return val

    def put(self, key: tuple[int, int, int, int], digest: str) -> None:
        with self._lock:
            self._items[key] = digest
            self._items.move_to_end(key)
            while len(self._items) > self._maxsize:
                self._items.popitem(last=False)


def build_waitress_options(trust_proxy_header: bool | None = None, *, threads: int = 4) -> dict:
    """Build hardened Waitress options; enable trusted loopback proxy only when explicitly configured."""
    trust = _truthy_env("ORPHEUS_TRUST_PROXY_HEADER") if trust_proxy_header is None else bool(trust_proxy_header)
    options = dict(
        host="127.0.0.1",
        threads=max(4, min(64, int(threads))),
        channel_timeout=12,
        cleanup_interval=5,
        connection_limit=max(40, int(threads) * 2),
        max_request_header_size=8192,
        max_request_body_size=MAX_BODY,
        expose_tracebacks=False,
        clear_untrusted_proxy_headers=True,
    )
    if trust:
        options["trusted_proxy"] = "127.0.0.1"
        options["trusted_proxy_headers"] = {"x-forwarded-for"}
        options["trusted_proxy_count"] = 1
    return options


def _adapter_diagnostics(adapter, status: dict) -> dict:
    if hasattr(adapter, "diagnostics"):
        return adapter.diagnostics()
    connected = status.get("state") == "connected"
    is_test = bool(status.get("is_test"))
    caps = status.get("capabilities") or []
    return {
        "process_ok": True,
        "account_connected": connected,
        "catalog_found": bool(connected and adapter.configured),
        "download_allowed": bool(connected and adapter.configured and bool(caps)),
        "flac_verified": bool(not is_test and connected and adapter.configured and "flac" in caps),
    }


_ACCEPTS_TRUST_SCOPE: dict[type, bool] = {}


def _call_adapter_resolve(adapter, query: dict, trust_scope: str):
    cls = type(adapter)
    accepts = _ACCEPTS_TRUST_SCOPE.get(cls)
    if accepts is None:
        try:
            sig = inspect.signature(adapter.resolve)
            accepts = "trust_scope" in sig.parameters or any(
                p.kind == inspect.Parameter.VAR_KEYWORD for p in sig.parameters.values()
            )
        except (TypeError, ValueError):
            accepts = False
        _ACCEPTS_TRUST_SCOPE[cls] = accepts
    if accepts:
        return adapter.resolve(query, trust_scope=trust_scope)
    return adapter.resolve(query)


def _validate_resolve_payload(payload: dict) -> tuple[dict | None, str | None]:
    if not isinstance(payload, dict):
        return None, "bad_request"
    for key in payload:
        if str(key).lower() in FORBIDDEN_URL_KEYS:
            return None, "arbitrary_url_rejected"
    title = payload.get("title", "")
    artist = payload.get("artist", "")
    catalog_id = payload.get("catalogId", payload.get("catalog_id", ""))
    isrc = payload.get("isrc", "")
    version = payload.get("version", "")
    duration_ms = payload.get("durationMs", payload.get("duration_ms", 0))
    quality = str(payload.get("quality") or "hi-res").strip().lower()

    for val in (title, artist, catalog_id, isrc, version):
        if not isinstance(val, str) or len(val) > 256:
            return None, "bad_request"
    if not (catalog_id.strip() or isrc.strip() or title.strip()):
        return None, "bad_request"
    if not isinstance(duration_ms, (int, float)) or isinstance(duration_ms, bool) or not math.isfinite(duration_ms) or duration_ms < 0:
        return None, "bad_request"
    if quality not in VALID_QUALITIES:
        return None, "bad_request"
    return {
        "catalog_id": catalog_id.strip(),
        "isrc": isrc.strip(),
        "title": title.strip(),
        "artist": artist.strip(),
        "version": version.strip(),
        "duration_ms": int(duration_ms),
        "quality": quality,
    }, None


def create_app(
    auth_store: AuthStore,
    adapters=None,
    clock=time.time,
    accounts=None,
    trust_proxy_header: bool | None = None,
    updates_store: AppUpdateStore | None = None,
):
    if adapters is None:
        adapters = [
            TestSourceAdapter(clock=clock),
            UnconnectedPlaceholderAdapter("qobuz_account", "Qobuz", "lossless"),
            UnconnectedPlaceholderAdapter("tidal_account", "Tidal", "lossless"),
            UnconnectedPlaceholderAdapter("deezer_account", "Deezer", "lossless"),
        ]
    static_adapters = list(adapters)
    app_updates = updates_store if updates_store is not None else AppUpdateStore(RELEASES_DIR, clock=clock)

    started_at = clock()
    tel_lock = threading.Lock()
    events = deque(maxlen=200)
    error_history = deque(maxlen=_MAX_TELEMETRY_HISTORY)  # (ts, unified_error_code)
    outage_history = deque(maxlen=_MAX_TELEMETRY_HISTORY)  # (ts, unified_error_code, retry_until | None)
    file_hash_cache = _FileHashCache(_FILE_HASH_CACHE_MAX)

    # ── Resolve helpers: priority, parallel fan-out, negative cache, single-flight ──
    resolve_neg_lock = threading.Lock()
    resolve_neg: OrderedDict = OrderedDict()  # (source_id, identity, quality) -> (expires_at, outcome)
    resolve_inflight: dict = {}  # same key -> {"event": Event, "result": outcome|None}

    def _resolve_identity(query: dict) -> str:
        version = str(query.get("version") or "").strip().lower()
        isrc = str(query.get("isrc") or "").strip().lower()
        if isrc:
            return "isrc:" + isrc + "|" + version
        def _n(value) -> str:
            return re.sub(r"\s+", " ", str(value or "").lower()).strip()
        return ("meta:" + _n(query.get("title")) + "|" + _n(query.get("artist")) + "|"
                + str(query.get("duration_ms") or 0) + "|" + version)

    def _neg_lookup(key):
        now = clock()
        with resolve_neg_lock:
            entry = resolve_neg.get(key)
            if entry is None:
                return None
            if entry[0] <= now:
                resolve_neg.pop(key, None)
                return None
            return entry[1]

    def _neg_put(key, outcome) -> None:
        with resolve_neg_lock:
            resolve_neg[key] = (clock() + 600, outcome)
            resolve_neg.move_to_end(key)
            while len(resolve_neg) > 512:
                resolve_neg.popitem(last=False)

    def _resolve_one_source(adapter, query, trust_scope, identity):
        key = (adapter.id, trust_scope, identity, str(query.get("quality") or ""))
        cached = _neg_lookup(key)
        if cached is not None:
            return cached
        with resolve_neg_lock:
            entry = resolve_inflight.get(key)
            if entry is None:
                entry = {"event": threading.Event(), "result": None}
                resolve_inflight[key] = entry
                leader = True
            else:
                leader = False
        if not leader:
            entry["event"].wait(timeout=RESOLVE_TOTAL_BUDGET_S)
            if entry["result"] is not None:
                return entry["result"]
            return ResolveOutcome(ok=False, http_status=504, error_code="upstream_timeout", source_id=adapter.id)
        try:
            src_retry, src_reason = auth_store.check_source_rate(adapter.id)
            if src_reason:
                outcome = ResolveOutcome(ok=False, http_status=429, error_code="rate_limited",
                                         retry_after=src_retry, reason=src_reason or "source_rate_limit",
                                         source_id=adapter.id)
            else:
                try:
                    outcome = _call_adapter_resolve(adapter, query, trust_scope)
                except Exception:
                    outcome = ResolveOutcome(ok=False, http_status=503,
                                             error_code="upstream_unavailable", source_id=adapter.id)
            if (not outcome.ok and outcome.http_status in (404, 422)
                    and outcome.error_code in ("not_found", "version_mismatch", "quality_unavailable",
                                               "isrc_mismatch", "duration_mismatch")):
                _neg_put(key, outcome)
            entry["result"] = outcome
            return outcome
        finally:
            with resolve_neg_lock:
                resolve_inflight.pop(key, None)
            entry["event"].set()

    def record_event(
        kind: str,
        source_id: str | None,
        device_id: str | None,
        outcome: str,
        http_status: int,
        error_code: str = "",
        detail: str = "",
        retry_after: int = 0,
    ) -> str:
        corr_id = "src_" + secrets.token_hex(6)
        now = clock()
        unified = _normalize_error_code(error_code) if error_code else ""
        row = {
            "id": corr_id,
            "ts": now,
            "kind": kind,
            "source_id": source_id,
            "device_id": device_id,
            "outcome": outcome,
            "http_status": http_status,
            "error_code": unified or None,
            "detail": (detail or "")[:160] or None,
        }
        with tel_lock:
            events.appendleft(row)
            if unified:
                error_history.append((now, unified))
            is_outage = (
                outcome == "error"
                and kind.startswith("device.")
                and (unified in _OUTAGE_CODES or http_status >= 500 or http_status == 429)
            )
            if is_outage:
                retry_until = (now + retry_after) if retry_after > 0 else None
                outage_history.append((now, unified or "service_unavailable", retry_until))
            cutoff = now - 86400
            while error_history and error_history[0][0] <= cutoff:
                error_history.popleft()
            while outage_history and outage_history[0][0] <= cutoff:
                outage_history.popleft()
        return corr_id

    def telemetry_snapshot() -> tuple[dict, dict, int, int, str | None, float | None]:
        now = clock()
        c1h = Counter()
        c24h = Counter()
        affected_1h = 0
        affected_24h = 0
        last_outage_reason = None
        next_retry_at = None
        with tel_lock:
            cutoff_24h = now - 86400
            cutoff_1h = now - 3600
            while error_history and error_history[0][0] <= cutoff_24h:
                error_history.popleft()
            for ts, code in error_history:
                c24h[code] += 1
                if ts > cutoff_1h:
                    c1h[code] += 1
            while outage_history and outage_history[0][0] <= cutoff_24h:
                outage_history.popleft()
            for ts, reason, retry_until in outage_history:
                affected_24h += 1
                if ts > cutoff_1h:
                    affected_1h += 1
                last_outage_reason = reason
                if retry_until is not None and retry_until > now:
                    if next_retry_at is None or retry_until > next_retry_at:
                        next_retry_at = retry_until
        return dict(c1h), dict(c24h), affected_1h, affected_24h, last_outage_reason, next_retry_at

    def app(env, start_response):
        def send_json(status: int, body: dict, extra=()):
            data = json.dumps(body, ensure_ascii=False).encode("utf-8")
            headers = [
                ("Content-Type", "application/json; charset=utf-8"),
                ("Content-Length", str(len(data))),
                ("Cache-Control", "no-store"),
                ("X-Content-Type-Options", "nosniff"),
            ] + list(extra)
            start_response(f"{status} {HTTPStatus(status).phrase}", headers)
            return [data]

        def send_bytes(status: int, content_type: str, data: bytes, extra=()):
            headers = [
                ("Content-Type", content_type),
                ("Content-Length", str(len(data))),
                ("Cache-Control", "no-store"),
                ("X-Content-Type-Options", "nosniff"),
            ] + list(extra)
            start_response(f"{status} {HTTPStatus(status).phrase}", headers)
            return [data]

        def err(
            status: int,
            code: str,
            detail: str = "",
            corr_id: str = "",
            retry_after: int = 0,
            reason: str = "",
            extra_headers=(),
        ):
            body = {"error": code}
            if detail:
                body["detail"] = detail
            if corr_id:
                body["correlation_id"] = corr_id
            if retry_after > 0:
                body["retry_after"] = int(retry_after)
            if reason:
                body["reason"] = reason
            extra = list(extra_headers)
            if retry_after > 0:
                extra.append(("Retry-After", str(int(retry_after))))
            return send_json(status, body, extra)

        def read_json(required: bool = False, max_body: int = MAX_BODY):
            try:
                length = int(env.get("CONTENT_LENGTH") or "0")
            except ValueError:
                return None, err(400, "bad_request")
            if length < 0:
                return None, err(400, "bad_request")
            if length > max_body:
                return None, err(413, "body_too_large")
            if length == 0:
                if required:
                    return None, err(400, "bad_request")
                return {}, None
            ctype = env.get("CONTENT_TYPE", "").split(";")[0].strip().lower()
            if ctype != "application/json":
                return None, err(415, "json_required")
            try:
                raw = env["wsgi.input"].read(length).decode("utf-8")
                obj = json.loads(raw)
                if not isinstance(obj, dict):
                    return None, err(400, "bad_request")
                return obj, None
            except (UnicodeDecodeError, ValueError, RecursionError):
                return None, err(400, "bad_request")

        def bearer_token() -> str:
            auth = env.get("HTTP_AUTHORIZATION", "")
            if not re.fullmatch(r"Bearer [A-Za-z0-9_.-]{16,256}", auth):
                return ""
            return auth[7:]

        method = env.get("REQUEST_METHOD", "GET")
        route = env.get("PATH_INFO", "/")
        use_proxy_hdr = _truthy_env("ORPHEUS_TRUST_PROXY_HEADER") if trust_proxy_header is None else bool(trust_proxy_header)
        client_ip = _extract_client_ip(env, use_proxy_hdr)
        adapter_list = accounts.snapshot() if accounts else static_adapters
        adapter_map = {a.id: a for a in adapter_list}

        if method == "GET" and route == "/health":
            return send_json(200, {"ok": True, "service": "orpheus-sources", "version": VERSION})

        if route == "/oauth/callback" and accounts and method == "GET":
            try:
                params = parse_qs(env.get("QUERY_STRING", ""), max_num_fields=12)
            except ValueError:
                return err(400, "invalid_callback")
            state = params.get("state", [""])[0]
            code = params.get("code", [""])[0]
            if (not state or not code or len(code) > 2048 or len(state) > 256 or
                    not any(a.callback(state, code) for a in adapter_list if hasattr(a, "callback"))):
                return err(400, "invalid_or_expired_code")
            return send_bytes(200, "text/plain; charset=utf-8",
                              "Вернитесь в Orpheus Monitor и подтвердите подключение.".encode(),
                              [("Referrer-Policy", "no-referrer")])

        # ── Owner API (/owner/...) ──────────────────────────────────────────────
        if route.startswith("/owner/"):
            tok = bearer_token()
            if not auth_store.verify_owner(tok):
                return err(401, "owner_unauthorized")

            if method == "GET" and route == "/owner/status":
                c1h, c24h, aff_1h, aff_24h, last_outage, next_retry = telemetry_snapshot()
                statuses = [a.status() for a in adapter_list]
                diag_rows = []
                confirmed_ids = []
                active_sources = 0
                for a, s in zip(adapter_list, statuses):
                    diag = _adapter_diagnostics(a, s)
                    if a.configured and s["state"] == "connected" and not s.get("is_test"):
                        active_sources += 1
                    if diag.get("flac_verified") and not s.get("is_test"):
                        confirmed_ids.append(s["id"])
                    diag_rows.append({
                        "id": s["id"],
                        "state": s["state"],
                        "is_test": bool(s.get("is_test")),
                        **diag,
                    })
                return send_json(200, {
                    "version": VERSION,
                    "uptime_s": max(0, int(clock() - started_at)),
                    "auto_register_enabled": auth_store.auto_register_enabled,
                    "active_sources": active_sources,
                    "sources_total": len(statuses),
                    "confirmed_flac_sources": {
                        "count": len(confirmed_ids),
                        "ids": confirmed_ids,
                    },
                    "confirmed_flac_sources_count": len(confirmed_ids),
                    "confirmed_flac_source_ids": confirmed_ids,
                    "device_count": auth_store.active_device_count(),
                    "errors_1h": c1h,
                    "errors_24h": c24h,
                    "affected_requests_1h": aff_1h,
                    "affected_requests_24h": aff_24h,
                    "last_outage_reason": last_outage,
                    "next_retry_at": next_retry,
                    "sources": diag_rows,
                })

            if method == "POST" and route == "/owner/settings":
                body, bad = read_json(required=True)
                if bad:
                    return bad
                if "auto_register_enabled" not in body or not isinstance(body["auto_register_enabled"], bool):
                    return err(400, "bad_request", "auto_register_enabled must be boolean")
                enabled = auth_store.set_auto_register_enabled(body["auto_register_enabled"])
                record_event("settings.updated", None, None, "ok", 200)
                return send_json(200, {"auto_register_enabled": enabled})

            if method == "GET" and route == "/owner/sources":
                if accounts:
                    with accounts.lock:
                        return send_json(200, {"sources": [accounts.describe(a) for a in accounts.snapshot()]})
                out_sources = []
                for a in adapter_list:
                    st = a.status()
                    out_sources.append({**st, **_adapter_diagnostics(a, st)})
                return send_json(200, {"sources": out_sources})

            edit = re.fullmatch(r"/owner/sources/([a-z0-9_]+)/([a-z]+)", route)
            if (accounts and method == "POST" and
                    (route == "/owner/accounts" or edit and edit[2] in ("remove", "priority"))):
                body, bad = read_json(required=True)
                if bad:
                    return bad
                result, status = accounts.change(edit[2] if edit else "add", edit[1] if edit else "", body)
                return send_json(status, result)

            if method == "GET" and route == "/owner/devices":
                return send_json(200, {"devices": auth_store.list_devices()})

            if method == "POST" and route == "/owner/devices/pair":
                body, bad = read_json(required=False)
                if bad:
                    return bad
                paired = auth_store.create_pair_code(str(body.get("label") or "Device"))
                record_event("device.pair_created", None, None, "ok", 200)
                return send_json(200, paired)

            m_rev = re.fullmatch(r"/owner/devices/([A-Za-z0-9_-]+)/revoke", route)
            if method == "POST" and m_rev:
                dev = auth_store.revoke_device(m_rev.group(1))
                if not dev:
                    return err(404, "device_not_found")
                record_event("device.revoked", None, dev["device_id"], "ok", 200)
                return send_json(200, {"device": dev})

            if method == "GET" and route == "/owner/events":
                with tel_lock:
                    out = list(events)
                return send_json(200, {"events": out})

            m_src = re.fullmatch(r"/owner/sources/([A-Za-z0-9_-]+)/(check|disconnect|connect/(?:start|complete|cancel))", route)
            if method == "POST" and m_src:
                src_id, action = m_src.group(1), m_src.group(2)
                adapter = adapter_map.get(src_id)
                if not adapter:
                    return err(404, "source_not_found")
                body, bad = read_json(required=False)
                if bad:
                    return bad

                if action == "check":
                    res = adapter.check()
                    corr = record_event(
                        "source.check",
                        src_id,
                        None,
                        "ok" if res.get("ok") else "error",
                        200,
                        error_code=res.get("error_code") or "",
                        detail=res.get("detail") or "",
                    )
                    st = adapter.status()
                    return send_json(200, {"source": {**st, **_adapter_diagnostics(adapter, st)}, "check": res, "correlation_id": corr})

                if action == "disconnect":
                    st = adapter.disconnect()
                    corr = record_event("source.disconnect", src_id, None, "ok", 200)
                    return send_json(200, {"source": {**st, **_adapter_diagnostics(adapter, st)}, "correlation_id": corr})

                if action == "connect/start":
                    resp, st_code = adapter.connect_start()
                    record_event("source.connect_start", src_id, None, "ok" if st_code == 200 else "error", st_code, error_code=resp.get("error", ""))
                    return send_json(st_code, resp)

                if action == "connect/complete":
                    op_id = str(body.get("op_id") or "")
                    resp, st_code = adapter.connect_complete(op_id, body)
                    record_event("source.connect_complete", src_id, None, "ok" if st_code == 200 else "error", st_code, error_code=resp.get("error", ""))
                    return send_json(st_code, resp)

                if action == "connect/cancel":
                    op_id = str(body.get("op_id") or "")
                    resp, st_code = adapter.connect_cancel(op_id)
                    record_event("source.connect_cancel", src_id, None, "ok", st_code)
                    return send_json(st_code, resp)

            if route == "/owner/app/release":
                if method == "GET":
                    return send_json(200, app_updates.owner_status())
                if method == "DELETE":
                    res = app_updates.delete_release()
                    record_event("app.release_deleted", None, None, "ok", 200)
                    return send_json(200, res)
                return err(405, "method_not_allowed")

            if route == "/owner/app/release/publish":
                if method != "POST":
                    return err(405, "post_required")
                body, bad = read_json(required=True, max_body=MAX_PUBLISH_BODY)
                if bad:
                    return bad
                if any(k in body for k in FORBIDDEN_URL_KEYS):
                    return err(400, "arbitrary_url_rejected")
                try:
                    rel = app_updates.publish_release(body)
                except AppUpdateError as ue:
                    return err(ue.status, ue.code, ue.message)
                record_event("app.release_published", None, None, "ok", 200)
                return send_json(200, {"ok": True, "release": rel})

            if route == "/owner/app/release/rollback":
                if method != "POST":
                    return err(405, "post_required")
                try:
                    rel = app_updates.rollback_release()
                except AppUpdateError as ue:
                    return err(ue.status, ue.code, ue.message)
                record_event("app.release_rolled_back", None, None, "ok", 200)
                return send_json(200, {"ok": True, "release": rel})

            m_owner_apk = re.fullmatch(r"/owner/app/releases/(\d+)/([a-z0-9-]+)\.apk", route)
            if m_owner_apk:
                if method != "PUT":
                    return err(405, "put_required")
                try:
                    content_length = int(env.get("CONTENT_LENGTH") or "0")
                except ValueError:
                    return err(400, "invalid_content_length")
                expected_sha = env.get("HTTP_X_EXPECTED_SHA256", "")
                try:
                    res = app_updates.save_apk_stream(
                        int(m_owner_apk.group(1)),
                        m_owner_apk.group(2),
                        env["wsgi.input"],
                        content_length,
                        expected_sha256=expected_sha,
                    )
                except AppUpdateError as ue:
                    return err(ue.status, ue.code, ue.message)
                record_event("app.apk_uploaded", None, None, "ok", 200)
                return send_json(200, res)

            return err(404, "not_found")

        # ── Public App Update API (/v1/app/...) — no device token required ──────
        if route == "/v1/app/update":
            if method != "GET":
                return err(405, "get_required")
            ip_retry, ip_reason = auth_store.check_ip_request_rate(client_ip)
            if ip_reason:
                return err(429, "rate_limited", retry_after=ip_retry, reason=ip_reason)
            try:
                params = parse_qs(env.get("QUERY_STRING", ""), max_num_fields=12)
            except ValueError:
                return err(400, "bad_request")
            vc_raw = (params.get("versionCode", ["0"])[0] or "0").strip()
            abi_raw = (params.get("abi", ["arm64-v8a"])[0] or "arm64-v8a").strip()
            channel_raw = (params.get("channel", ["stable"])[0] or "stable").strip()
            try:
                etag, payload = app_updates.check_update(int(vc_raw), abi_raw, channel_raw)
            except ValueError:
                return err(400, "invalid_version_code")
            except AppUpdateError as ue:
                return err(ue.status, ue.code, ue.message)
            inm = (env.get("HTTP_IF_NONE_MATCH") or "").strip()
            if inm and (inm == etag or inm == "*"):
                start_response("304 Not Modified", [
                    ("ETag", etag),
                    ("Cache-Control", "no-cache"),
                    ("X-Content-Type-Options", "nosniff"),
                ])
                return []
            return send_json(200, payload, [
                ("ETag", etag),
                ("Cache-Control", "no-cache"),
            ])

        if route.startswith("/v1/app/releases/"):
            m_rel_apk = re.fullmatch(r"/v1/app/releases/(\d+)/([a-z0-9-]+)\.apk", route)
            if not m_rel_apk:
                return err(404, "not_found")
            if method not in ("GET", "HEAD"):
                return err(405, "method_not_allowed")
            ip_retry, ip_reason = auth_store.check_ip_request_rate(client_ip)
            if ip_reason:
                return err(429, "rate_limited", retry_after=ip_retry, reason=ip_reason)
            try:
                apk_path, size, sha_hex, ver_name = app_updates.open_apk_file(
                    int(m_rel_apk.group(1)),
                    m_rel_apk.group(2),
                )
            except AppUpdateError as ue:
                return err(ue.status, ue.code, ue.message)
            etag = f'"{sha_hex}"'
            range_hdr = (env.get("HTTP_RANGE") or "").strip()
            if_range = (env.get("HTTP_IF_RANGE") or "").strip()
            resp_status = 200
            start_pos = 0
            end_pos = size - 1
            if range_hdr and (not if_range or if_range == etag):
                parsed = _parse_byte_range(range_hdr, size)
                if parsed is None:
                    return err(
                        416,
                        "range_not_satisfiable",
                        extra_headers=[("Content-Range", f"bytes */{size}"), ("Accept-Ranges", "bytes")],
                    )
                start_pos, end_pos = parsed
                resp_status = 206
            send_len = end_pos - start_pos + 1
            safe_ver = re.sub(r"[^A-Za-z0-9._-]", "_", ver_name)
            headers = [
                ("Content-Type", "application/vnd.android.package-archive"),
                ("Content-Length", str(send_len)),
                ("Accept-Ranges", "bytes"),
                ("ETag", etag),
                ("Cache-Control", "no-store"),
                ("Content-Disposition", f'attachment; filename="Orpheus-{safe_ver}-{m_rel_apk.group(2)}.apk"'),
                ("X-Content-Type-Options", "nosniff"),
            ]
            if resp_status == 206:
                headers.append(("Content-Range", f"bytes {start_pos}-{end_pos}/{size}"))
            if method == "HEAD":
                start_response(f"{resp_status} {HTTPStatus(resp_status).phrase}", headers)
                return []
            try:
                f = apk_path.open("rb")
                if start_pos > 0:
                    f.seek(start_pos)
            except OSError:
                return err(404, "apk_not_found")
            start_response(f"{resp_status} {HTTPStatus(resp_status).phrase}", headers)
            return FileRangeStream(f, send_len)

        # ── Public Device Auth API (/v1/pair/claim, /v1/install/...) ────────────
        if route == "/v1/pair/claim":
            if method != "POST":
                return err(405, "post_required")
            body, bad = read_json(required=True)
            if bad:
                return bad
            code_str = str(body.get("pair_code") or "").strip()
            dev_name = body.get("device_name")
            if not code_str:
                return err(400, "bad_request")
            claimed, fail_code = auth_store.claim_pair_code(code_str, str(dev_name) if dev_name else None)
            if fail_code == "rate_limited":
                record_event("device.pair_failed", None, None, "error", 429, error_code="rate_limited", retry_after=60)
                return err(429, "rate_limited", retry_after=60, reason="pair_rate_limit")
            if not claimed:
                record_event("device.pair_failed", None, None, "error", 401, error_code="invalid_pair_code")
                return err(401, "invalid_pair_code")
            record_event("device.paired", None, claimed["device_id"], "ok", 200)
            return send_json(200, claimed)

        if route == "/v1/install/challenge":
            if method != "POST":
                return err(405, "post_required")
            retry_after, rl_reason = auth_store.check_public_ip_rate(client_ip, "challenge")
            if rl_reason:
                record_event("device.challenge", None, None, "error", 429, error_code="rate_limited", retry_after=retry_after)
                return err(429, "rate_limited", retry_after=retry_after, reason=rl_reason)
            _, bad = read_json(required=False)
            if bad:
                return bad
            payload, status_code, c_err = auth_store.issue_install_challenge()
            if c_err:
                record_event("device.challenge", None, None, "error", status_code, error_code=c_err)
                return err(status_code, c_err)
            return send_json(200, payload)

        if route == "/v1/install/register":
            if method != "POST":
                return err(405, "post_required")
            retry_after, rl_reason = auth_store.check_public_ip_rate(client_ip, "register")
            if rl_reason:
                record_event("device.register", None, None, "error", 429, error_code="rate_limited", retry_after=retry_after)
                return err(429, "rate_limited", retry_after=retry_after, reason=rl_reason)
            body, bad = read_json(required=True)
            if bad:
                return bad
            result, status_code, r_err = auth_store.register_installation(
                installation_id=body.get("installation_id"),
                public_key_pem=body.get("public_key_pem"),
                challenge_id=body.get("challenge_id"),
                signature=body.get("signature"),
                label=body.get("label"),
                app_version=body.get("app_version", ""),
            )
            if r_err:
                record_event("device.register", None, None, "error", status_code, error_code=r_err)
                return err(status_code, r_err)
            record_event("device.registered", None, result["device_id"], "ok", 200)
            return send_json(200, result)

        if route == "/v1/install/refresh":
            if method != "POST":
                return err(405, "post_required")
            retry_after, rl_reason = auth_store.check_public_ip_rate(client_ip, "refresh")
            if rl_reason:
                record_event("device.refresh", None, None, "error", 429, error_code="rate_limited", retry_after=retry_after)
                return err(429, "rate_limited", retry_after=retry_after, reason=rl_reason)
            body, bad = read_json(required=True)
            if bad:
                return bad
            result, status_code, r_err = auth_store.refresh_installation(
                installation_id=body.get("installation_id"),
                challenge_id=body.get("challenge_id"),
                signature=body.get("signature"),
                app_version=body.get("app_version", ""),
            )
            if r_err:
                record_event("device.refresh", None, None, "error", status_code, error_code=r_err)
                return err(status_code, r_err)
            record_event("device.refreshed", None, result["device_id"], "ok", 200)
            return send_json(200, result)

        # ── Authenticated Device API (/v1/...) ──────────────────────────────────
        if route.startswith("/v1/"):
            tok = bearer_token()
            device, auth_err = auth_store.authenticate_device(tok)
            if auth_err:
                ip_retry, ip_reason = auth_store.check_ip_request_rate(client_ip)
                if ip_reason:
                    return err(429, "rate_limited", retry_after=ip_retry, reason=ip_reason)
                if auth_err == "device_revoked":
                    record_event("device.auth", None, None, "error", 403, error_code="device_revoked")
                    return err(403, "device_revoked")
                if auth_err == "session_expired":
                    record_event("device.auth", None, None, "error", 401, error_code="session_expired")
                    return err(401, "session_expired")
                return err(401, auth_err)
            dev_id = device["device_id"]
            device_key = device.get("installation_id") or dev_id
            trust_scope = device.get("trust_scope", "owner_granted")

            if method == "GET" and route == "/v1/status":
                ip_retry, ip_reason = auth_store.check_ip_request_rate(client_ip)
                if ip_reason:
                    return err(429, "rate_limited", retry_after=ip_retry, reason=ip_reason)
                sources_summary = []
                for a in adapter_list:
                    st = a.status()
                    sources_summary.append({
                        "id": st["id"],
                        "label": "Orpheus" if accounts else st["label"],
                        "state": st["state"],
                        "state_label": st["state_label"],
                        "capabilities": st["capabilities"],
                    })
                return send_json(200, {
                    "ok": True,
                    "device_id": dev_id,
                    "label": device["label"],
                    "auth_mode": device.get("auth_mode", "paired"),
                    "trust_scope": trust_scope,
                    "sources": sources_summary,
                })

            m_grant = re.fullmatch(r"/v1/grants/([A-Za-z0-9_-]+)", route)
            if method == "GET" and m_grant:
                # Rate-limit and acquire device/IP/global concurrency slot BEFORE consume_grant
                retry_after, cap_reason = auth_store.try_acquire_request_slot(
                    device_key, client_ip=client_ip, grant_id=m_grant.group(1), device_id=dev_id
                )
                if cap_reason:
                    corr = record_event(
                        "device.grant", None, dev_id, "error", 429,
                        error_code="rate_limited", retry_after=retry_after,
                    )
                    return err(429, "rate_limited", corr_id=corr, retry_after=retry_after, reason=cap_reason)

                acquired_source: str | None = None
                transferred = False
                try:
                    grant, status_code, g_err = auth_store.consume_grant(
                        m_grant.group(1), dev_id, trust_scope=trust_scope
                    )
                    if g_err:
                        record_event("device.grant", None, dev_id, "error", status_code, error_code=g_err)
                        return err(status_code, g_err)

                    source_id = grant["source_id"]
                    src_retry, src_reason = auth_store.try_acquire_source_slot(source_id)
                    if src_reason:
                        corr = record_event(
                            "device.grant", source_id, dev_id, "error", 429,
                            error_code="rate_limited", retry_after=src_retry,
                        )
                        return err(429, "rate_limited", corr_id=corr, retry_after=src_retry, reason=src_reason)
                    acquired_source = source_id

                    def _resolve_range(total_size: int, etag_val: str):
                        range_hdr = (env.get("HTTP_RANGE") or "").strip()
                        if not range_hdr:
                            return 200, 0, total_size - 1, None
                        if_range = (env.get("HTTP_IF_RANGE") or "").strip()
                        if if_range and if_range != etag_val:
                            # ETag mismatch in If-Range -> serve full 200 OK per RFC 9110
                            return 200, 0, total_size - 1, None
                        parsed = _parse_byte_range(range_hdr, total_size)
                        if parsed is None:
                            return 416, 0, 0, [
                                ("Content-Range", f"bytes */{total_size}"),
                                ("ETag", etag_val),
                                ("Accept-Ranges", "bytes"),
                            ]
                        return 206, parsed[0], parsed[1], None

                    if grant.get("media_path") is not None:
                        adapter = adapter_map.get(source_id)
                        if not adapter or not adapter.configured or adapter.status()["state"] != "connected":
                            record_event("device.grant", source_id, dev_id, "error", 403, error_code="service_unavailable")
                            return err(403, "source_disabled")
                        if hasattr(adapter, "is_grant_authorized"):
                            if not adapter.is_grant_authorized(grant["track_key"], grant["media_sha256"], trust_scope):
                                record_event("device.grant", source_id, dev_id, "error", 403, error_code="download_forbidden")
                                return err(403, "download_forbidden")
                        path = Path(grant["media_path"])
                        f = None
                        stream = None
                        try:
                            if path.is_symlink() or not path.is_file() or path.resolve() != path:
                                raise OSError()
                            f = path.open("rb")
                            fst = os.fstat(f.fileno())
                            size = fst.st_size
                            if not 10_000 <= size <= 200 * 1024 * 1024 or f.read(4) != b"fLaC":
                                raise OSError()
                            cache_key = (fst.st_dev, fst.st_ino, fst.st_size, fst.st_mtime_ns)
                            actual_sha = file_hash_cache.get(cache_key)
                            if actual_sha is None:
                                f.seek(0)
                                actual_sha = hashlib.file_digest(f, "sha256").hexdigest()
                                file_hash_cache.put(cache_key, actual_sha)
                            if actual_sha != grant["media_sha256"]:
                                raise OSError()
                            etag = f'"{actual_sha}"'
                            resp_status, start_pos, end_pos, err_hdrs = _resolve_range(size, etag)
                            if resp_status == 416:
                                return err(416, "range_not_satisfiable", extra_headers=err_hdrs)
                            send_len = (end_pos - start_pos) + 1
                            vol_retry, vol_reason = auth_store.check_and_record_volume(
                                device_key, client_ip, source_id, send_len
                            )
                            if vol_reason:
                                corr = record_event(
                                    "device.grant", source_id, dev_id, "error", 429,
                                    error_code="rate_limited", retry_after=vol_retry,
                                )
                                return err(429, "rate_limited", corr_id=corr, retry_after=vol_retry, reason=vol_reason)
                            f.seek(start_pos)
                            headers = [
                                ("Content-Type", grant["content_type"] or "audio/flac"),
                                ("Content-Length", str(send_len)),
                                ("Accept-Ranges", "bytes"),
                                ("ETag", etag),
                                ("Cache-Control", "no-store"),
                                ("X-Content-Type-Options", "nosniff"),
                            ]
                            if resp_status == 206:
                                headers.append(("Content-Range", f"bytes {start_pos}-{end_pos}/{size}"))
                            stream = _GrantStream(
                                f,
                                send_len,
                                lambda d_key=device_key, s_id=acquired_source: auth_store.release_request_slot(
                                    d_key, source_id=s_id
                                ),
                            )
                            f = None  # ownership moved to _GrantStream
                            transferred = True
                            start_response(f"{resp_status} {HTTPStatus(resp_status).phrase}", headers)
                            return stream
                        except OSError:
                            if stream is not None:
                                stream.close()
                            elif f is not None:
                                f.close()
                            return err(410, "recording_unavailable")
                        except BaseException:
                            if stream is not None:
                                stream.close()
                            elif f is not None:
                                f.close()
                            raise
                        finally:
                            if f is not None:
                                f.close()

                    if grant.get("media_url"):
                        # Remote streaming source: relay bytes, never expose the upstream URL.
                        adapter = adapter_map.get(source_id)
                        if not adapter or not adapter.configured or adapter.status()["state"] != "connected":
                            record_event("device.grant", source_id, dev_id, "error", 403, error_code="service_unavailable")
                            return err(403, "source_disabled")
                        if hasattr(adapter, "is_grant_authorized"):
                            if not adapter.is_grant_authorized(grant["track_key"], grant["media_sha256"], trust_scope):
                                record_event("device.grant", source_id, dev_id, "error", 403, error_code="download_forbidden")
                                return err(403, "download_forbidden")
                        upstream_expires = grant.get("upstream_expires_at")
                        if upstream_expires and upstream_expires <= clock():
                            return err(410, "recording_unavailable")
                        decrypt_cfg = grant.get("decrypt")
                        is_deezer_decrypt = (
                            isinstance(decrypt_cfg, dict)
                            and decrypt_cfg.get("scheme") == "deezer_bf_cbc_stripe"
                            and decrypt_cfg.get("track_id")
                        )
                        client_range = upstream.normalize_range(env.get("HTTP_RANGE", ""))
                        dz_trim = 0
                        if is_deezer_decrypt and client_range:
                            from deezer_account import align_deezer_range
                            up_range, dz_trim, _rs, _re = align_deezer_range(client_range)
                        else:
                            up_range = client_range
                        try:
                            up = upstream.open_stream(
                                grant["media_url"],
                                grant.get("upstream_host_suffixes") or (),
                                headers=grant.get("upstream_headers") or {},
                                range_header=up_range,
                                timeout=20.0,
                            )
                        except upstream.UpstreamError as ue:
                            record_event("device.grant", source_id, dev_id, "error", 502, error_code=ue.code)
                            if ue.code == "range_not_satisfiable":
                                return err(416, "range_not_satisfiable")
                            if ue.code == "rate_limited":
                                return err(429, "rate_limited", retry_after=15, reason="upstream_rate_limited")
                            if ue.code == "upstream_timeout":
                                return err(504, "upstream_timeout")
                            return err(502, "upstream_unavailable")
                        try:
                            up_status = up.status
                            if up_status not in (200, 206):
                                raise upstream.UpstreamError("upstream_unavailable")
                            out_content_range = ""
                            if up_status == 206:
                                content_range = up.header("Content-Range", "")
                                m_cr = re.fullmatch(r"bytes (\d+)-(\d+)/(\d+|\*)", content_range.strip())
                                if not m_cr:
                                    raise upstream.UpstreamError("upstream_unavailable")
                                up_start = int(m_cr.group(1))
                                up_end = int(m_cr.group(2))
                                up_total = m_cr.group(3)
                                out_start = up_start + dz_trim
                                if out_start > up_end:
                                    return err(416, "range_not_satisfiable")
                                send_len = up_end - out_start + 1
                                if send_len <= 0 or send_len > upstream.MAX_STREAM_BYTES:
                                    raise upstream.UpstreamError("upstream_unavailable")
                                quota_len = send_len
                                out_content_range = f"bytes {out_start}-{up_end}/{up_total}"
                            else:
                                up_start = 0
                                dz_trim = 0
                                send_len = upstream.content_length(up)
                                if send_len < 0 or send_len > upstream.MAX_STREAM_BYTES:
                                    raise upstream.UpstreamError("upstream_unavailable")
                                # Unknown Content-Length (chunked 200) is allowed up to MAX_STREAM_BYTES.
                                quota_len = send_len
                                if send_len == 0:
                                    send_len = None
                            if quota_len:
                                vol_retry, vol_reason = auth_store.check_and_record_volume(
                                    device_key, client_ip, source_id, quota_len
                                )
                                if vol_reason:
                                    corr = record_event(
                                        "device.grant", source_id, dev_id, "error", 429,
                                        error_code="rate_limited", retry_after=vol_retry, reason=vol_reason,
                                    )
                                    return err(429, "rate_limited", corr_id=corr, retry_after=vol_retry, reason=vol_reason)
                            headers = [
                                ("Content-Type", grant["content_type"] or "audio/flac"),
                                ("Cache-Control", "no-store"),
                                ("X-Content-Type-Options", "nosniff"),
                            ]
                            if send_len is not None:
                                headers.append(("Content-Length", str(send_len)))
                            if up_status == 200:
                                headers.append(("Accept-Ranges", "bytes"))
                            if up_status == 206:
                                headers.append(("Content-Range", out_content_range))
                            stream_source = up
                            if is_deezer_decrypt:
                                from deezer_account import DeezerDecryptStream
                                stream_source = DeezerDecryptStream(
                                    up,
                                    decrypt_cfg["track_id"],
                                    start_byte=up_start,
                                    trim_prefix=dz_trim,
                                )
                            stream = _GrantStream(
                                stream_source,
                                send_len if send_len is not None else upstream.MAX_STREAM_BYTES,
                                lambda d_key=device_key, s_id=acquired_source: auth_store.release_request_slot(
                                    d_key, source_id=s_id
                                ),
                            )
                            up = None
                            transferred = True
                            start_response(f"{up_status} {HTTPStatus(up_status).phrase}", headers)
                            return stream
                        except upstream.UpstreamError:
                            return err(502, "upstream_unavailable")
                        finally:
                            if up is not None:
                                up.close()

                    # In-memory grant bytes (e.g., TestSourceAdapter)
                    raw_bytes = grant["data_bytes"]
                    size = len(raw_bytes)
                    sha_hex = grant["media_sha256"] or hashlib.sha256(raw_bytes).hexdigest()
                    etag = f'"{sha_hex}"'
                    resp_status, start_pos, end_pos, err_hdrs = _resolve_range(size, etag)
                    if resp_status == 416:
                        return err(416, "range_not_satisfiable", extra_headers=err_hdrs)
                    sliced = raw_bytes[start_pos:end_pos + 1] if resp_status == 206 else raw_bytes
                    vol_retry, vol_reason = auth_store.check_and_record_volume(
                        device_key, client_ip, source_id, len(sliced)
                    )
                    if vol_reason:
                        corr = record_event(
                            "device.grant", source_id, dev_id, "error", 429,
                            error_code="rate_limited", retry_after=vol_retry,
                        )
                        return err(429, "rate_limited", corr_id=corr, retry_after=vol_retry, reason=vol_reason)
                    extra = [("Accept-Ranges", "bytes"), ("ETag", etag)]
                    if resp_status == 206:
                        extra.append(("Content-Range", f"bytes {start_pos}-{end_pos}/{size}"))
                    return send_bytes(resp_status, grant["content_type"], sliced, extra)
                finally:
                    if not transferred:
                        auth_store.release_request_slot(device_key, source_id=acquired_source)

            if route == "/v1/resolve":
                if method != "POST":
                    return err(405, "post_required")
                body, bad = read_json(required=True)
                if bad:
                    return bad
                query, val_err = _validate_resolve_payload(body)
                if val_err:
                    return err(400, val_err)

                retry_after, cap_reason = auth_store.try_acquire_request_slot(
                    device_key, client_ip=client_ip
                )
                if cap_reason:
                    corr = record_event(
                        "device.resolve", None, dev_id, "error", 429,
                        error_code="rate_limited", retry_after=retry_after,
                    )
                    return err(
                        429,
                        "rate_limited",
                        "Слишком много запросов с устройства",
                        corr_id=corr,
                        retry_after=retry_after,
                        reason=cap_reason,
                    )

                try:
                    # Ask every active source (in parallel when there is more than one), keep the
                    # highest-priority success, else the worst failure. One source: no fan-out.
                    def _outcome_priority(outcome) -> int:
                        if outcome.http_status in (429, 401, 403) or outcome.http_status >= 500:
                            return 3
                        if outcome.http_status in (409, 422):
                            return 2
                        return 1

                    if query.get("quality") == "small":
                        corr = record_event("device.resolve", None, dev_id, "error", 422,
                                            error_code="quality_unavailable")
                        return err(422, "quality_unavailable", "Низкое качество берётся на телефоне", corr_id=corr)

                    active_adapters = [a for a in adapter_list if a.configured and
                                       (not accounts or a.status()["state"] == "connected")]

                    if not active_adapters:
                        if accounts:
                            corr = record_event(
                                "device.resolve", None, dev_id, "error", 404,
                                error_code="not_found", detail="Нет подключённых источников скачивания",
                            )
                            return err(404, "not_found", "Нет подключённых источников скачивания", corr_id=corr, reason="no_download_source")
                        corr = record_event(
                            "device.resolve", None, dev_id, "error", 503,
                            error_code="service_unavailable", detail="Аккаунт не подключён",
                        )
                        return err(503, "service_unavailable", "Аккаунт не подключён", corr_id=corr)

                    identity = _resolve_identity(query)
                    results: list = []
                    if len(active_adapters) == 1:
                        results = [(active_adapters[0], _resolve_one_source(active_adapters[0], query, trust_scope, identity))]
                    else:
                        pool = ThreadPoolExecutor(max_workers=min(4, len(active_adapters)))
                        futures = [pool.submit(_resolve_one_source, a, query, trust_scope, identity)
                                   for a in active_adapters]
                        try:
                            wait(futures, timeout=RESOLVE_TOTAL_BUDGET_S)
                            for adapter, future in zip(active_adapters, futures):
                                if future.done():
                                    try:
                                        outcome = future.result()
                                    except Exception:
                                        outcome = ResolveOutcome(ok=False, http_status=503,
                                                                 error_code="upstream_unavailable", source_id=adapter.id)
                                else:
                                    outcome = ResolveOutcome(ok=False, http_status=504,
                                                             error_code="upstream_timeout", source_id=adapter.id)
                                results.append((adapter, outcome))
                        finally:
                            pool.shutdown(wait=False, cancel_futures=True)

                    success = [(a, r) for a, r in results if r.ok]
                    if success:
                        res = success[0][1]
                        streaming = bool(res.media_url or res.dash)
                        grant = auth_store.issue_grant(
                            device_id=dev_id,
                            source_id=res.source_id,
                            track_key=res.track_key,
                            fmt=res.fmt,
                            content_type=res.content_type,
                            data_bytes=res.media_bytes,
                            media_path=getattr(res, "media_path", None),
                            media_sha256=getattr(res, "media_sha256", ""),
                            visibility=getattr(res, "visibility", "private"),
                            media_url=res.media_url,
                            upstream_host_suffixes=getattr(res, "upstream_host_suffixes", ()),
                            upstream_headers=getattr(res, "upstream_headers", {}),
                            upstream_expires_at=getattr(res, "upstream_expires_at", None),
                            size=getattr(res, "size", 0),
                            dash=getattr(res, "dash", None),
                            decrypt=getattr(res, "decrypt", None),
                            ttl_s=900 if streaming else 120,
                            max_uses=512 if res.dash else (64 if res.media_url else None),
                        )
                        corr = record_event("device.resolve", res.source_id, dev_id, "ok", 200)
                        payload = {
                            "correlation_id": corr,
                            "source_id": res.source_id,
                            "provider": "Orpheus" if accounts else res.provider,
                            "format": res.fmt,
                            "bit_depth": res.bit_depth,
                            "sample_rate": res.sample_rate,
                            "bitrate": res.bitrate or None,
                            "duration_ms": res.duration_ms,
                            "version": res.version,
                            "isrc_matched": res.isrc_matched,
                            "grant_id": grant["grant_id"],
                            "grant_url": grant["grant_url"],
                            "expires_in": grant["expires_in"],
                        }
                        if getattr(res, "quality_id", ""):
                            payload["quality"] = res.quality_id
                        return send_json(200, payload)

                    best_outcome = None
                    for _adapter, r in results:
                        if best_outcome is None or _outcome_priority(r) > _outcome_priority(best_outcome):
                            best_outcome = r
                    if best_outcome is None:
                        best_outcome = ResolveOutcome(ok=False, http_status=503, error_code="service_unavailable")
                    corr = record_event(
                        "device.resolve",
                        best_outcome.source_id,
                        dev_id,
                        "error",
                        best_outcome.http_status,
                        error_code=best_outcome.error_code,
                        detail=best_outcome.detail,
                        retry_after=best_outcome.retry_after,
                    )
                    return err(
                        best_outcome.http_status,
                        best_outcome.error_code,
                        best_outcome.detail,
                        corr_id=corr,
                        retry_after=best_outcome.retry_after,
                        reason=getattr(best_outcome, "reason", "") or "",
                    )
                finally:
                    auth_store.release_request_slot(device_key, source_id=None)

            return err(404, "not_found")

        return err(404, "not_found")

    return app


def restricted(app, *, public):
    """Never let the public listener dispatch an owner or browser callback request."""
    def handle(env, start_response):
        route = env.get("PATH_INFO", "")
        if route == "/health" or (route.startswith("/v1/") if public else
                                 route.startswith("/owner/") or route == "/oauth/callback"):
            return app(env, start_response)
        start_response("404 Not Found", [("Content-Length", "0"), ("Cache-Control", "no-store")])
        return []
    return handle


if __name__ == "__main__":
    from waitress import create_server
    from accounts import Accounts

    tok_path = CONFIG / "owner-token-hash"
    owner_hash = tok_path.read_text(encoding="utf-8").strip() if tok_path.exists() else ""
    store = AuthStore(
        owner_token_hash=owner_hash,
        state_path=STATE_DIR / "devices.json",
        download_quotas_enabled=os.environ.get("ORPHEUS_SOURCES_DOWNLOAD_QUOTAS") == "1",
    )
    accounts = Accounts(STATE_DIR, CONFIG / "providers.json", Path("/srv/orpheus-library"))
    updates_store = AppUpdateStore(RELEASES_DIR)
    application = create_app(store, adapters=[], accounts=accounts, updates_store=updates_store)
    owner_options = build_waitress_options(threads=8)
    device_options = build_waitress_options(threads=32)
    # Separate event maps, shared process for one-use pairing and revocation.
    owner = create_server(restricted(application, public=False), map={}, port=19188, **owner_options)
    device = create_server(restricted(application, public=True), map={}, port=19189, **device_options)
    threading.Thread(target=owner.run, daemon=True, name="owner").start()
    device.run()
