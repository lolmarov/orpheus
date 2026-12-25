"""Server-side Deezer account: owner browser login (ARL), catalog search and encrypted stream relay.

Secrets stay on the server: the owner signs in on deezer.com inside Orpheus Monitor,
the gateway stores only the ARL cookie and an e-mail mask. The upstream CDN URL and ARL
never reach a phone; BF_CBC_STRIPE chunks are decrypted on the fly during streaming.
"""
from __future__ import annotations

import datetime
import hashlib
import http.cookiejar
import json
import os
import re
import secrets
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import warnings
from pathlib import Path

from adapters import ResolveOutcome, SourceAdapter

DEEZER_API = "https://api.deezer.com"
DEEZER_GW = "https://www.deezer.com/ajax/gw-light.php"
DEEZER_MEDIA = "https://media.deezer.com/v1/get_url"
STREAM_HOST_SUFFIXES = ("dzcdn.net", "deezer.com")

STRIPE_SIZE = 2048
_BF_SECRET = b"g4el58wc0zvf9na1"
_BF_IV = b"\x00\x01\x02\x03\x04\x05\x06\x07"

# Deezer ARL session cookies are long-lived; this rolling window is informational
# and refreshed on every successful check() until Deezer actually rejects the ARL.
STATE_TTL_S = 30 * 24 * 3600
OP_TTL_S = 600
MAX_PENDING_OPS = 8
MAX_RESPONSE_BYTES = 2 * 1024 * 1024
HTTP_TIMEOUT_S = 12.0
DURATION_NEAR_SHORT_MS = 6000
DURATION_NEAR_LONG_MS = 12000
DURATION_WIDE_MS = 45000
MAX_CANDIDATES = 3
STREAM_LINK_TTL_S = 6 * 3600

_VERSION_MODIFIERS = (
    "live", "acoustic", "instrumental", "karaoke", "remix", "demo",
    "radio edit", "edit", "extended", "slowed", "sped up", "acapella",
    "a cappella", "cover", "orchestral", "unplugged",
)

_SOURCE_ID_RE = re.compile(r"[a-z0-9_]{1,64}")
_ARL_RE = re.compile(r"^[A-Za-z0-9]{64,512}$")

_MSG_NOT_CONNECTED = "Аккаунт Deezer не подключён"
_MSG_SESSION_EXPIRED = "Сессия Deezer истекла — войдите снова"
_MSG_BAD_ARL = "Не удалось получить сессию Deezer — войдите на сайте и повторите"
_MSG_STORAGE = "Не удалось сохранить сессию Deezer"
_MSG_OPERATION_GONE = "Операция входа истекла — начните заново"
_MSG_LOGIN_DISABLED = "Вход в Deezer выполняется через встроенный браузер"

_USER_AGENT = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)


def _load_blowfish():
    with warnings.catch_warnings():
        warnings.simplefilter("ignore")
        try:
            from cryptography.hazmat.decrepit.ciphers.algorithms import Blowfish
            return Blowfish
        except ImportError:
            from cryptography.hazmat.primitives.ciphers.algorithms import Blowfish
            return Blowfish


def deezer_blowfish_key(track_id: str | int) -> bytes:
    """Derive the 16-byte BF_CBC_STRIPE key for a Deezer track id."""
    digest = hashlib.md5(str(track_id).encode("ascii")).hexdigest()
    return bytes(ord(digest[i]) ^ ord(digest[i + 16]) ^ _BF_SECRET[i] for i in range(16))


def deezer_decrypt_stripe(stripe: bytes, key: bytes, block_index: int) -> bytes:
    """Decrypt a single 2048-byte stripe when block_index % 3 == 0; pass others through."""
    if len(stripe) < STRIPE_SIZE or block_index % 3 != 0:
        return stripe
    from cryptography.hazmat.primitives.ciphers import Cipher, modes
    blowfish_cls = _load_blowfish()
    with warnings.catch_warnings():
        warnings.simplefilter("ignore")
        cipher = Cipher(blowfish_cls(key), modes.CBC(_BF_IV))
        decryptor = cipher.decryptor()
        return decryptor.update(stripe) + decryptor.finalize()


