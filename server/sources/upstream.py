"""Server-side streaming proxy helpers for remote sources (Qobuz/TIDAL).

The upstream URL and its headers never leave the server: adapters fill ResolveOutcome
with them, the grant keeps them in memory, and /v1/grants/<id> relays the bytes.
"""
from __future__ import annotations

import ipaddress
import re
import socket
import ssl
import urllib.error
import urllib.request
from urllib.parse import urljoin, urlsplit

CHUNK = 64 * 1024
MAX_REDIRECTS = 3
MAX_STREAM_BYTES = 400 * 1024 * 1024
_RANGE_HEADER_RE = re.compile(r"^bytes=(\d{0,18})-(\d{0,18})$")
_REDIRECT_CODES = (301, 302, 303, 307, 308)

# Headers the proxy itself must never forward from a client / to an upstream.
_FORBIDDEN_UPSTREAM_HEADERS = {
    "host", "cookie", "authorization", "proxy-authorization", "connection",
    "content-length", "transfer-encoding", "upgrade", "accept-encoding",
    "x-forwarded-for", "x-forwarded-host",
}


class UpstreamError(Exception):
    """Raised when an upstream request cannot be made safely."""

    def __init__(self, code: str = "upstream_unavailable", detail: str = ""):
        super().__init__(detail or code)
        self.code = code
        self.detail = detail


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def _default_resolve(host: str, port: int):
    return socket.getaddrinfo(host, port, type=socket.SOCK_STREAM)


def host_allowed(host: str, suffixes) -> bool:
    host = (host or "").lower().rstrip(".")
    if not host:
        return False
    for suffix in suffixes or ():
        s = str(suffix).lower().strip()
        if not s:
            continue
        s = s.lstrip(".")
        if host == s or host.endswith("." + s):
            return True
    return False


def validate_url(url: str, suffixes, resolve=None) -> str:
    """Return the URL if it is https, on an allowed host, and not a private address."""
    if not isinstance(url, str) or not url or len(url) > 4096:
        raise UpstreamError("upstream_unavailable")
    try:
        parts = urlsplit(url)
        port = parts.port or 443
    except ValueError:
        raise UpstreamError("upstream_unavailable")
    if parts.scheme != "https" or not parts.hostname:
        raise UpstreamError("upstream_unavailable")
    if parts.username or parts.password:
        raise UpstreamError("upstream_unavailable")
    if not host_allowed(parts.hostname, suffixes):
        raise UpstreamError("upstream_unavailable")
    resolve = resolve or _default_resolve
    try:
        infos = resolve(parts.hostname, port)
    except OSError:
        raise UpstreamError("upstream_unavailable")
    for info in infos or ():
        try:
            ip = ipaddress.ip_address(info[4][0])
        except (ValueError, IndexError, TypeError):
            raise UpstreamError("upstream_unavailable")
        if (ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_reserved
                or ip.is_multicast or ip.is_unspecified):
            raise UpstreamError("upstream_unavailable")
    return url


def clean_upstream_headers(headers) -> dict:
    out = {}
    for k, v in (headers or {}).items():
        if not isinstance(k, str) or not isinstance(v, str):
            continue
        key = k.strip()
        if not key or key.lower() in _FORBIDDEN_UPSTREAM_HEADERS:
            continue
        if any(c in key for c in "\r\n:") or any(c in v for c in "\r\n"):
            continue
        if len(key) > 64 or len(v) > 2000:
            continue
        out[key] = v
    return out


def normalize_range(value) -> str:
    """Only a single bytes= start-end range is passed through to the upstream."""
    if not isinstance(value, str):
        return ""
    value = value.strip()
    if not _RANGE_HEADER_RE.fullmatch(value):
        return ""
    return value


class UpstreamResponse:
    def __init__(self, response, final_url: str):
        self._response = response
        self.final_url = final_url
        self.status = getattr(response, "status", None) or response.getcode()
        self.headers = response.headers

    def header(self, name: str, default: str = "") -> str:
        try:
            return self.headers.get(name, default) or default
        except Exception:
            return default

    def read(self, size: int = CHUNK) -> bytes:
        return self._response.read(size)

    def close(self) -> None:
        try:
            self._response.close()
        except Exception:
            pass


def open_stream(url: str, suffixes, headers=None, range_header: str = "",
                timeout: float = 20.0, resolve=None, max_redirects: int = MAX_REDIRECTS) -> UpstreamResponse:
    """Open a GET to an allow-listed https upstream, following validated redirects."""
    current = validate_url(url, suffixes, resolve=resolve)
    extra = clean_upstream_headers(headers)
    rng = normalize_range(range_header)
    context = ssl.create_default_context()
    opener = urllib.request.build_opener(_NoRedirect, urllib.request.HTTPSHandler(context=context))
    for attempt in range(max_redirects + 1):
        request_headers = dict(extra)
        request_headers.setdefault("User-Agent", "OrpheusMonitor/1.0")
        if rng:
            request_headers["Range"] = rng
        request = urllib.request.Request(current, headers=request_headers, method="GET")
        try:
            response = opener.open(request, timeout=timeout)
            return UpstreamResponse(response, current)
        except urllib.error.HTTPError as exc:
            code = exc.code
            if code in _REDIRECT_CODES:
                location = exc.headers.get("Location", "") if exc.headers else ""
                try:
                    exc.close()
                except Exception:
                    pass
                if not location or attempt >= max_redirects:
                    raise UpstreamError("upstream_unavailable")
                current = validate_url(urljoin(current, location), suffixes, resolve=resolve)
                continue
            if code == 416:
                raise UpstreamError("range_not_satisfiable")
            if code in (401, 403, 404, 410):
                raise UpstreamError("upstream_unavailable", f"upstream http {code}")
            if code == 429:
                raise UpstreamError("rate_limited")
            raise UpstreamError("upstream_unavailable", f"upstream http {code}")
        except (urllib.error.URLError, TimeoutError, socket.timeout, OSError, ssl.SSLError):
            raise UpstreamError("upstream_timeout" if attempt == 0 else "upstream_unavailable")
    raise UpstreamError("upstream_unavailable")


def content_length(response: UpstreamResponse) -> int:
    try:
        raw = response.header("Content-Length", "0")
        value = int(raw)
        return value if 0 <= value <= MAX_STREAM_BYTES else 0
    except (TypeError, ValueError):
        return 0
