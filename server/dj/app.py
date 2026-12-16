"""Orpheus DJ. Read-only ListenBrainz metadata gateway. No user history or arbitrary URLs."""
import hashlib
import http.client
import json
import math
import re
import secrets
import threading
import time
from collections import OrderedDict, deque
from http import HTTPStatus
from pathlib import Path
from urllib.parse import urlencode

HOST = "api.listenbrainz.org"
MAX_BODY = 16384
UUID = re.compile(r"[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}", re.I)
CONFIG = Path("/etc/orpheus-dj")


def request_lb(method, path, payload, token):
    headers = {"User-Agent": "OrpheusDJ/0.1 (private music metadata client)",
               "Accept": "application/json"}
    if token:
        headers["Authorization"] = "Token " + token
    data = None
    if method == "GET":
        path += "?" + urlencode(payload)
    else:
        data = json.dumps(payload).encode()
        headers["Content-Type"] = "application/json"
    conn = http.client.HTTPSConnection(HOST, timeout=5)
    try:
        conn.request(method, path, data, headers)
        res = conn.getresponse()
        raw = res.read(262145)
        if len(raw) > 262144:
            raise ValueError("large response")
        return res.status, json.loads(raw) if res.status == 200 else None, dict(res.getheaders())
    finally:
        conn.close()


def validate(route, payload):
    if not isinstance(payload, dict):
        raise ValueError
    if route == "/v1/popularity":
        ids = payload.get("recording_mbids")
        if (set(payload) != {"recording_mbids"} or not isinstance(ids, list)
                or not 1 <= len(ids) <= 50
                or any(not isinstance(i, str) or not UUID.fullmatch(i) for i in ids)):
            raise ValueError
        return {"recording_mbids": [i.lower() for i in ids]}
    required = {"artist_name", "recording_name"}
    if not required <= payload.keys() <= required | {"release_name"}:
        raise ValueError
    if any(not isinstance(v, str) or not v.strip() or not v.isprintable()
           or len(v) > 200 for v in payload.values()):
        raise ValueError
    if sum(map(len, payload.values())) > 450:
        raise ValueError
    return {k: v.strip() for k, v in payload.items()}


def normalized(route, data, payload):
    if route == "/v1/lookup":
        if data in ({}, None):
            return {"recording_mbid": None}
        if not isinstance(data, dict):
            raise ValueError
        mbid = data.get("recording_mbid")
        if mbid is None:
            return {"recording_mbid": None}
        if not isinstance(mbid, str) or not UUID.fullmatch(mbid):
            raise ValueError
        return {k: data[k] for k in ("recording_mbid", "recording_name", "artist_credit_name",
                                     "release_mbid", "release_name") if isinstance(data.get(k), str)}
    if not isinstance(data, list):
        raise ValueError
    values = {}
    for item in data:
        if not isinstance(item, dict) or not isinstance(item.get("recording_mbid"), str):
            raise ValueError
        values[item["recording_mbid"].lower()] = item
    items = []
    for mid in payload["recording_mbids"]:
        row = {"recording_mbid": mid}
        for field in ("total_user_count", "total_listen_count"):
            value = values.get(mid, {}).get(field)
            if value is not None and (type(value) is not int or value < 0):
                raise ValueError
            row[field] = value
        items.append(row)
    return {"items": items}