def align_deezer_range(range_header: str) -> tuple[str, int, int | None, int | None]:
    """Align an HTTP Range header down to a 2048-byte stripe boundary for streaming decrypt.

    Returns (upstream_range, trim_prefix, requested_start, requested_end).
    """
    if not range_header:
        return "", 0, None, None
    m = re.fullmatch(r"bytes=(\d{0,18})-(\d{0,18})", range_header.strip())
    if not m:
        return "", 0, None, None
    start_s, end_s = m.group(1), m.group(2)
    if not start_s:
        # Suffix range (-N) requires knowing total length ahead of time; stream whole file safely.
        return "", 0, None, None
    req_start = int(start_s)
    req_end = int(end_s) if end_s else None
    if req_end is not None and req_end < req_start:
        return "", 0, None, None
    aligned_start = (req_start // STRIPE_SIZE) * STRIPE_SIZE
    trim_prefix = req_start - aligned_start
    up_range = f"bytes={aligned_start}-{req_end}" if req_end is not None else f"bytes={aligned_start}-"
    return up_range, trim_prefix, req_start, req_end


class DeezerDecryptStream:
    """Wrap an upstream byte reader and decrypt Deezer BF_CBC_STRIPE chunks on the fly."""

    def __init__(self, source, track_id: str | int, *, start_byte: int = 0, trim_prefix: int = 0):
        self._source = source
        self._key = deezer_blowfish_key(track_id)
        self._block_index = max(0, start_byte // STRIPE_SIZE)
        self._trim_remaining = max(0, int(trim_prefix))
        self._buf = bytearray()
        self._out = bytearray()
        self._eof = False
        self._closed = False

    def read(self, size: int = 64 * 1024) -> bytes:
        if self._closed or size <= 0:
            return b""
        while len(self._out) < size and not self._eof:
            raw = self._source.read(max(STRIPE_SIZE * 16, size))
            if not raw:
                self._eof = True
                break
            self._buf.extend(raw)
            while len(self._buf) >= STRIPE_SIZE:
                stripe = bytes(self._buf[:STRIPE_SIZE])
                del self._buf[:STRIPE_SIZE]
                plain = deezer_decrypt_stripe(stripe, self._key, self._block_index)
                self._block_index += 1
                self._append_trimmed(self._out, plain)
        if self._eof and self._buf:
            tail = bytes(self._buf)
            self._buf.clear()
            self._append_trimmed(self._out, tail)
        if not self._out:
            return b""
        chunk = bytes(self._out[:size])
        del self._out[:size]
        return chunk

    def _append_trimmed(self, target: bytearray, data: bytes) -> None:
        if self._trim_remaining > 0:
            if len(data) <= self._trim_remaining:
                self._trim_remaining -= len(data)
                return
            data = data[self._trim_remaining:]
            self._trim_remaining = 0
        target.extend(data)

    def close(self) -> None:
        if self._closed:
            return
        self._closed = True
        src = self._source
        self._source = None
        if src is not None:
            try:
                src.close()
            except Exception:
                pass


def _mask_email(email: str) -> str:
    if not isinstance(email, str) or "@" not in email:
        return "Deezer"
    local, _, domain = email.partition("@")
    head = local[:1] or "*"
    return f"{head}{'*' * max(3, min(8, len(local)))}@{domain}"


def _default_http(method: str, url: str, headers=None, body=None, timeout: float = HTTP_TIMEOUT_S):
    hdrs = {"User-Agent": _USER_AGENT}
    hdrs.update(dict(headers or {}))
    request = urllib.request.Request(url, data=body, headers=hdrs, method=method)
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return response.status, response.read(MAX_RESPONSE_BYTES)
    except urllib.error.HTTPError as exc:
        try:
            payload = exc.read(MAX_RESPONSE_BYTES)
        except Exception:
            payload = b""
        return exc.code, payload or b""
    except Exception:
        return 0, b""


def _json_body(raw) -> dict | None:
    if not isinstance(raw, (bytes, bytearray)) or not raw:
        return None
    try:
        obj = json.loads(bytes(raw).decode("utf-8"))
    except (ValueError, UnicodeError, RecursionError):
        return None
    return obj if isinstance(obj, dict) else None


def _norm(value: str) -> str:
    return re.sub(r"[^\w\s]", " ", (value or "").lower(), flags=re.UNICODE).replace("_", " ").strip()


def _collapse(value: str) -> str:
    return re.sub(r"\s+", " ", _norm(value)).strip()


def _core_title(value: str) -> str:
    text = str(value or "")
    text = re.sub(r"\((?:feat|ft)\.?[^)]*\)", " ", text, flags=re.IGNORECASE)
    text = re.sub(r"\[(?:feat|ft)\.?[^\]]*\]", " ", text, flags=re.IGNORECASE)
    text = re.sub(r"\s+(?:feat|ft)\.?\s+.+$", " ", text, flags=re.IGNORECASE)
    return _collapse(text)


def _version_modifiers(text: str) -> set[str]:
    norm = _collapse(text)
    if not norm:
        return set()
    found = set()
    for mod in _VERSION_MODIFIERS:
        if re.search(rf"(?:^|\s){re.escape(mod)}(?:\s|$)", norm):
            found.add(mod)
    return found


_OEMBED_MOD_RE = re.compile(
    r"\b(?:remix|remixed|edit|bootleg|mashup|slowed|sped\s+up|nightcore|reverb|cover|live|acoustic|radio\s+edit)\b",
    re.IGNORECASE,
)
_YTM_ID_RE = re.compile(r"^[A-Za-z0-9_-]{11}$")


def _has_non_latin(text: str) -> bool:
    return any(ord(ch) > 127 for ch in str(text or ""))


def _extract_ytm_video_id(query: dict) -> str:
    for raw in (query.get("catalog_id"), query.get("catalogId"), query.get("video_id"), query.get("videoId")):
        s = str(raw or "").strip()
        for prefix in ("ytmusic:track:", "ytmusic:video:", "ytm:", "ytm_"):
            if s.startswith(prefix):
                s = s[len(prefix):].split("|")[0].strip()
                break
        if _YTM_ID_RE.fullmatch(s):
            return s
    return ""


def _strip_content_id_modifier(title: str) -> str:
    s = re.sub(
        r"\s*[\(\[][^\)\]]*(?:remix|remixed|edit|bootleg|mashup|slowed|sped\s+up|nightcore|reverb|cover|live|acoustic|radio\s+edit)[^\)\]]*[\)\]]",
        " ",
        str(title or ""),
        flags=re.IGNORECASE,
    )
    return re.sub(r"\s+", " ", s).strip()


def _strip_artist_plus_suffix(raw: str) -> str:
    return re.sub(r"\s+", " ", re.sub(r"\s*\+\s*\d+\b", "", str(raw or ""))).strip()


def _split_title_prefix(title: str) -> tuple[str, str] | None:
    m = re.match(r"^(.+?)\s+[-–—]\s+(.+)$", str(title or "").strip())
    if not m:
        return None
    left, right = m.group(1).strip(), m.group(2).strip()
    return (left, right) if left and right else None


def _artists_list(raw: str) -> list[str]:
    parts = re.split(
        r"[,;&/]+|\s+(?:feat|ft|x|with)\.?\s+|\s+и\s+",
        str(raw or ""),
        flags=re.IGNORECASE,
    )
    out = []
    for p in parts:
        c = _collapse(p)
        if c and c not in out:
            out.append(c)
        cleaned = _collapse(_strip_artist_plus_suffix(p))
        if cleaned and cleaned != c and cleaned not in out:
            out.append(cleaned)
    return out


def _item_artists(item: dict) -> list[str]:
    out: list[str] = []
    artist = item.get("artist")
    if isinstance(artist, dict) and isinstance(artist.get("name"), str):
        for a in _artists_list(artist["name"]):
            if a not in out:
                out.append(a)
    for contrib in item.get("contributors") or ():
        if isinstance(contrib, dict) and isinstance(contrib.get("name"), str):
            for a in _artists_list(contrib["name"]):
                if a not in out:
                    out.append(a)
    return out


def _same_artist(mine: list[str], theirs: list[str]) -> bool:
    if not mine or not theirs:
        return False
    for a in mine:
        for b in theirs:
            if a == b or (len(a) >= 4 and a in b) or (len(b) >= 4 and b in a):
                return True
    return False


def _title_matches(candidate: str, wanted: str) -> tuple[bool, int]:
    c_full = _collapse(candidate)
    w_full = _collapse(wanted)
    c_core = _core_title(candidate)
    w_core = _core_title(wanted)
    if not w_full:
        return True, 0
    if c_full == w_full:
        return True, 50
    if c_core and w_core and c_core == w_core:
        return True, 45
    if w_core and len(w_core) >= 4 and w_core in c_core:
        return True, 32
    w_words = set(w_core.split())
    c_words = set(c_core.split())
    if w_words and c_words:
        overlap = len(w_words & c_words)
        ratio = overlap / len(w_words)
        if ratio >= 0.75:
            return True, 25
    return False, 0


def _duration_ms(raw) -> int:
    try:
        val = float(raw or 0)
    except (TypeError, ValueError):
        return 0
    if val <= 0:
        return 0
    return int(round(val * 1000))


def _sanitize_arl(raw) -> str:
    if not isinstance(raw, str):
        return ""
    s = raw.strip()
    if s.lower().startswith("arl="):
        s = s[4:].strip()
    if not _ARL_RE.fullmatch(s):
        return ""
    return s


class DeezerAccount(SourceAdapter):
    """Deezer owner account backed by a browser ARL cookie on the server."""

    role = "lossless"
    provider_id = "deezer"

    def __init__(
        self,
        source_id: str,
        label: str,
        config: dict | None,
        state_dir: Path,
        *,
        http=None,
        clock=time.time,
        probe_stream=None,
    ):
        if not _SOURCE_ID_RE.fullmatch(source_id or ""):
            raise ValueError("invalid source id")
        self.id = source_id
        self.label = label or "Deezer"
        self.provider_id = "deezer"
        self.role = "lossless"
        self._state_dir = Path(state_dir)
        self._path = self._state_dir / f"{self.id}.deezer.json"
        self._http = http or _default_http
        self._custom_http = http is not None
        self._clock = clock
        self._probe_stream = probe_stream or self._default_probe_stream
        self._lock = threading.RLock()
        self._ops: dict[str, dict] = {}
        self._cookie_jar: http.cookiejar.CookieJar | None = None
        self._cookie_jar_arl: str = ""
        self._opener = None
        self._creds: dict | None = self._load()
        self._check_form: str = ""
        self._license_token: str = ""
        self._last_check_at: float | None = None
        self._last_check_ok: bool | None = None
        self._last_file_check_ok: bool | None = None
        self._last_error_code: str | None = None
        self._last_error_detail: str | None = None
        # ARL flow does not require pre-registered OAuth keys in providers.json.
        self._config_ok = True
        self.configured = True

    def _load(self) -> dict | None:
        try:
            if not self._path.exists():
                return None
            obj = json.loads(self._path.read_text("utf-8"))
        except (OSError, ValueError):
            return None
        if not isinstance(obj, dict) or obj.get("provider_id") != "deezer":
            return None
        arl = _sanitize_arl(obj.get("arl"))
        if not arl:
            return None
        return {
            "arl": arl,
            "email_mask": str(obj.get("email_mask") or "Deezer"),
            "expires_at": float(obj.get("expires_at") or 0.0),
            "available_quality": str(obj.get("available_quality") or "mp3-320"),
            "subscription_plan": str(obj.get("subscription_plan") or ""),
            "subscription_expires_at": str(obj.get("subscription_expires_at") or ""),
            "subscription_canceled": bool(obj.get("subscription_canceled") is True),
            "subscription_is_rolling": bool(obj.get("subscription_is_rolling") is True),
        }

    def _store(self, creds: dict) -> bool:
        record = {
            "version": 1,
            "provider_id": "deezer",
            "source_id": self.id,
            "arl": creds["arl"],
            "email_mask": creds["email_mask"],
            "expires_at": creds["expires_at"],
            "available_quality": creds["available_quality"],
            "subscription_plan": str(creds.get("subscription_plan") or ""),
            "subscription_expires_at": str(creds.get("subscription_expires_at") or ""),
            "subscription_canceled": bool(creds.get("subscription_canceled") is True),
            "subscription_is_rolling": bool(creds.get("subscription_is_rolling") is True),
        }
        tmp = None
        try:
            self._state_dir.mkdir(parents=True, exist_ok=True)
            tmp = self._path.with_name(f".{self._path.name}.{secrets.token_hex(4)}.tmp")
            with open(tmp, "w", encoding="utf-8") as handle:
                json.dump(record, handle, ensure_ascii=False)
                handle.flush()
                if hasattr(os, "fchmod"):
                    try:
                        os.fchmod(handle.fileno(), 0o600)
                    except OSError:
                        pass
                os.fsync(handle.fileno())
            os.replace(tmp, self._path)
            tmp = None
        except OSError:
            return False
        finally:
            if tmp is not None:
                try:
                    os.unlink(tmp)
                except OSError:
                    pass
        self._creds = dict(creds)
        return True

    def _delete_state_locked(self) -> bool:
        self._creds = None
        self._check_form = ""
        self._license_token = ""
        self._cookie_jar = None
        self._cookie_jar_arl = ""
        self._opener = None
        try:
            if self._path.exists():
                self._path.unlink()
            return True
        except OSError:
            return False

    def _state_locked(self) -> tuple[str, str, str | None]:
        if self._creds is None:
            return "not_connected", _MSG_NOT_CONNECTED, None
        return "connected", "Подключено", self._creds["email_mask"]

    def _capabilities_for(self, quality: str | None) -> list[str]:
        if quality == "flac":
            return ["flac", "mp3-320"]
        if quality == "mp3-320":
            return ["mp3-320"]
        if quality == "mp3-128":
            return ["mp3-128"]
        return []

    def _status_locked(self) -> dict:
        state, state_label, mask = self._state_locked()
        connected = state == "connected"
        quality = self._creds.get("available_quality") if connected else None
        return {
            "id": self.id,
            "label": self.label,
            "role": self.role,
            "configured": connected,
            "provider_id": self.provider_id,
            "can_connect": True,
            "note": "Вход через встроенный браузер на сайте Deezer (пароль не передаётся серверу).",
            "state": state,
            "state_label": state_label,
            "account_mask": mask,
            "capabilities": self._capabilities_for(quality) if connected else [],
            "available_quality": quality,
            "session_expires_at": self._creds["expires_at"] if self._creds else None,
            "subscription_plan": (self._creds.get("subscription_plan") or None) if connected else None,
            "subscription_expires_at": (self._creds.get("subscription_expires_at") or None) if connected else None,
            "subscription_canceled": bool(self._creds.get("subscription_canceled")) if connected else False,
            "subscription_is_rolling": bool(self._creds.get("subscription_is_rolling")) if connected else False,
            "last_check_at": self._last_check_at,
            "last_check_ok": self._last_check_ok,
            "last_error_code": self._last_error_code,
            "last_error_detail": self._last_error_detail,
            "is_test": False,
        }

    def status(self) -> dict:
        with self._lock:
            return self._status_locked()

    def diagnostics(self) -> dict:
        st = self.status()
        connected = st.get("state") == "connected"
        caps = st.get("capabilities") or []
        return {
            "account_connected": connected,
            "catalog_found": bool(connected),
            "download_allowed": bool(connected and caps),
            "flac_verified": bool(connected and "flac" in caps and self._last_file_check_ok is not False),
        }

    # ── HTTP helpers ──────────────────────────────────────────────────────────
    def _json_request(self, method: str, url: str, headers=None, payload=None) -> tuple[int, dict | None]:
        hdrs = dict(headers or {})
        body = None
        if payload is not None:
            body = json.dumps(payload).encode("utf-8")
            hdrs.setdefault("Content-Type", "application/json")
        status, raw = self._http(method, url, hdrs, body, HTTP_TIMEOUT_S)
        if not raw:
            return status, None
        try:
            parsed = json.loads(raw.decode("utf-8"))
        except (UnicodeDecodeError, ValueError):
            return status, None
        return status, parsed if isinstance(parsed, dict) else None

    def _ensure_gw_opener(self, arl: str):
        with self._lock:
            if self._opener is not None and self._cookie_jar_arl == arl:
                return self._opener
            cj = http.cookiejar.CookieJar()
            ck = http.cookiejar.Cookie(
                0, "arl", arl, None, False, ".deezer.com", True, True,
                "/", True, True, None, False, None, None, {},
            )
            cj.set_cookie(ck)
            opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj))
            self._cookie_jar = cj
            self._cookie_jar_arl = arl
            self._opener = opener
            return opener

    def _gw_http(self, arl: str, url: str, body: bytes) -> tuple[int, bytes]:
        if self._custom_http:
            return self._http("POST", url, {"Cookie": f"arl={arl}", "Content-Type": "application/json"}, body, HTTP_TIMEOUT_S)
        opener = self._ensure_gw_opener(arl)
        request = urllib.request.Request(
            url,
            data=body,
            headers={"User-Agent": _USER_AGENT, "Content-Type": "application/json"},
            method="POST",
        )
        try:
            with opener.open(request, timeout=HTTP_TIMEOUT_S) as response:
                return response.status, response.read(MAX_RESPONSE_BYTES)
        except urllib.error.HTTPError as exc:
            try:
                payload = exc.read(MAX_RESPONSE_BYTES)
            except Exception:
                payload = b""
            return exc.code, payload or b""
        except Exception:
            return 0, b""

    def _gw_call(self, method_name: str, arl: str, api_token: str = "null", payload=None) -> tuple[int, dict | None]:
        qs = urllib.parse.urlencode({
            "method": method_name,
            "input": "3",
            "api_version": "1.0",
            "api_token": api_token or "null",
        })
        body = json.dumps(payload if payload is not None else {}).encode("utf-8")
        status, raw = self._gw_http(arl, f"{DEEZER_GW}?{qs}", body)
        if not raw:
            return status, None
        try:
            parsed = json.loads(raw.decode("utf-8"))
        except (UnicodeDecodeError, ValueError):
            return status, None
        return status, parsed if isinstance(parsed, dict) else None

    def _api_get(self, path: str, params: dict | None = None) -> tuple[int, dict | None]:
        url = f"{DEEZER_API}{path}"
        if params:
            url = f"{url}?{urllib.parse.urlencode(params)}"
        return self._json_request("GET", url)

    def _verify_arl(self, arl: str) -> tuple[dict | None, str, str, int, str | None]:
        status, body = self._gw_call("deezer.getUserData", arl, "null", {})
        if status == 429:
            return None, "", "", status, "rate_limited"
        if status in (401, 403):
            return None, "", "", status, "invalid_credentials"
        if status != 200 or not body:
            return None, "", "", status, "upstream_unavailable"
        results = body.get("results")
        if not isinstance(results, dict):
            return None, "", "", status, "upstream_unavailable"
        user = results.get("USER")
        if not isinstance(user, dict):
            return None, "", "", status, "invalid_credentials"
        user_id = user.get("USER_ID")
        if not user_id or str(user_id) == "0":
            return None, "", "", 401, "invalid_credentials"
        options = user.get("OPTIONS") if isinstance(user.get("OPTIONS"), dict) else {}
        license_token = str(options.get("license_token") or "").strip()
        check_form = str(results.get("checkForm") or "").strip()
        raw_email = user.get("EMAIL") if isinstance(user.get("EMAIL"), str) else ""
        if options.get("web_lossless") is True or options.get("mobile_lossless") is True:
            quality = "flac"
        elif options.get("web_hq") is True or options.get("mobile_hq") is True:
            quality = "mp3-320"
        else:
            quality = "mp3-128"
        offer_name = str(results.get("OFFER_NAME") or "").strip()
        exp_date = ""
        exp_ts_raw = options.get("expiration_timestamp")
        try:
            exp_ts = float(exp_ts_raw or 0)
            if exp_ts > 1_000_000_000:
                exp_date = datetime.datetime.fromtimestamp(exp_ts, tz=datetime.timezone.utc).strftime("%Y-%m-%d")
        except (TypeError, ValueError, OSError):
            exp_date = ""
        creds = {
            "arl": arl,
            "email_mask": _mask_email(raw_email) if raw_email else "Deezer",
            "expires_at": self._clock() + STATE_TTL_S,
            "available_quality": quality,
            "subscription_plan": offer_name,
            "subscription_expires_at": exp_date,
            "subscription_canceled": False,
            "subscription_is_rolling": bool(exp_date),
        }
        return creds, check_form, license_token, 200, None

    # ── connect / disconnect ──────────────────────────────────────────────────
    def connect_start(self) -> tuple[dict, int]:
        with self._lock:
            now = self._clock()
            for op_id in [k for k, v in self._ops.items() if v["expires_at"] <= now]:
                del self._ops[op_id]
            while len(self._ops) >= MAX_PENDING_OPS:
                oldest = min(self._ops, key=lambda k: self._ops[k]["expires_at"])
                del self._ops[oldest]
            op_id = "op_dz_" + secrets.token_hex(8)
            self._ops[op_id] = {"op_id": op_id, "expires_at": now + OP_TTL_S}
            return {
                "operation": {
                    "op_id": op_id,
                    "source_id": self.id,
                    "method": "password",
                    "auth_mode": "credentials",
                    "needs_credentials": True,
                    "fields": ["arl"],
                    "expires_in": OP_TTL_S,
                }
            }, 200

    def connect_complete(self, op_id: str, payload: dict) -> tuple[dict, int]:
        with self._lock:
            op = self._ops.get(op_id)
            if op is None or op["expires_at"] <= self._clock():
                self._ops.pop(op_id, None)
                return {"error": "operation_expired", "detail": _MSG_OPERATION_GONE}, 409
        body = payload if isinstance(payload, dict) else {}
        arl = _sanitize_arl(body.get("arl") or body.get("token"))
        if not arl:
            return {"error": "invalid_credentials", "detail": _MSG_BAD_ARL}, 400
        creds, check_form, license_token, status, err = self._verify_arl(arl)
        if creds is None:
            if err == "invalid_credentials":
                return {"error": "invalid_credentials", "detail": _MSG_BAD_ARL}, 401
            if err == "rate_limited":
                return {"error": "rate_limited", "detail": "Deezer ограничил частоту запросов"}, 429
            return {"error": "upstream_unavailable", "detail": "Deezer недоступен"}, 502
        with self._lock:
            self._ops.pop(op_id, None)
            if not self._store(creds):
                self._last_error_code = "storage_error"
                self._last_error_detail = _MSG_STORAGE
                return {"error": "storage_error", "detail": _MSG_STORAGE}, 500
            self._check_form = check_form
            self._license_token = license_token
            self._last_error_code = None
            self._last_error_detail = None
            self._last_check_at = self._clock()
            self._last_check_ok = True
            return {"source": self._status_locked()}, 200

    def connect_cancel(self, op_id: str) -> tuple[dict, int]:
        with self._lock:
            removed = self._ops.pop(op_id, None) is not None
            return {"cancelled": removed}, 200

    def disconnect(self) -> dict:
        with self._lock:
            self._ops.clear()
            self._last_error_code = None
            self._last_error_detail = None
            if not self._delete_state_locked():
                self._last_error_code = "storage_error"
                self._last_error_detail = _MSG_STORAGE
            return self._status_locked()

    def refresh_session(self) -> bool:
        res = self.check()
        return bool(res.get("ok"))

    # ── check ─────────────────────────────────────────────────────────────────
    def _default_probe_stream(self, url: str, track_id: str | int, timeout: float = 10.0) -> tuple[int, bytes]:
        request = urllib.request.Request(
            url,
            headers={"Range": f"bytes=0-{STRIPE_SIZE - 1}", "User-Agent": _USER_AGENT},
            method="GET",
        )
        try:
            with urllib.request.urlopen(request, timeout=timeout) as response:
                status = getattr(response, "status", None) or response.getcode()
                raw = response.read(STRIPE_SIZE)
                if len(raw) == STRIPE_SIZE:
                    plain = deezer_decrypt_stripe(raw, deezer_blowfish_key(track_id), 0)
                    return status, plain[:16]
                return status, raw[:16]
        except urllib.error.HTTPError as exc:
            return exc.code, b""
        except Exception:
            return 0, b""

    def _probe_audio_delivery(self, quality: str) -> bool | None:
        probe_quality = "cd" if quality == "flac" else "aac320"
        outcome = self.resolve({
            "title": "Get Lucky",
            "artist": "Daft Punk",
            "duration_ms": 369000,
            "quality": probe_quality,
        })
        if not outcome.ok or not outcome.media_url:
            return False if outcome.error_code in ("download_forbidden", "quality_unavailable", "session_expired") else None
        track_id = (outcome.decrypt or {}).get("track_id") or outcome.track_key
        status, head = self._probe_stream(outcome.media_url, track_id)
        if status not in (200, 206):
            return False
        if probe_quality == "cd":
            return head[:4] == b"fLaC"
        return head[:3] == b"ID3" or (len(head) >= 2 and head[0] == 0xFF and (head[1] & 0xE0) == 0xE0)

    def check(self) -> dict:
        with self._lock:
            state, _label, _mask = self._state_locked()
            if self._creds is None:
                self._last_check_at = self._clock()
                self._last_check_ok = False
                self._last_error_code = "not_connected"
                self._last_error_detail = _MSG_NOT_CONNECTED
                return {
                    "ok": False, "state": state, "error_code": "not_connected",
                    "detail": _MSG_NOT_CONNECTED, "catalog_ok": False, "file_check_ok": False,
                }
            arl = self._creds["arl"]

        creds, check_form, license_token, status, err = self._verify_arl(arl)
        with self._lock:
            self._last_check_at = self._clock()
            if creds is not None:
                updated = dict(self._creds or creds)
                if creds.get("email_mask") and creds["email_mask"] != "Deezer":
                    updated["email_mask"] = creds["email_mask"]
                if creds.get("available_quality"):
                    updated["available_quality"] = creds["available_quality"]
                for key in ("subscription_plan", "subscription_expires_at", "subscription_canceled", "subscription_is_rolling"):
                    if key in creds:
                        updated[key] = creds[key]
                updated["expires_at"] = self._clock() + STATE_TTL_S
                self._store(updated)
                self._check_form = check_form
                self._license_token = license_token
                self._last_check_ok = True
                self._last_error_code = None
                self._last_error_detail = None
                quality = updated["available_quality"]
        if creds is not None:
            file_ok = self._probe_audio_delivery(quality)
            with self._lock:
                self._last_file_check_ok = file_ok
                if quality == "flac" and file_ok is True:
                    detail = "Аккаунт Deezer доступен · выдача FLAC подтверждена"
                elif quality == "flac" and file_ok is False:
                    detail = "Аккаунт Deezer доступен, но выдача FLAC не подтверждена"
                elif file_ok is True:
                    detail = f"Аккаунт Deezer доступен · качество {quality}"
                else:
                    detail = "Аккаунт Deezer доступен"
                return {
                    "ok": True, "state": "connected", "error_code": None,
                    "detail": detail, "catalog_ok": True, "file_check_ok": bool(file_ok),
                }
        with self._lock:
            if err == "invalid_credentials" or status in (401, 403):
                self._delete_state_locked()
                self._last_check_ok = False
                self._last_error_code = "session_expired"
                self._last_error_detail = _MSG_SESSION_EXPIRED
                return {
                    "ok": False, "state": "not_connected", "error_code": "session_expired",
                    "detail": _MSG_SESSION_EXPIRED, "catalog_ok": False, "file_check_ok": False,
                }
            if err == "rate_limited" or status == 429:
                self._last_check_ok = False
                self._last_error_code = "rate_limited"
                self._last_error_detail = "Deezer ограничил частоту запросов"
                return {
                    "ok": False, "state": "connected", "error_code": "rate_limited",
                    "detail": self._last_error_detail, "catalog_ok": False, "file_check_ok": False,
                }
            self._last_check_ok = False
            self._last_error_code = "upstream_unavailable"
            self._last_error_detail = "Deezer недоступен"
            return {
                "ok": False, "state": "connected", "error_code": "upstream_unavailable",
                "detail": self._last_error_detail, "catalog_ok": False, "file_check_ok": False,
            }

    # ── resolve ───────────────────────────────────────────────────────────────
    @staticmethod
    def _wanted_plan(quality: str) -> list[str] | None:
        if quality in ("cd", "flac", "hi-res"):
            return ["FLAC"]
        if quality in ("aac320", "medium"):
            return ["MP3_320"]
        if quality == "lossy":
            return ["MP3_320", "MP3_128"]
        return None

    def _score_candidates(
        self,
        items: list[dict],
        *,
        isrc: str,
        title: str,
        artist: str,
        want_version: str,
        duration_ms: int,
    ) -> tuple[list[tuple[int, int, dict]], list[tuple[int, int, dict]]]:
        mine_artists = _artists_list(artist)
        want_mods = _version_modifiers(f"{title} {want_version}")
        tier1: list[tuple[int, int, dict]] = []
        tier2: list[tuple[int, int, dict]] = []

        for item in items:
            if not isinstance(item.get("id"), (str, int)):
                continue
            item_isrc = str(item.get("isrc") or "").strip().upper()
            item_title = str(item.get("title") or "")
            item_dur = _duration_ms(item.get("duration"))
            item_artists = _item_artists(item)
            item_mods = _version_modifiers(item_title)

            isrc_exact = bool(isrc and item_isrc == isrc.upper())
            title_ok, title_pts = _title_matches(item_title, title)
            artist_ok = _same_artist(mine_artists, item_artists)

            if not isrc_exact and not (title_ok and (not mine_artists or artist_ok)):
                continue
            extra_mods = item_mods - want_mods
            if not isrc_exact and extra_mods:
                # Never confuse live/acoustic/remix/cover/instrumental/karaoke versions,
                # but allow Radio Edit / Edit as a fallback when duration matches strictly.
                soft_only = extra_mods.issubset({"radio edit", "edit"})
                strict_dur = duration_ms > 0 and item_dur > 0 and -DURATION_NEAR_SHORT_MS <= (item_dur - duration_ms) <= DURATION_NEAR_LONG_MS
                if not (soft_only and strict_dur):
                    continue
            else:
                soft_only = False

            score = (100 if isrc_exact else 0) + title_pts + (25 if artist_ok else 0) - (15 if extra_mods else 0)
            if duration_ms > 0 and item_dur > 0:
                diff = item_dur - duration_ms
                abs_diff = abs(diff)
                if not extra_mods and -DURATION_NEAR_SHORT_MS <= diff <= DURATION_NEAR_LONG_MS:
                    tier1.append((score, -abs_diff, item))
                elif abs_diff <= DURATION_WIDE_MS or isrc_exact or soft_only:
                    tier2.append((score, -abs_diff, item))
            else:
                tier1.append((score, 0, item))

        tier1.sort(key=lambda t: (t[0], t[1]), reverse=True)
        tier2.sort(key=lambda t: (t[0], t[1]), reverse=True)
        return tier1, tier2

    def _find_candidates(self, query: dict) -> tuple[list[dict], ResolveOutcome | None]:
        isrc = str(query.get("isrc") or "").strip().upper()
        title = str(query.get("title") or "").strip()
        artist = str(query.get("artist") or "").strip()
        want_version = str(query.get("version") or "").strip()
        duration_ms = int(query.get("duration_ms") or 0)

        items: list[dict] = []
        seen_ids: set[str] = set()
        if isrc:
            st, body = self._api_get(f"/track/isrc:{urllib.parse.quote(isrc, safe='')}")
            if st == 429:
                return [], ResolveOutcome(ok=False, http_status=429, error_code="rate_limited",
                                          detail="Deezer ограничил частоту запросов", source_id=self.id)
            if st == 200 and isinstance(body, dict) and body.get("id") and "error" not in body:
                tid = str(body["id"])
                seen_ids.add(tid)
                items.append(body)

        if title or artist:
            lead_artist = artist.split(",")[0].strip() if artist else ""
            clean_artist = _strip_artist_plus_suffix(lead_artist)
            prefixed = _split_title_prefix(title)
            search_specs: list[tuple[str, str]] = []
            seen_q: set[str] = set()

            def add_q(q_str: str, match_title: str) -> None:
                q_clean = re.sub(r"\s+", " ", q_str).strip()
                if q_clean and q_clean not in seen_q:
                    seen_q.add(q_clean)
                    search_specs.append((q_clean, match_title))

            add_q(" ".join(p for p in (_core_title(title) or title, lead_artist) if p), title)
            if clean_artist and clean_artist != lead_artist:
                add_q(" ".join(p for p in (_core_title(title) or title, clean_artist) if p), title)
            if prefixed:
                add_q(" ".join(p for p in (_core_title(prefixed[1]) or prefixed[1], clean_artist) if p), prefixed[1])
            if _has_non_latin(title) and clean_artist and duration_ms > 0:
                add_q(clean_artist, title)

            match_title = title
            for q_str, m_title in search_specs:
                st, body = self._api_get("/search/track", {"q": q_str, "limit": "25"})
                if st == 429 and not items:
                    return [], ResolveOutcome(ok=False, http_status=429, error_code="rate_limited",
                                              detail="Deezer ограничил частоту запросов", source_id=self.id)
                if st == 200 and isinstance(body, dict):
                    for row in body.get("data") or ():
                        if isinstance(row, dict) and row.get("id") is not None:
                            tid = str(row["id"])
                            if tid not in seen_ids:
                                seen_ids.add(tid)
                                items.append(row)
                if items:
                    t1_try, _ = self._score_candidates(
                        items, isrc=isrc, title=m_title, artist=artist,
                        want_version=want_version, duration_ms=duration_ms,
                    )
                    if t1_try:
                        match_title = m_title
                        break
        else:
            match_title = title

        tier1, tier2 = self._score_candidates(
            items, isrc=isrc, title=match_title, artist=artist,
            want_version=want_version, duration_ms=duration_ms,
        ) if items else ([], [])
        if not tier1 and not tier2 and _has_non_latin(title) and artist and duration_ms > 0:
            mine_artists = _artists_list(artist)
            want_mods = _version_modifiers(f"{title} {want_version}")
            unique_nl = []
            for row in items:
                row_dur = _duration_ms(row.get("duration"))
                if not row_dur or abs(row_dur - duration_ms) > 4000:
                    continue
                if not _same_artist(mine_artists, _item_artists(row)):
                    continue
                if _version_modifiers(str(row.get("title") or "")) - want_mods:
                    continue
                unique_nl.append(row)
            if len(unique_nl) == 1:
                tier1.append((10, -abs(_duration_ms(unique_nl[0].get("duration")) - duration_ms), unique_nl[0]))

        # Universal YouTube oEmbed fallback for Content-ID-corrupted YTM titles.
        if not tier1 and not tier2 and not query.get("_oembed_retried"):
            video_id = _extract_ytm_video_id(query)
            if video_id and _OEMBED_MOD_RE.search(title):
                stripped_title = _strip_content_id_modifier(title)
                if stripped_title and stripped_title != title:
                    oe_url = "https://www.youtube.com/oembed?url=" + urllib.parse.quote(
                        f"https://www.youtube.com/watch?v={video_id}", safe=""
                    ) + "&format=json"
                    oe_st, oe_raw = self._http("GET", oe_url, headers={"Accept": "application/json"}, timeout=3.5)
                    oe_body = _json_body(oe_raw) if oe_st == 200 else None
                    oe_title = str((oe_body or {}).get("title") or "").strip()
                    if oe_title and not _OEMBED_MOD_RE.search(oe_title):
                        retry_q = dict(query)
                        retry_q["title"] = stripped_title
                        retry_q["version"] = ""
                        retry_q["_oembed_retried"] = True
                        return self._find_candidates(retry_q)
        if not items:
            return [], ResolveOutcome(ok=False, http_status=404, error_code="not_found",
                                      detail="Трек не найден в Deezer", source_id=self.id)
        ordered = [t[2] for t in tier1] + [t[2] for t in tier2]
        if not ordered:
            return [], ResolveOutcome(ok=False, http_status=422, error_code="version_mismatch",
                                      detail="Совпавшая версия трека не найдена в Deezer", source_id=self.id)
        return ordered[:MAX_CANDIDATES], None

    def _ensure_session_tokens(self, arl: str) -> tuple[str, str, int, str | None]:
        with self._lock:
            if self._check_form and self._license_token:
                return self._check_form, self._license_token, 200, None
        creds, check_form, license_token, status, err = self._verify_arl(arl)
        if creds is None:
            return "", "", status, err
        with self._lock:
            self._check_form = check_form
            self._license_token = license_token
            updated = dict(self._creds or creds)
            if creds.get("available_quality"):
                updated["available_quality"] = creds["available_quality"]
            self._store(updated)
        return check_form, license_token, 200, None

    def resolve(self, query: dict, trust_scope: str = "owner_granted") -> ResolveOutcome:
        quality = str(query.get("quality") or "cd").strip().lower()
        ladder = self._wanted_plan(quality)
        if ladder is None:
            return ResolveOutcome(ok=False, http_status=422, error_code="quality_unavailable",
                                  detail="Такого качества у Deezer нет", source_id=self.id)
        with self._lock:
            if self._creds is None:
                return ResolveOutcome(ok=False, http_status=401, error_code="session_expired",
                                      detail=_MSG_SESSION_EXPIRED, source_id=self.id)
            arl = self._creds["arl"]
            subscription = self._creds.get("available_quality") or "mp3-320"

        if ladder == ["FLAC"] and subscription != "flac":
            return ResolveOutcome(ok=False, http_status=403, error_code="quality_unavailable",
                                  detail="Аккаунт Deezer не поддерживает FLAC", source_id=self.id)
        if ladder == ["MP3_320"] and subscription == "mp3-128":
            return ResolveOutcome(ok=False, http_status=403, error_code="quality_unavailable",
                                  detail="Аккаунт Deezer не поддерживает MP3 320", source_id=self.id)

        candidates, error = self._find_candidates(query)
        if error is not None:
            return error

        check_form, license_token, st, err = self._ensure_session_tokens(arl)
        if err == "invalid_credentials" or st in (401, 403):
            return ResolveOutcome(ok=False, http_status=401, error_code="session_expired",
                                  detail=_MSG_SESSION_EXPIRED, source_id=self.id)
        if err == "rate_limited" or st == 429:
            return ResolveOutcome(ok=False, http_status=429, error_code="rate_limited",
                                  detail="Deezer ограничил частоту запросов", source_id=self.id)
        if not license_token:
            return ResolveOutcome(ok=False, http_status=502, error_code="upstream_unavailable",
                                  detail="Deezer не вернул лицензионный токен", source_id=self.id)

        for track in candidates:
            track_id = str(track.get("id"))
            s_st, s_body = self._gw_call("song.getData", arl, check_form, {"sng_id": track_id})
            if s_st == 200 and isinstance(s_body, dict) and isinstance(s_body.get("error"), dict) and "VALID_TOKEN_REQUIRED" in s_body["error"]:
                # CSRF token expired or sid rotated — refresh once via deezer.getUserData.
                with self._lock:
                    self._check_form = ""
                    self._opener = None
                    self._cookie_jar = None
                    self._cookie_jar_arl = ""
                check_form, license_token, st2, err2 = self._ensure_session_tokens(arl)
                if err2 is not None or not check_form or not license_token:
                    if err2 == "invalid_credentials" or st2 in (401, 403):
                        return ResolveOutcome(ok=False, http_status=401, error_code="session_expired",
                                              detail=_MSG_SESSION_EXPIRED, source_id=self.id)
                    continue
                s_st, s_body = self._gw_call("song.getData", arl, check_form, {"sng_id": track_id})
            if s_st == 429:
                return ResolveOutcome(ok=False, http_status=429, error_code="rate_limited",
                                      detail="Deezer ограничил частоту запросов", source_id=self.id)
            if s_st != 200 or not isinstance(s_body, dict):
                continue
            song_data = s_body.get("results") if isinstance(s_body.get("results"), dict) else {}
            track_token = str(song_data.get("TRACK_TOKEN") or "").strip()
            if not track_token:
                continue

            for dz_fmt in ladder:
                m_st, m_body = self._json_request(
                    "POST",
                    DEEZER_MEDIA,
                    payload={
                        "license_token": license_token,
                        "media": [{
                            "type": "FULL",
                            "formats": [{"cipher": "BF_CBC_STRIPE", "format": dz_fmt}],
                        }],
                        "track_tokens": [track_token],
                    },
                )
                if m_st == 429:
                    return ResolveOutcome(ok=False, http_status=429, error_code="rate_limited",
                                          detail="Deezer ограничил частоту запросов", source_id=self.id)
                if m_st != 200 or not isinstance(m_body, dict):
                    continue
                data_list = m_body.get("data") or []
                entry = data_list[0] if data_list and isinstance(data_list[0], dict) else {}
                media_list = entry.get("media") or []
                media = media_list[0] if media_list and isinstance(media_list[0], dict) else {}
                sources = media.get("sources") or []
                url = ""
                for src in sources:
                    if isinstance(src, dict) and isinstance(src.get("url"), str) and src["url"].startswith("https://"):
                        url = src["url"]
                        break
                if not url:
                    continue

                host = (urllib.parse.urlsplit(url).hostname or "").lower()
                if not any(host == s or host.endswith("." + s) for s in STREAM_HOST_SUFFIXES):
                    continue

                is_flac = dz_fmt == "FLAC"
                is_320 = dz_fmt == "MP3_320"
                return ResolveOutcome(
                    ok=True,
                    http_status=200,
                    source_id=self.id,
                    provider="Deezer",
                    fmt="flac" if is_flac else "mp3",
                    bit_depth=16 if is_flac else 0,
                    sample_rate=44100 if is_flac else 0,
                    bitrate=0 if is_flac else (320000 if is_320 else 128000),
                    duration_ms=_duration_ms(track.get("duration")),
                    version=str(query.get("version") or ""),
                    isrc_matched=bool(
                        query.get("isrc")
                        and str(track.get("isrc") or "").strip().upper() == str(query.get("isrc") or "").strip().upper()
                    ),
                    track_key=track_id,
                    content_type="audio/flac" if is_flac else "audio/mpeg",
                    visibility="public",
                    media_url=url,
                    upstream_host_suffixes=STREAM_HOST_SUFFIXES,
                    upstream_expires_at=self._clock() + STREAM_LINK_TTL_S,
                    quality_id="cd" if is_flac else ("mp3-320" if is_320 else "mp3-128"),
                    decrypt={"scheme": "deezer_bf_cbc_stripe", "track_id": track_id},
                )

        return ResolveOutcome(ok=False, http_status=403, error_code="download_forbidden",
                              detail="Deezer не выдал файл для этого трека", source_id=self.id)
