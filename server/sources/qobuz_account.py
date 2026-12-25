"""Server-side Qobuz account: owner login, catalog search and stream links.

Secrets stay on the server: the owner signs in from Orpheus Monitor, the gateway keeps
only the Qobuz user token and an e-mail mask. The stream URL never reaches a phone.
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import secrets
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

from adapters import ResolveOutcome, SourceAdapter

QOBUZ_API = "https://www.qobuz.com/api.json/0.2"
# Streaming formats Qobuz accepts in /track/getFileUrl. 5 = MP3 320, 6 = FLAC 16/44.1,
# 7 = FLAC 24/96, 27 = FLAC 24/192.
FORMAT_MP3_320 = 5
FORMAT_CD = 6
FORMAT_HIRES_96 = 7
FORMAT_HIRES_192 = 27

STREAM_HOST_SUFFIXES = ("qobuz.com", "akamaized.net")

# Qobuz user_auth_token has no fixed expires_in; this rolling window is informational
# and refreshed on every successful /user/get check until Qobuz actually returns 401/403.
STATE_TTL_S = 30 * 24 * 3600
OP_TTL_S = 600
MAX_PENDING_OPS = 8
MAX_RESPONSE_BYTES = 2 * 1024 * 1024
HTTP_TIMEOUT_S = 12.0
DURATION_TOLERANCE_MS = 12000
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
_EMAIL_RE = re.compile(r"^[^@\s]{1,64}@[^@\s.]{1,190}\.[A-Za-z]{2,20}$")

_MSG_NOT_CONFIGURED = "Qobuz не настроен: нужны app_id и secrets в providers.json"
_MSG_NOT_CONNECTED = "Аккаунт Qobuz не подключён"
_MSG_SESSION_EXPIRED = "Сессия Qobuz истекла — войдите снова"
_MSG_BAD_PASSWORD = "Qobuz отклонил e-mail или пароль"
_MSG_STORAGE = "Не удалось сохранить сессию Qobuz"
_MSG_OPERATION_GONE = "Операция входа истекла — начните заново"
_MSG_LOGIN_DISABLED = "Qobuz закрыл парольный вход в API — войдите через сайт Qobuz"


def _mask_email(email: str) -> str:
    if not isinstance(email, str) or "@" not in email:
        return "Qobuz"
    local, _, domain = email.partition("@")
    head = local[:1] or "*"
    return f"{head}{'*' * max(3, min(8, len(local)))}@{domain}"


def _default_http(method: str, url: str, headers=None, body=None, timeout: float = HTTP_TIMEOUT_S):
    request = urllib.request.Request(url, data=body, headers=dict(headers or {}), method=method)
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


def _parse_config(config) -> tuple[dict, bool]:
    cfg = config if isinstance(config, dict) else {}
    app_id = str(cfg.get("app_id") or "").strip()
    secrets_in = cfg.get("secrets") or []
    secrets_list = [str(item).strip() for item in secrets_in
                    if isinstance(item, str) and str(item).strip()] if isinstance(secrets_in, list) else []
    base_url = str(cfg.get("base_url") or QOBUZ_API).strip()
    if not base_url.startswith("https://"):
        base_url = QOBUZ_API
    ok = bool(re.fullmatch(r"[A-Za-z0-9_\-]{6,64}", app_id)) and bool(secrets_list)
    return {"app_id": app_id, "secrets": secrets_list, "base_url": base_url.rstrip("/")}, ok


def _json_body(raw) -> dict | None:
    if not isinstance(raw, (bytes, bytearray)) or not raw:
        return None
    try:
        obj = json.loads(bytes(raw).decode("utf-8"))
    except (ValueError, UnicodeError, RecursionError):
        return None
    return obj if isinstance(obj, dict) else None


def _duration_ms(value) -> int:
    try:
        seconds = float(value)
    except (TypeError, ValueError):
        return 0
    if seconds != seconds or seconds < 0 or seconds > 24 * 3600:
        return 0
    return int(round(seconds * 1000))


def _norm(value) -> str:
    return re.sub(r"\s+", " ", re.sub(r"[\W_]+", " ", str(value or "").lower(), flags=re.UNICODE)).strip()


def _has_non_latin(text: str) -> bool:
    return any(ord(ch) > 127 for ch in str(text or ""))


def _strip_feat_credits(title: str) -> str:
    s = re.sub(r"\s*[\(\[]\s*(?:feat\.?|ft\.?|featuring|with)\b[^\)\]]*[\)\]]", " ", str(title or ""), flags=re.IGNORECASE)
    s = re.sub(r"\s+\b(?:feat\.?|ft\.?|featuring)\s+.*$", "", s, flags=re.IGNORECASE)
    return re.sub(r"\s+", " ", s).strip()


def _core_title(title: str) -> str:
    s = re.sub(r"\s*[\(\[][^\)\]]*[\)\]]\s*", " ", str(title or ""))
    s = re.sub(r"\s+\b(?:feat|ft|featuring)\.?\b.*$", "", s, flags=re.IGNORECASE)
    s = re.sub(
        r"\s*[-–—]\s*(?:remaster(?:ed)?|single version|album version|radio edit|live|mono|stereo|explicit|deluxe).*$",
        "",
        s,
        flags=re.IGNORECASE,
    )
    return re.sub(r"\s+", " ", s).strip()


_OEMBED_MOD_RE = re.compile(
    r"\b(?:remix|remixed|edit|bootleg|mashup|slowed|sped\s+up|nightcore|reverb|cover|live|acoustic|radio\s+edit)\b",
    re.IGNORECASE,
)
_YTM_ID_RE = re.compile(r"^[A-Za-z0-9_-]{11}$")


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


def _core_no_feat(title: str) -> str:
    s = re.sub(r"\s*[\(\[][^\)\]]*[\)\]]\s*", " ", str(title or ""))
    s = re.sub(r"\s+\b(?:feat|ft|featuring)\.?\b.*$", "", s, flags=re.IGNORECASE)
    return re.sub(r"\s+", " ", s).strip()


def _artists_list(raw: str) -> list[str]:
    parts = re.split(
        r"\s*(?:,|;|/|&|\bfeat\.?|\bft\.?|\bfeaturing\b|\band\b)\s*|\s+и\s+",
        str(raw or ""),
        flags=re.IGNORECASE,
    )
    out: list[str] = []
    for part in parts:
        n = _norm(part)
        if n and n != "and" and n not in out:
            out.append(n)
        cleaned = _norm(_strip_artist_plus_suffix(part))
        if cleaned and cleaned != n and cleaned != "and" and cleaned not in out:
            out.append(cleaned)
    return out


def _item_artists(item: dict) -> list[str]:
    names: list[str] = []
    for key in ("performer", "artist"):
        val = item.get(key)
        if isinstance(val, dict) and isinstance(val.get("name"), str):
            names.append(val["name"])
        elif isinstance(val, str):
            names.append(val)
    album = item.get("album")
    if isinstance(album, dict):
        alb_artist = album.get("artist")
        if isinstance(alb_artist, dict) and isinstance(alb_artist.get("name"), str):
            names.append(alb_artist["name"])
        elif isinstance(alb_artist, str):
            names.append(alb_artist)
    performers = item.get("performers")
    if isinstance(performers, str) and performers.strip():
        for seg in re.split(r"\s*-\s*", performers):
            parts = seg.split(",")
            if len(parts) < 2:
                continue
            role_text = ",".join(parts[1:])
            if re.search(r"\b(?:MainArtist|FeaturedArtist)\b", role_text, flags=re.IGNORECASE):
                pname = parts[0].strip()
                if pname:
                    names.append(pname)
    return _artists_list(", ".join(names))


def _same_artist(mine: list[str], theirs: list[str]) -> bool:
    if not mine or not theirs:
        return True
    for m in mine:
        for t in theirs:
            if m == t:
                return True
            if len(m) > 4 and m in t:
                return True
            if len(t) > 4 and t in m:
                return True
    return False


def _title_matches(found_title: str, wanted_title: str, wanted_artist: str = "") -> tuple[bool, int]:
    fn = _norm(found_title)
    wn = _norm(wanted_title)
    if not wn or not fn:
        return bool(fn or wn), 0
    fn_base = _norm(_strip_feat_credits(found_title)) or fn
    wn_base = _norm(_strip_feat_credits(wanted_title)) or wn
    if fn == wn or fn_base == wn_base or fn_base == wn or fn == wn_base:
        return True, 30
    fn_core = _norm(_core_title(found_title)) or fn_base
    wn_core = _norm(_core_title(wanted_title)) or wn_base
    if fn_core and wn_core and fn_core == wn_core:
        return True, 29
    pair = re.split(r"\s+[-–—]\s+", _strip_feat_credits(wanted_title))
    if len(pair) == 2 and _has_non_latin(pair[0]) != _has_non_latin(pair[1]):
        p0, p1 = _norm(pair[0]), _norm(pair[1])
        if (p0 and (fn_base == p0 or fn == p0 or fn_core == p0)) or (p1 and (fn_base == p1 or fn == p1 or fn_core == p1)):
            return True, 28
    if wn_core and f" {wn_core} " in f" {fn_core} ":
        return True, 15
    w_words = [w for w in wn_core.split() if w]
    if w_words:
        f_padded = f" {fn} "
        hits = sum(1 for w in w_words if f" {w} " in f_padded)
        if hits / len(w_words) >= 0.7:
            return True, 15
    return False, 0


def _duration_near(got_ms: int, want_ms: int) -> bool:
    if not want_ms or not got_ms:
        return True
    return (want_ms - DURATION_NEAR_SHORT_MS) <= got_ms <= (want_ms + DURATION_NEAR_LONG_MS)


def _duration_wide(got_ms: int, want_ms: int) -> bool:
    if not want_ms or not got_ms:
        return True
    return abs(got_ms - want_ms) <= DURATION_WIDE_MS


def _version_modifiers(text: str) -> set[str]:
    normed = f" {_norm(text)} "
    return {m for m in _VERSION_MODIFIERS if f" {m} " in normed}


def _versions_compatible(found_version: str, want_version: str) -> bool:
    fv = _norm(found_version)
    wv = _norm(want_version)
    if fv == wv:
        return True
    f_mods = _version_modifiers(found_version)
    w_mods = _version_modifiers(want_version)
    if wv:
        # Caller explicitly asked for a specific version/modifier.
        if w_mods and not w_mods.issubset(f_mods):
            return False
        return wv in fv or bool(w_mods and w_mods == f_mods)
    # Caller wants the standard/original version: ignore benign tags like "Remastered",
    # but reject distinct editions like "Live", "Acoustic", "Remix", "Instrumental".
    return not f_mods


class QobuzAccount(SourceAdapter):
    """Owner's Qobuz subscription as a streaming source for the gateway."""

    role = "lossless"

    def __init__(self, source_id: str, label: str, config: dict, state_dir: Path,
                 clock=time.time, http=None, probe_stream=None):
        if not isinstance(source_id, str) or not _SOURCE_ID_RE.fullmatch(source_id):
            raise ValueError("invalid source_id")
        self.id = source_id
        self.provider_id = "qobuz"
        label_text = label.strip() if isinstance(label, str) else ""
        self.label = label_text[:128] or "Qobuz"
        self.configured = False

        self._clock = clock
        self._http = http or _default_http
        self._probe_stream = probe_stream if probe_stream is not None else (self._default_probe_stream if http is None else None)
        self._state_dir = Path(state_dir)
        self._path = self._state_dir / f"{source_id}.qobuz.json"
        self._config, self._config_ok = _parse_config(config)
        self.configured = bool(self._config_ok)

        self._lock = threading.RLock()
        self._creds: dict | None = self._load()
        self._active_secret: str | None = None
        self._ops: dict[str, dict] = {}

        self._last_check_at: float | None = None
        self._last_check_ok: bool | None = None
        self._last_file_check_ok: bool | None = None
        self._last_error_code: str | None = None
        self._last_error_detail: str | None = None

    # ── state ─────────────────────────────────────────────────────────────────
    def _load(self) -> dict | None:
        try:
            raw = self._path.read_text(encoding="utf-8")
            obj = json.loads(raw)
        except (OSError, ValueError, UnicodeError):
            return None
        if not isinstance(obj, dict) or obj.get("provider_id") != "qobuz":
            return None
        token = obj.get("user_token")
        if not isinstance(token, str) or not token:
            return None
        return {
            "user_token": token,
            "email_mask": str(obj.get("email_mask") or "Qobuz"),
            "expires_at": float(obj.get("expires_at") or 0.0),
            "available_quality": str(obj.get("available_quality") or "cd"),
            "subscription_plan": str(obj.get("subscription_plan") or ""),
            "subscription_expires_at": str(obj.get("subscription_expires_at") or ""),
            "subscription_canceled": bool(obj.get("subscription_canceled") is True),
            "subscription_is_rolling": bool(obj.get("subscription_is_rolling") is True),
        }

    def _store(self, creds: dict) -> bool:
        record = {
            "version": 1,
            "provider_id": "qobuz",
            "source_id": self.id,
            "user_token": creds["user_token"],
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

    def _status_locked(self) -> dict:
        state, state_label, mask = self._state_locked()
        connected = state == "connected"
        quality = self._creds.get("available_quality") if connected else None
        capabilities = ["flac"] + (["hi-res"] if quality == "hires" else []) + ["mp3-320"]
        return {
            "id": self.id,
            "label": self.label,
            "role": self.role,
            "configured": connected,
            "provider_id": self.provider_id,
            "can_connect": bool(self._config_ok),
            "note": "" if self._config_ok else _MSG_NOT_CONFIGURED,
            "state": state,
            "state_label": state_label,
            "account_mask": mask,
            "capabilities": capabilities if connected else [],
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
        }

    def status(self) -> dict:
        with self._lock:
            return self._status_locked()

    def diagnostics(self) -> dict:
        st = self.status()
        connected = st.get("state") == "connected"
        return {
            "process_ok": True,
            "account_connected": connected,
            "catalog_found": bool(connected and self._config_ok),
            "download_allowed": bool(connected and self._config_ok),
            "flac_verified": bool(connected and "flac" in (st.get("capabilities") or [])),
        }

    # ── HTTP ──────────────────────────────────────────────────────────────────
    def _get(self, path: str, params: dict, token: str | None = None,
             with_app_id: bool = True) -> tuple[int, dict | None]:
        query = dict(params)
        if with_app_id:
            query["app_id"] = self._config["app_id"]
        url = self._config["base_url"] + path + "?" + urllib.parse.urlencode(query)
        headers = {"Accept": "application/json", "User-Agent": "OrpheusMonitor/1.0"}
        if token:
            headers["X-User-Auth-Token"] = token
        status, raw = self._http("GET", url, headers=headers, body=None)
        return status, _json_body(raw)

    def _post_form(self, path: str, fields: dict, token: str | None = None) -> tuple[int, dict | None]:
        data = dict(fields)
        data.setdefault("app_id", self._config["app_id"])
        body = urllib.parse.urlencode(data).encode("utf-8")
        url = self._config["base_url"] + path
        headers = {
            "Accept": "application/json",
            "Content-Type": "application/x-www-form-urlencoded",
            "User-Agent": "OrpheusMonitor/1.0",
        }
        if token:
            headers["X-User-Auth-Token"] = token
        status, raw = self._http("POST", url, headers=headers, body=body)
        return status, _json_body(raw)

    def _secret_candidates(self) -> list[str]:
        configured = list(self._config["secrets"])
        with self._lock:
            active = self._active_secret
        if active and active in configured:
            return [active] + [s for s in configured if s != active]
        return configured

    @staticmethod
    def _sign_get_file_url(track_id: str, fmt_id: int, secret: str, ts: int) -> str:
        payload = f"trackgetFileUrlformat_id{fmt_id}intentstreamtrack_id{track_id}{ts}{secret}"
        return hashlib.md5(payload.encode("utf-8")).hexdigest()

    @staticmethod
    def _subscription_from_user(user: dict) -> dict:
        if not isinstance(user, dict):
            return {"subscription_plan": "", "subscription_expires_at": "", "subscription_canceled": False, "subscription_is_rolling": False}
        sub = user.get("subscription") if isinstance(user.get("subscription"), dict) else {}
        cred = user.get("credential") if isinstance(user.get("credential"), dict) else {}
        params = cred.get("parameters") if isinstance(cred.get("parameters"), dict) else {}
        end_raw = str(sub.get("end_date") or "").strip()
        end_date = end_raw[:10] if re.match(r"^\d{4}-\d{2}-\d{2}", end_raw) else ""
        plan = str(params.get("label") or sub.get("offer") or "").strip()
        return {
            "subscription_plan": plan,
            "subscription_expires_at": end_date,
            "subscription_canceled": bool(sub.get("is_canceled") is True),
            "subscription_is_rolling": False,
        }

    def _verify_user_token(self, token: str) -> tuple[dict | None, int, str | None]:
        status, body = self._get("/user/get", {}, token=token)
        if status in (401, 403):
            return None, status, "invalid_credentials"
        if status == 429:
            return None, status, "rate_limited"
        if status != 200 or not body:
            return None, status, "upstream_unavailable"
        user = body.get("user") if isinstance(body.get("user"), dict) else body
        raw_email = user.get("email") if isinstance(user.get("email"), str) else ""
        return {
            "user_token": token,
            "email_mask": _mask_email(raw_email) if raw_email else "Qobuz",
            "expires_at": self._clock() + STATE_TTL_S,
            "available_quality": self._quality_from_user(user),
            **self._subscription_from_user(user),
        }, 200, None

    def _login(self, email: str, password: str) -> tuple[dict | None, str | None]:
        status, body = self._post_form(
            "/user/login",
            {"email": email, "password": password},
        )
        if status in (400, 401, 403):
            msg = str((body or {}).get("message") or "").lower()
            if any(w in msg for w in ("disabled", "captcha", "blocked", "forbidden", "app_id", "invalid app")):
                return None, "password_login_disabled"
            return None, "invalid_credentials"
        if status == 429:
            return None, "rate_limited"
        if status != 200 or not body:
            return None, "upstream_unavailable"
        token = body.get("user_auth_token")
        if not isinstance(token, str) or not token:
            return None, "invalid_credentials"
        user = body.get("user") if isinstance(body.get("user"), dict) else {}
        raw_email = user.get("email") if isinstance(user.get("email"), str) else email
        quality = self._quality_from_user(user)
        return {
            "user_token": token,
            "email_mask": _mask_email(raw_email),
            "expires_at": self._clock() + STATE_TTL_S,
            "available_quality": quality,
            **self._subscription_from_user(user),
        }, None

    @staticmethod
    def _quality_from_user(user: dict) -> str:
        cred = user.get("credential") if isinstance(user, dict) else None
        if isinstance(cred, dict):
            params = cred.get("parameters")
            if isinstance(params, dict):
                if params.get("hires_streaming") is True or params.get("hires_purchases_streaming") is True:
                    return "hires"
                if params.get("lossless_streaming") is True and params.get("hires_streaming") is False:
                    return "cd"
        blob = json.dumps(user, ensure_ascii=False).lower()
        if "hi-res" in blob or "hires" in blob or "studio" in blob or "sublime" in blob or "24-bit" in blob:
            return "hires"
        return "cd"

    # ── connect flow ──────────────────────────────────────────────────────────
    def connect_start(self) -> tuple[dict, int]:
        with self._lock:
            if not self._config_ok:
                return {"error": "provider_unconfigured", "detail": _MSG_NOT_CONFIGURED}, 409
            now = self._clock()
            for op_id in [k for k, v in self._ops.items() if v["expires_at"] <= now]:
                self._ops.pop(op_id, None)
            if len(self._ops) >= MAX_PENDING_OPS:
                return {"error": "too_many_operations",
                        "detail": "Слишком много незавершённых операций подключения"}, 409
            op_id = "op_" + secrets.token_urlsafe(18)
            self._ops[op_id] = {"op_id": op_id, "expires_at": now + OP_TTL_S}
            return {
                "operation": {
                    "op_id": op_id,
                    "source_id": self.id,
                    "method": "password",
                    "fields": ["email", "password"],
                    "expires_in": OP_TTL_S,
                }
            }, 200

    def connect_complete(self, op_id: str, payload: dict) -> tuple[dict, int]:
        if not isinstance(op_id, str) or not op_id:
            return {"error": "invalid_operation", "detail": _MSG_OPERATION_GONE}, 409
        with self._lock:
            op = self._ops.get(op_id)
            if op is None or op["expires_at"] <= self._clock():
                return {"error": "invalid_operation", "detail": _MSG_OPERATION_GONE}, 409
            self._ops.pop(op_id, None)
            if not self._config_ok:
                return {"error": "provider_unconfigured", "detail": _MSG_NOT_CONFIGURED}, 409

        token = payload.get("token")
        if isinstance(token, str) and token.strip():
            # Browser sign-in: the owner's live session token, verified against /user/get.
            token = token.strip()
            if not re.fullmatch(r"[A-Za-z0-9_\-]{16,200}", token):
                return {"error": "invalid_credentials", "detail": "Токен Qobuz имеет неверный вид"}, 400
            creds, _status, error = self._verify_user_token(token)
            if creds is None:
                if error == "rate_limited":
                    return {"error": "rate_limited", "detail": "Qobuz ограничил частоту проверок"}, 429
                if error == "invalid_credentials":
                    return {"error": "invalid_credentials", "detail": "Qobuz не принял токен"}, 409
                return {"error": "upstream_unavailable", "detail": "Qobuz недоступен"}, 502
            with self._lock:
                if not self._store(creds):
                    return {"error": "storage_error", "detail": _MSG_STORAGE}, 409
                self._last_error_code = None
                self._last_error_detail = None
                return {"source": self._status_locked()}, 200

        email = payload.get("email")
        password = payload.get("password")
        if not isinstance(email, str) or not _EMAIL_RE.fullmatch(email.strip()):
            return {"error": "invalid_credentials", "detail": _MSG_BAD_PASSWORD}, 400
        if not isinstance(password, str) or not 1 <= len(password) <= 256:
            return {"error": "invalid_credentials", "detail": _MSG_BAD_PASSWORD}, 400

        try:
            creds, error = self._login(email.strip(), password)
        except Exception:
            creds, error = None, "upstream_unavailable"
        if creds is None:
            if error == "rate_limited":
                return {"error": "rate_limited", "detail": "Qobuz ограничил частоту входов"}, 429
            if error == "password_login_disabled":
                return {"error": "password_login_disabled", "detail": _MSG_LOGIN_DISABLED}, 409
            if error == "invalid_credentials":
                return {"error": "invalid_credentials", "detail": _MSG_BAD_PASSWORD}, 409
            return {"error": "upstream_unavailable", "detail": "Qobuz недоступен"}, 502

        with self._lock:
            if not self._store(creds):
                return {"error": "storage_error", "detail": _MSG_STORAGE}, 409
            self._last_error_code = None
            self._last_error_detail = None
            return {"source": self._status_locked()}, 200

    def connect_cancel(self, op_id: str) -> tuple[dict, int]:
        with self._lock:
            cancelled = isinstance(op_id, str) and bool(self._ops.pop(op_id, None))
            return {"source": self._status_locked(), "cancelled": cancelled}, 200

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
        with self._lock:
            self._last_error_code = "session_expired"
            self._last_error_detail = _MSG_SESSION_EXPIRED
        return False

    # ── check ─────────────────────────────────────────────────────────────────
    @staticmethod
    def _default_probe_stream(url: str, timeout: float = 10.0) -> tuple[int, bytes]:
        request = urllib.request.Request(
            url,
            headers={"Range": "bytes=0-15", "User-Agent": "OrpheusMonitor/1.0"},
            method="GET",
        )
        try:
            with urllib.request.urlopen(request, timeout=timeout) as response:
                return response.status, response.read(16)
        except urllib.error.HTTPError as exc:
            return exc.code, b""
        except Exception:
            return 0, b""

    def _probe_flac_delivery(self) -> bool | None:
        if self._probe_stream is None:
            return None
        outcome = self.resolve({
            "isrc": "USQX91300108",
            "title": "Get Lucky",
            "artist": "Daft Punk",
            "version": "",
            "duration_ms": 369000,
            "quality": "cd",
        }, trust_scope="owner_granted")
        if not outcome.ok or not outcome.media_url:
            return False
        status, head = self._probe_stream(outcome.media_url)
        return status in (200, 206) and head[:4] == b"fLaC"

    def check(self) -> dict:
        with self._lock:
            state, _label, _mask = self._state_locked()
            if not self._config_ok:
                self._last_check_at = self._clock()
                self._last_check_ok = False
                self._last_error_code = "provider_unconfigured"
                self._last_error_detail = _MSG_NOT_CONFIGURED
                return {"ok": False, "state": state, "error_code": "provider_unconfigured",
                        "detail": _MSG_NOT_CONFIGURED, "catalog_ok": False, "file_check_ok": False}
            if self._creds is None:
                self._last_check_at = self._clock()
                self._last_check_ok = False
                self._last_error_code = "not_connected"
                self._last_error_detail = _MSG_NOT_CONNECTED
                return {"ok": False, "state": state, "error_code": "not_connected",
                        "detail": _MSG_NOT_CONNECTED, "catalog_ok": False, "file_check_ok": False}
            token = self._creds["user_token"]

        creds, status, error = self._verify_user_token(token)
        with self._lock:
            self._last_check_at = self._clock()
            if creds is not None:
                # Refresh account mask / subscription quality and rolling expiry on live /user/get success.
                updated = dict(self._creds or creds)
                if creds.get("email_mask") and creds["email_mask"] != "Qobuz":
                    updated["email_mask"] = creds["email_mask"]
                if creds.get("available_quality"):
                    updated["available_quality"] = creds["available_quality"]
                for key in ("subscription_plan", "subscription_expires_at", "subscription_canceled", "subscription_is_rolling"):
                    if key in creds:
                        updated[key] = creds[key]
                updated["expires_at"] = self._clock() + STATE_TTL_S
                self._store(updated)
                self._last_check_ok = True
                self._last_error_code = None
                self._last_error_detail = None
        if creds is not None:
            file_ok = self._probe_flac_delivery()
            with self._lock:
                self._last_file_check_ok = file_ok
                if file_ok is True:
                    detail = "Аккаунт Qobuz доступен · выдача FLAC подтверждена"
                elif file_ok is False:
                    detail = "Аккаунт Qobuz доступен, но выдача FLAC не подтверждена"
                else:
                    detail = "Аккаунт Qobuz доступен"
                return {"ok": True, "state": "connected", "error_code": None,
                        "detail": detail, "catalog_ok": True, "file_check_ok": bool(file_ok)}
        with self._lock:
            if error == "invalid_credentials" or status in (401, 403):
                self._delete_state_locked()
                self._last_check_ok = False
                self._last_error_code = "session_expired"
                self._last_error_detail = _MSG_SESSION_EXPIRED
                return {"ok": False, "state": "expired", "error_code": "session_expired",
                        "detail": _MSG_SESSION_EXPIRED, "catalog_ok": False, "file_check_ok": False}
            if error == "rate_limited" or status == 429:
                self._last_check_ok = False
                self._last_error_code = "rate_limited"
                self._last_error_detail = "Qobuz ограничил частоту запросов"
                return {"ok": False, "state": "connected", "error_code": "rate_limited",
                        "detail": self._last_error_detail, "catalog_ok": False, "file_check_ok": False}
            self._last_check_ok = False
            self._last_error_code = "upstream_unavailable"
            self._last_error_detail = "Qobuz недоступен"
            return {"ok": False, "state": "connected", "error_code": "upstream_unavailable",
                    "detail": self._last_error_detail, "catalog_ok": False, "file_check_ok": False}

    # ── resolve ───────────────────────────────────────────────────────────────
    @staticmethod
    def _wanted_plan(quality: str) -> list[int] | None:
        """Format ladder for the requested quality; None means the class is unsupported."""
        if quality in ("cd", "flac"):
            return [FORMAT_CD, FORMAT_HIRES_192, FORMAT_HIRES_96]
        if quality == "hi-res":
            return [FORMAT_HIRES_192, FORMAT_HIRES_96, FORMAT_CD]
        if quality in ("aac320", "lossy", "medium"):
            return [FORMAT_MP3_320]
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
    ) -> tuple[list[tuple[int, int, dict]], list[tuple[int, int, dict]], dict | None, int]:
        mine_artists = _artists_list(artist)
        want_title_mods = _version_modifiers(title)
        tier1: list[tuple[int, int, dict]] = []
        tier2: list[tuple[int, int, dict]] = []
        best_any = None
        best_any_score = -1

        for item in items:
            if not isinstance(item.get("id"), (str, int)):
                continue
            item_isrc = str(item.get("isrc") or "").strip().upper()
            item_version = str(item.get("version") or "").strip()
            item_duration = _duration_ms(item.get("duration"))
            item_title = item.get("title") if isinstance(item.get("title"), str) else ""
            item_artist_list = _item_artists(item)

            isrc_exact = bool(isrc and item_isrc == isrc.upper())
            title_ok, title_pts = _title_matches(item_title, title, artist)
            artist_ok = _same_artist(mine_artists, item_artist_list)

            score = 0
            if isrc_exact:
                score += 100
            score += title_pts
            if artist and mine_artists and artist_ok:
                score += 20

            version_ok = _versions_compatible(item_version, want_version)
            if version_ok and not want_version:
                found_mods = _version_modifiers(f"{item_title} {item_version}")
                extra_title_mods = found_mods - want_title_mods
                missing_title_mods = want_title_mods - found_mods
                if extra_title_mods or missing_title_mods:
                    version_ok = False
            if _norm(item_version) == _norm(want_version):
                score += 20
            elif version_ok:
                score += 10

            dur_near = _duration_near(item_duration, duration_ms)
            dur_wide = _duration_wide(item_duration, duration_ms)
            dur_gap = abs(item_duration - duration_ms) if (duration_ms and item_duration) else 0
            if duration_ms and item_duration and dur_near:
                score += 25
            elif duration_ms and item_duration and dur_wide:
                score += 10

            if score > best_any_score:
                best_any, best_any_score = item, score

            if not version_ok:
                continue
            if not (isrc_exact or (title_ok and artist_ok)):
                continue
            if dur_near:
                tier1.append((score, dur_gap, item))
            elif dur_wide and (isrc_exact or title_pts >= 28):
                tier2.append((score, dur_gap, item))

        tier1.sort(key=lambda row: (-row[0], row[1]))
        tier2.sort(key=lambda row: (-row[0], row[1]))
        return tier1, tier2, best_any, best_any_score

    def _find_candidates(self, query: dict, token: str) -> tuple[list[dict], ResolveOutcome | None]:
        isrc = str(query.get("isrc") or "").strip()
        title = str(query.get("title") or "").strip()
        artist = str(query.get("artist") or "").strip()
        want_version = str(query.get("version") or "").strip()
        duration_ms = int(query.get("duration_ms") or 0)

        clean_title = _core_title(title) or title
        no_feat_title = _core_no_feat(title)
        lead_artist = artist.split(",")[0].strip() if artist else ""
        clean_artist = _strip_artist_plus_suffix(lead_artist)
        prefixed = _split_title_prefix(title)

        query_specs: list[tuple[str, str]] = []
        seen_q: set[str] = set()

        def add_q(q_str: str, match_title: str) -> None:
            q_clean = re.sub(r"\s+", " ", q_str).strip()
            if q_clean and q_clean not in seen_q:
                seen_q.add(q_clean)
                query_specs.append((q_clean, match_title))

        if isrc:
            add_q(isrc, title)
        meta_query = (clean_title + (" " + lead_artist if lead_artist else "")).strip()
        add_q(meta_query or (title + (" " + artist if artist else "")).strip(), title)
        if no_feat_title:
            add_q((no_feat_title + (" " + clean_artist if clean_artist else "")).strip(), title)
        if prefixed:
            add_q((_core_no_feat(prefixed[1]) + (" " + clean_artist if clean_artist else "")).strip(), prefixed[1])
        if _has_non_latin(title) and clean_artist and duration_ms > 0:
            add_q(clean_artist, title)

        if not query_specs:
            return [], ResolveOutcome(ok=False, http_status=400, error_code="bad_request",
                                      detail="Нет ни ISRC, ни названия", source_id=self.id)

        items: list[dict] = []
        seen_ids: set[str] = set()
        tier1: list[tuple[int, int, dict]] = []
        tier2: list[tuple[int, int, dict]] = []
        best_any = None
        best_any_score = -1

        for search_for, match_title in query_specs:
            status, body = self._get("/catalog/search",
                                     {"query": search_for, "limit": 25, "type": "tracks"},
                                     token=token)
            if status in (401, 403):
                return [], ResolveOutcome(ok=False, http_status=401, error_code="session_expired",
                                          detail=_MSG_SESSION_EXPIRED, source_id=self.id)
            if status == 429:
                return [], ResolveOutcome(ok=False, http_status=429, error_code="rate_limited",
                                          detail="Qobuz ограничил частоту запросов", retry_after=30,
                                          source_id=self.id)
            if status == 0:
                return [], ResolveOutcome(ok=False, http_status=504, error_code="upstream_timeout",
                                          detail="Qobuz не ответил", source_id=self.id)
            if status != 200 or not body:
                return [], ResolveOutcome(ok=False, http_status=503, error_code="upstream_unavailable",
                                          detail="Qobuz недоступен", source_id=self.id)
            tracks = body.get("tracks")
            found = tracks.get("items") if isinstance(tracks, dict) else None
            if isinstance(found, list):
                for it in found:
                    if not isinstance(it, dict) or it.get("streamable") is False:
                        continue
                    item_id = it.get("id")
                    if not isinstance(item_id, (str, int)):
                        continue
                    key = str(item_id)
                    if key not in seen_ids:
                        seen_ids.add(key)
                        items.append(it)

            if items:
                tier1, tier2, best_any, best_any_score = self._score_candidates(
                    items,
                    isrc=isrc,
                    title=match_title,
                    artist=artist,
                    want_version=want_version,
                    duration_ms=duration_ms,
                )
                # Stop early only when a strict near-duration valid match is already found.
                if tier1:
                    break

        if not tier1 and not tier2 and _has_non_latin(title) and artist and duration_ms > 0 and items:
            mine_artists = _artists_list(artist)
            want_mods = _version_modifiers(f"{title} {want_version}")
            unique_nl = []
            for it in items:
                it_dur = _duration_ms(it.get("duration"))
                if not it_dur or abs(it_dur - duration_ms) > 4000:
                    continue
                if not _same_artist(mine_artists, _item_artists(it)):
                    continue
                extra_mods = _version_modifiers(str(it.get("title") or "")) - want_mods
                if extra_mods or not _versions_compatible(str(it.get("version") or ""), want_version):
                    continue
                unique_nl.append(it)
            if len(unique_nl) == 1:
                tier1.append((10, abs(_duration_ms(unique_nl[0].get("duration")) - duration_ms), unique_nl[0]))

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
                        return self._find_candidates(retry_q, token)

        if not items:
            return [], ResolveOutcome(ok=False, http_status=404, error_code="not_found",
                                      detail="Запись не найдена в Qobuz", source_id=self.id)

        candidates: list[dict] = []
        picked_ids: set[str] = set()
        for _score, _gap, cand in tier1 + tier2:
            cid = str(cand.get("id"))
            if cid in picked_ids:
                continue
            picked_ids.add(cid)
            candidates.append(cand)
            if len(candidates) >= MAX_CANDIDATES:
                break

        if candidates:
            return candidates, None

        if best_any is None or best_any_score <= 0:
            return [], ResolveOutcome(ok=False, http_status=404, error_code="not_found",
                                      detail="Запись не найдена в Qobuz", source_id=self.id)
        best_title_ok, _ = _title_matches(
            str(best_any.get("title") or ""), title, artist
        )
        if isrc and str(best_any.get("isrc") or "").strip().upper() != isrc.upper() and not best_title_ok:
            return [], ResolveOutcome(ok=False, http_status=422, error_code="isrc_mismatch",
                                      detail="ISRC не совпадает у найденной записи", source_id=self.id)
        got_duration = _duration_ms(best_any.get("duration"))
        if duration_ms and got_duration and not _duration_near(got_duration, duration_ms):
            return [], ResolveOutcome(ok=False, http_status=422, error_code="duration_mismatch",
                                      detail="Длительность найденной записи не совпадает", source_id=self.id)
        best_ver = str(best_any.get("version") or "").strip()
        if not _versions_compatible(best_ver, want_version) or (
            not want_version and (_version_modifiers(str(best_any.get("title") or "")) - _version_modifiers(title))
        ):
            return [], ResolveOutcome(ok=False, http_status=422, error_code="version_mismatch",
                                      detail="Версия записи не совпадает", source_id=self.id)
        return [], ResolveOutcome(ok=False, http_status=404, error_code="not_found",
                                  detail="Запись не найдена в Qobuz", source_id=self.id)

    def _find_track(self, query: dict, token: str) -> tuple[dict | None, ResolveOutcome | None]:
        candidates, error = self._find_candidates(query, token)
        if error is not None or not candidates:
            return None, error
        return candidates[0], None

    def resolve(self, query: dict, trust_scope: str = "owner_granted") -> ResolveOutcome:
        quality = str(query.get("quality") or "cd").strip().lower()
        ladder = self._wanted_plan(quality)
        if ladder is None:
            return ResolveOutcome(ok=False, http_status=422, error_code="quality_unavailable",
                                  detail="Такого качества у Qobuz нет", source_id=self.id)
        with self._lock:
            if not self._config_ok:
                return ResolveOutcome(ok=False, http_status=503, error_code="provider_unconfigured",
                                      detail=_MSG_NOT_CONFIGURED, source_id=self.id)
            if self._creds is None:
                return ResolveOutcome(ok=False, http_status=401, error_code="session_expired",
                                      detail=_MSG_SESSION_EXPIRED, source_id=self.id)
            token = self._creds["user_token"]
            subscription = self._creds.get("available_quality") or "cd"

        candidates, error = self._find_candidates(query, token)
        if error is not None:
            return error

        if subscription != "hires":
            ladder = [fmt for fmt in ladder if fmt in (FORMAT_MP3_320, FORMAT_CD)] or ladder

        secrets_to_try = self._secret_candidates()
        last_error = None
        for track in candidates:
            track_id = str(track.get("id"))
            for fmt_id in ladder:
                status = 0
                body = None
                for secret in secrets_to_try:
                    ts = int(self._clock())
                    sig = self._sign_get_file_url(track_id, fmt_id, secret, ts)
                    status, body = self._get(
                        "/track/getFileUrl",
                        {
                            "track_id": track_id,
                            "format_id": fmt_id,
                            "intent": "stream",
                            "request_ts": ts,
                            "request_sig": sig,
                        },
                        token=token,
                    )
                    if status == 200 and isinstance(body, dict) and isinstance(body.get("url"), str):
                        with self._lock:
                            self._active_secret = secret
                        break
                    if status == 400:
                        msg = str((body or {}).get("message") or "").lower()
                        if "sig" in msg or "request" in msg or "invalid" in msg:
                            continue
                    break

                if status == 200 and isinstance(body, dict) and isinstance(body.get("url"), str):
                    url = body["url"]
                    if not url.startswith("https://"):
                        last_error = ResolveOutcome(ok=False, http_status=502, error_code="upstream_unavailable",
                                                    detail="Qobuz вернул небезопасную ссылку", source_id=self.id)
                        continue
                    is_flac = fmt_id != FORMAT_MP3_320
                    bit_depth = int(body.get("bit_depth") or 0) or (24 if is_flac and fmt_id in (7, 27) else (16 if is_flac else 0))
                    raw_sr = float(body.get("sampling_rate") or 0)
                    if raw_sr > 0:
                        sampling_rate = int(round(raw_sr * 1000)) if raw_sr < 1000 else int(round(raw_sr))
                    else:
                        sampling_rate = 48000 if bit_depth == 24 else 44100
                    quality_id = ("hi-res" if (bit_depth > 16 or sampling_rate > 44100) else "cd") if is_flac else "mp3-320"
                    return ResolveOutcome(
                        ok=True,
                        source_id=self.id,
                        provider=self.label,
                        fmt="flac" if is_flac else "mp3",
                        bit_depth=bit_depth if is_flac else 0,
                        sample_rate=sampling_rate if is_flac else 0,
                        bitrate=0 if is_flac else 320000,
                        duration_ms=_duration_ms(track.get("duration")),
                        version=str(track.get("version") or ""),
                        isrc_matched=bool(query.get("isrc")) and str(track.get("isrc") or "").strip().upper() == str(query.get("isrc") or "").strip().upper(),
                        track_key="qobuz:" + track_id,
                        content_type="audio/flac" if is_flac else "audio/mpeg",
                        media_url=url,
                        upstream_host_suffixes=STREAM_HOST_SUFFIXES,
                        upstream_expires_at=self._clock() + STREAM_LINK_TTL_S,
                        quality_id=quality_id,
                        visibility="public",
                    )
                if status == 401:
                    with self._lock:
                        self._last_error_code = "session_expired"
                        self._last_error_detail = _MSG_SESSION_EXPIRED
                    return ResolveOutcome(ok=False, http_status=401, error_code="session_expired",
                                          detail=_MSG_SESSION_EXPIRED, source_id=self.id)
                if status == 403:
                    last_error = ResolveOutcome(ok=False, http_status=403, error_code="download_forbidden",
                                                detail="Qobuz не разрешил выдачу этой записи", source_id=self.id)
                    continue
                if status == 429:
                    return ResolveOutcome(ok=False, http_status=429, error_code="rate_limited",
                                          detail="Qobuz ограничил частоту запросов", retry_after=30,
                                          source_id=self.id)
                last_error = ResolveOutcome(ok=False, http_status=422, error_code="quality_unavailable",
                                            detail="Qobuz не выдал запись в этом качестве", source_id=self.id)

        return last_error or ResolveOutcome(ok=False, http_status=422, error_code="quality_unavailable",
                                             detail="Запись недоступна в Qobuz", source_id=self.id)

    def is_grant_authorized(self, track_key: str, media_sha256: str, trust_scope: str) -> bool:
        return True