def create_app(keys, token="", upstream=request_lb, clock=time.monotonic, auto_enroll=False):
    cache = OrderedDict()
    limits = {}
    lock = threading.Lock()
    upstream_ready = threading.Condition()
    in_flight = set()
    blocked_until = 0
    sessions = OrderedDict()
    issued = deque()
    minute, day = deque(), deque()

    def expire(now):
        while sessions and next(iter(sessions.values())) <= now:
            old, _ = sessions.popitem(last=False)
            limits.pop(old, None)
        while issued and issued[0] <= now - 60:
            issued.popleft()

    def app(env, start_response):
        nonlocal blocked_until

        def send(status, body, extra=()):
            data = json.dumps(body, ensure_ascii=False).encode()
            headers = [("Content-Type", "application/json; charset=utf-8"),
                       ("Content-Length", str(len(data))), ("Cache-Control", "no-store"),
                       ("X-Content-Type-Options", "nosniff")]
            start_response(str(status) + " " + HTTPStatus(status).phrase, headers + list(extra))
            return [data]

        def error(status, msg, retry=0):
            return send(status, {"error": msg}, [("Retry-After", str(retry))] if retry else [])

        method, route = env.get("REQUEST_METHOD"), env.get("PATH_INFO")
        if method == "GET" and route == "/health":
            return send(200, {"ok": True, "lookup": bool(token), "service": "orpheus-dj"})
        # No personal data, no shared secret in the APK. Anonymous sessions
        # are quotas, not proof that the caller is a particular app or person.
        if route == "/v1/session" and auto_enroll:
            if method != "POST":
                return error(405, "post_required")
            if env.get("CONTENT_LENGTH") not in (None, "", "0") or env.get("QUERY_STRING"):
                return error(400, "empty_body_required")
            with lock:
                now = clock()
                expire(now)
                if len(issued) >= 12 or len(sessions) >= 512:
                    return error(429, "session_limit", 60)
                value = secrets.token_urlsafe(32)
                sessions[hashlib.sha256(value.encode()).hexdigest()] = now + 3600
                issued.append(now)
            return send(200, {"access_token": value, "expires_in": 3600})
        auth = env.get("HTTP_AUTHORIZATION", "")
        if not re.fullmatch(r"Bearer [A-Za-z0-9_-]{32,100}", auth):
            return error(401, "unauthorized")
        client = hashlib.sha256(auth[7:].encode()).hexdigest()
        with lock:
            expire(clock())
            if client not in keys and client not in sessions:
                return error(401, "unauthorized")
        if route not in ("/v1/lookup", "/v1/popularity"):
            return error(404, "not_found")
        if method != "POST":
            return error(405, "post_required")
        if env.get("CONTENT_TYPE", "").split(";")[0].strip().lower() != "application/json":
            return error(415, "json_required")
        try:
            length = int(env.get("CONTENT_LENGTH") or "0")
            if length > MAX_BODY:
                return error(413, "body_too_large")
            if length <= 0:
                return error(400, "bad_request")
            payload = validate(route, json.loads(env["wsgi.input"].read(length).decode()))
        except (ValueError, RecursionError):
            return error(400, "bad_request")
        lookup = route == "/v1/lookup"
        if lookup and not token:
            return error(503, "lookup_unconfigured")
        with lock:
            now = clock()
            recent = limits.setdefault(client, deque())
            while recent and recent[0] <= now - 60:
                recent.popleft()
            if len(recent) >= 30:
                return error(429, "client_limit", 60)
            recent.append(now)

        fingerprint = hashlib.sha256(json.dumps(payload, sort_keys=True).encode()).digest()
        key = (route, fingerprint)
        # Only protect metadata. A slow lookup must not block a cache hit.
        with upstream_ready:
            if key in cache and cache[key][0] > clock():
                cache.move_to_end(key)
                return send(200, cache[key][1])
            if not upstream_ready.wait_for(
                lambda: key not in in_flight and len(in_flight) < 2, timeout=6
            ):
                return error(503, "busy", 3)
            now = clock()
            if key in cache and cache[key][0] > now:
                cache.move_to_end(key)
                return send(200, cache[key][1])
            if now < blocked_until:
                return error(429, "upstream_limit", int(blocked_until - now) + 1)
            # Hard limits on calls leaving this process, across all sessions.
            for bucket, window, cap in ((minute, 60, 30), (day, 86400, 1500)):
                while bucket and bucket[0] <= now - window:
                    bucket.popleft()
                if len(bucket) >= cap:
                    return error(429, "shared_limit", math.ceil(bucket[0]+window-now))
            minute.append(now)
            day.append(now)
            in_flight.add(key)
        try:
            verb, path = ("GET", "/1/metadata/lookup/") if lookup else ("POST", "/1/popularity/recording")
            try:
                status, result, raw_headers = upstream(verb, path, payload, token if lookup else "")
                headers = {k.lower(): str(v) for k, v in raw_headers.items()}
                if status == 429 or headers.get("x-ratelimit-remaining") == "0":
                    seconds = headers.get("x-ratelimit-reset-in", headers.get("retry-after", "60"))
                    delay = max(1, math.ceil(float(seconds)))
                    with upstream_ready:
                        blocked_until = max(blocked_until, clock() + delay)
                if status == 429:
                    return error(429, "upstream_limit", delay)
                if status in (401, 403):
                    return error(503, "upstream_auth")
                if status != 200:
                    return error(502, "upstream_unavailable")
                result = normalized(route, result, payload)
                json.dumps(result, ensure_ascii=False).encode()
            except (OSError, ValueError, RecursionError, OverflowError, http.client.HTTPException):
                return error(502, "upstream_unavailable")
            ttl = 900 if lookup and not result.get("recording_mbid") else 21600
            with upstream_ready:
                cache[key] = (clock() + ttl, result)
                if len(cache) > 512:
                    cache.popitem(last=False)
            return send(200, result)
        finally:
            with upstream_ready:
                in_flight.remove(key)
                upstream_ready.notify_all()

    return app


if __name__ == "__main__":
    from waitress import serve
    allowed = set(json.loads((CONFIG / "clients.json").read_text()).values())
    path = CONFIG / "listenbrainz-token"
    secret = path.read_text().strip() if path.exists() else ""
    serve(create_app(allowed, secret, auto_enroll=(CONFIG / "enable-sessions").exists()), host="127.0.0.1", port=19187, threads=4,
          channel_timeout=12, cleanup_interval=5, connection_limit=40, max_request_header_size=8192,
          max_request_body_size=MAX_BODY, expose_tracebacks=False, clear_untrusted_proxy_headers=True)
