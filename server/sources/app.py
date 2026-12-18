"""Orpheus Server Source Gateway. Isolated from Hermes and orpheus-dj."""
import json
import math
import os
import re
import secrets
import threading
import time
from collections import Counter, deque
from http import HTTPStatus
from pathlib import Path

from adapters import TestSourceAdapter, UnconnectedPlaceholderAdapter
from auth import AuthStore

VERSION = "0.1.0"
MAX_BODY = 16384
CONFIG = Path("/etc/orpheus-sources")
STATE_DIR = Path(os.environ.get("ORPHEUS_SOURCES_STATE_DIR", "/var/lib/orpheus-sources"))
FORBIDDEN_URL_KEYS = {"url", "target_url", "fetch_url", "media_url", "download_url", "stream_url"}
VALID_QUALITIES = {"hi-res", "cd", "small", "flac", "lossy", "aac320"}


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


def create_app(auth_store: AuthStore, adapters=None, clock=time.time):
    if adapters is None:
        adapters = [
            TestSourceAdapter(clock=clock),
            UnconnectedPlaceholderAdapter("qobuz_account", "Qobuz", "lossless"),
            UnconnectedPlaceholderAdapter("tidal_account", "Tidal", "lossless"),
        ]
    adapter_list = list(adapters)
    adapter_map = {a.id: a for a in adapter_list}

    started_at = clock()
    tel_lock = threading.Lock()
    events = deque(maxlen=200)
    error_history = deque()  # (ts, error_code)

    def record_event(kind: str, source_id: str | None, device_id: str | None, outcome: str, http_status: int, error_code: str = "", detail: str = "") -> str:
        corr_id = "src_" + secrets.token_hex(6)
        now = clock()
        row = {
            "id": corr_id,
            "ts": now,
            "kind": kind,
            "source_id": source_id,
            "device_id": device_id,
            "outcome": outcome,
            "http_status": http_status,
            "error_code": error_code or None,
            "detail": (detail or "")[:160] or None,
        }
        with tel_lock:
            events.appendleft(row)
            if error_code:
                error_history.append((now, error_code))
            cutoff = now - 86400
            while error_history and error_history[0][0] <= cutoff:
                error_history.popleft()
        return corr_id

    def error_counters() -> tuple[dict, dict]:
        now = clock()
        c1h = Counter()
        c24h = Counter()
        with tel_lock:
            cutoff_24h = now - 86400
            while error_history and error_history[0][0] <= cutoff_24h:
                error_history.popleft()
            cutoff_1h = now - 3600
            for ts, code in error_history:
                c24h[code] += 1
                if ts > cutoff_1h:
                    c1h[code] += 1
        return dict(c1h), dict(c24h)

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

        def err(status: int, code: str, detail: str = "", corr_id: str = "", retry_after: int = 0):
            body = {"error": code}
            if detail:
                body["detail"] = detail
            if corr_id:
                body["correlation_id"] = corr_id
            if retry_after > 0:
                body["retry_after"] = retry_after
            extra = [("Retry-After", str(retry_after))] if retry_after > 0 else []
            return send_json(status, body, extra)

        def read_json(required: bool = False):
            try:
                length = int(env.get("CONTENT_LENGTH") or "0")
            except ValueError:
                return None, err(400, "bad_request")
            if length < 0:
                return None, err(400, "bad_request")
            if length > MAX_BODY:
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

        if method == "GET" and route == "/health":
            return send_json(200, {"ok": True, "service": "orpheus-sources", "version": VERSION})

        # ── Owner API (/owner/...) ──────────────────────────────────────────────
        if route.startswith("/owner/"):
            tok = bearer_token()
            if not auth_store.verify_owner(tok):
                return err(401, "owner_unauthorized")

            if method == "GET" and route == "/owner/status":
                c1h, c24h = error_counters()
                statuses = [a.status() for a in adapter_list]
                active_sources = sum(1 for s in statuses if s["state"] == "connected")
                return send_json(200, {
                    "version": VERSION,
                    "uptime_s": max(0, int(clock() - started_at)),
                    "active_sources": active_sources,
                    "sources_total": len(statuses),
                    "device_count": auth_store.active_device_count(),
                    "errors_1h": c1h,
                    "errors_24h": c24h,
                })

            if method == "GET" and route == "/owner/sources":
                return send_json(200, {"sources": [a.status() for a in adapter_list]})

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
                    return send_json(200, {"source": adapter.status(), "check": res, "correlation_id": corr})

                if action == "disconnect":
                    st = adapter.disconnect()
                    corr = record_event("source.disconnect", src_id, None, "ok", 200)
                    return send_json(200, {"source": st, "correlation_id": corr})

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

            return err(404, "not_found")

        # ── Device API (/v1/...) ────────────────────────────────────────────────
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
                return err(429, "pair_rate_limit", retry_after=60)
            if not claimed:
                record_event("device.pair_failed", None, None, "error", 401, error_code="invalid_pair_code")
                return err(401, "invalid_pair_code")
            record_event("device.paired", None, claimed["device_id"], "ok", 200)
            return send_json(200, claimed)

        if route.startswith("/v1/"):
            tok = bearer_token()
            device, auth_err = auth_store.authenticate_device(tok)
            if auth_err:
                return err(401, auth_err)
            dev_id = device["device_id"]

            if method == "GET" and route == "/v1/status":
                sources_summary = []
                for a in adapter_list:
                    st = a.status()
                    sources_summary.append({
                        "id": st["id"],
                        "label": st["label"],
                        "state": st["state"],
                        "state_label": st["state_label"],
                        "capabilities": st["capabilities"],
                    })
                return send_json(200, {
                    "ok": True,
                    "device_id": dev_id,
                    "label": device["label"],
                    "sources": sources_summary,
                })

            m_grant = re.fullmatch(r"/v1/grants/([A-Za-z0-9_-]+)", route)
            if method == "GET" and m_grant:
                grant, status_code, g_err = auth_store.consume_grant(m_grant.group(1), dev_id)
                if g_err:
                    return err(status_code, g_err)
                return send_bytes(200, grant["content_type"], grant["data_bytes"])

            if route == "/v1/resolve":
                if method != "POST":
                    return err(405, "post_required")
                body, bad = read_json(required=True)
                if bad:
                    return bad
                query, val_err = _validate_resolve_payload(body)
                if val_err:
                    return err(400, val_err)

                cap_err = auth_store.try_acquire_device_slot(dev_id)
                if cap_err:
                    corr = record_event("device.resolve", None, dev_id, "error", 429, error_code=cap_err)
                    return err(429, cap_err, "Слишком много запросов с устройства", corr_id=corr, retry_after=15)

                try:
                    # Try configured active sources in priority order; retain highest-severity failure if all miss.
                    def _outcome_priority(outcome) -> int:
                        if outcome.http_status in (429, 401, 403) or outcome.http_status >= 500:
                            return 3
                        if outcome.http_status in (409, 422):
                            return 2
                        return 1

                    best_outcome = None
                    active_adapters = [a for a in adapter_list if a.configured]
                    for a in active_adapters:
                        res = a.resolve(query)
                        if res.ok:
                            grant = auth_store.issue_grant(
                                device_id=dev_id,
                                source_id=res.source_id,
                                track_key=res.track_key,
                                fmt=res.fmt,
                                content_type=res.content_type,
                                data_bytes=res.media_bytes,
                                ttl_s=120,
                            )
                            corr = record_event("device.resolve", res.source_id, dev_id, "ok", 200)
                            return send_json(200, {
                                "correlation_id": corr,
                                "source_id": res.source_id,
                                "provider": res.provider,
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
                            })
                        if best_outcome is None or _outcome_priority(res) > _outcome_priority(best_outcome):
                            best_outcome = res

                    if best_outcome is None:
                        corr = record_event("device.resolve", None, dev_id, "error", 503, error_code="not_connected", detail="Аккаунт не подключён")
                        return err(503, "not_connected", "Аккаунт не подключён", corr_id=corr)

                    corr = record_event(
                        "device.resolve",
                        best_outcome.source_id,
                        dev_id,
                        "error",
                        best_outcome.http_status,
                        error_code=best_outcome.error_code,
                        detail=best_outcome.detail,
                    )
                    return err(
                        best_outcome.http_status,
                        best_outcome.error_code,
                        best_outcome.detail,
                        corr_id=corr,
                        retry_after=best_outcome.retry_after,
                    )
                finally:
                    auth_store.release_device_slot(dev_id)

            return err(404, "not_found")

        return err(404, "not_found")

    return app


if __name__ == "__main__":
    from waitress import serve

    tok_path = CONFIG / "owner-token-hash"
    owner_hash = tok_path.read_text(encoding="utf-8").strip() if tok_path.exists() else ""
    store = AuthStore(owner_token_hash=owner_hash, state_path=STATE_DIR / "devices.json")
    adapters = [
        UnconnectedPlaceholderAdapter("qobuz_account", "Qobuz", "lossless"),
        UnconnectedPlaceholderAdapter("tidal_account", "Tidal", "lossless"),
    ]
    if (CONFIG / "enable-test-source").exists() or os.environ.get("ORPHEUS_SOURCES_TEST_ADAPTER") == "1":
        adapters.insert(0, TestSourceAdapter())
    serve(
        create_app(store, adapters=adapters),
        host="127.0.0.1",
        port=19188,
        threads=4,
        channel_timeout=12,
        cleanup_interval=5,
        connection_limit=40,
        max_request_header_size=8192,
        max_request_body_size=MAX_BODY,
        expose_tracebacks=False,
        clear_untrusted_proxy_headers=True,
    )
