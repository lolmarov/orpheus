"""Server-side TIDAL account: device login, catalog search and a direct stream link.

Official OAuth clients do not get playback rights, so the owner signs in with a device
code (link.tidal.com). The gateway keeps only the session tokens; a phone never sees them.
"""
from __future__ import annotations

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

TIDAL_API = "https://api.tidal.com/v1"
TIDAL_DEVICE_URL = "https://auth.tidal.com/v1/oauth2/device_authorization"
TIDAL_TOKEN_URL = "https://auth.tidal.com/v1/oauth2/token"
STREAM_HOST_SUFFIXES = ("tidal.com", "akamaized.net")

STATE_TTL_S = 12 * 3600
DEVICE_TTL_S = 600
MAX_PENDING_OPS = 8
MAX_RESPONSE_BYTES = 2 * 1024 * 1024
HTTP_TIMEOUT_S = 12.0
DURATION_TOLERANCE_MS = 5000
STREAM_LINK_TTL_S = 3600
DEVICE_POLL_STEP_S = 2.0
DEVICE_POLL_TOTAL_S = 30.0

_SOURCE_ID_RE = re.compile(r"[a-z0-9_]{1,64}")

_MSG_NOT_CONFIGURED = "TIDAL не настроен: нужен client_id в providers.json"
_MSG_NOT_CONNECTED = "Аккаунт TIDAL не подключён"
_MSG_SESSION_EXPIRED = "Сессия TIDAL истекла — войдите снова"
_MSG_STORAGE = "Не удалось сохранить сессию TIDAL"
_MSG_OPERATION_GONE = "Операция входа истекла — начните заново"
_MSG_PENDING = "Вход ещё не подтверждён в браузере"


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
    client_id = str(cfg.get("client_id") or "").strip()
    client_secret = str(cfg.get("client_secret") or "").strip()
    scope = str(cfg.get("scope") or "r_usr w_usr").strip()
    country = str(cfg.get("country_code") or "US").strip().upper()[:2]
    ok = bool(re.fullmatch(r"[A-Za-z0-9_\-]{4,64}", client_id))
    return {
        "client_id": client_id,
        "client_secret": client_secret or None,
        "scope": scope,
        "country_code": country if len(country) == 2 else "US",
        "api": str(cfg.get("api_base") or TIDAL_API).rstrip("/"),
        "device_url": str(cfg.get("device_url") or TIDAL_DEVICE_URL),
        "token_url": str(cfg.get("token_url") or TIDAL_TOKEN_URL),
    }, ok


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
    return re.sub(r"\s+", " ", re.sub(r"[^a-zа-я0-9]+", " ", str(value or "").lower())).strip()


class TidalAccount(SourceAdapter):
    """Owner's TIDAL subscription as a streaming source for the gateway."""

    role = "lossless"

    def __init__(self, source_id: str, label: str, config: dict, state_dir: Path,
                 clock=time.time, http=None, sleep=time.sleep):
        if not isinstance(source_id, str) or not _SOURCE_ID_RE.fullmatch(source_id):
            raise ValueError("invalid source_id")
        self.id = source_id
        self.provider_id = "tidal"
        label_text = label.strip() if isinstance(label, str) else ""
        self.label = label_text[:128] or "TIDAL"
        self.configured = False

        self._clock = clock
        self._http = http or _default_http
        self._sleep = sleep
        self._state_dir = Path(state_dir)
        self._path = self._state_dir / f"{source_id}.tidal.json"
        self._config, self._config_ok = _parse_config(config)
        self.configured = bool(self._config_ok)

        self._lock = threading.RLock()
        self._creds: dict | None = self._load()
        self._ops: dict[str, dict] = {}

        self._last_check_at: float | None = None
        self._last_check_ok: bool | None = None
        self._last_error_code: str | None = None
        self._last_error_detail: str | None = None

    # ── state ─────────────────────────────────────────────────────────────────
    def _load(self) -> dict | None:
        try:
            obj = json.loads(self._path.read_text(encoding="utf-8"))
        except (OSError, ValueError, UnicodeError):
            return None
        if not isinstance(obj, dict) or obj.get("provider_id") != "tidal":
            return None
        token = obj.get("access_token")
        if not isinstance(token, str) or not token:
            return None
        return {
            "access_token": token,
            "refresh_token": obj.get("refresh_token") if isinstance(obj.get("refresh_token"), str) else None,
            "expires_at": float(obj.get("expires_at") or 0.0),
            "account_mask": str(obj.get("account_mask") or "TIDAL"),
            "available_quality": str(obj.get("available_quality") or "cd"),
        }

    def _store(self, creds: dict) -> bool:
        record = {
            "version": 1,
            "provider_id": "tidal",
            "source_id": self.id,
            "access_token": creds["access_token"],
            "refresh_token": creds.get("refresh_token"),
            "expires_at": creds["expires_at"],
            "account_mask": creds["account_mask"],
            "available_quality": creds["available_quality"],
        }
        tmp = None
        try:
            self._state_dir.mkdir(parents=True, exist_ok=True)
            tmp = self._path.with_name(f".{self._path.name}.{secrets.token_hex(4)}.tmp")
            with open(tmp, "w", encoding="utf-8") as handle:
                json.dump(record, handle, ensure_ascii=False)
                handle.flush()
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

    def _state_locked(self) -> tuple[str, str, str | None]:
        if self._creds is None:
            return "not_connected", _MSG_NOT_CONNECTED, None
        if self._creds["expires_at"] and self._creds["expires_at"] <= self._clock():
            return "expired", _MSG_SESSION_EXPIRED, self._creds.get("account_mask")
        return "connected", "Подключено", self._creds.get("account_mask")

    def _status_locked(self) -> dict:
        state, state_label, mask = self._state_locked()
        connected = state == "connected"
        quality = self._creds.get("available_quality") if connected else None
        capabilities = ["flac"] + (["hi-res"] if quality == "hires" else [])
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
    def _post_json(self, url: str, fields: dict) -> tuple[int, dict | None]:
        body = urllib.parse.urlencode(fields).encode("ascii")
        headers = {"Content-Type": "application/x-www-form-urlencoded", "Accept": "application/json"}
        status, raw = self._http("POST", url, headers=headers, body=body)
        return status, _json_body(raw)

    def _api_get(self, path: str, params: dict, token: str | None = None) -> tuple[int, dict | None]:
        query = dict(params)
        url = self._config["api"] + path + "?" + urllib.parse.urlencode(query)
        headers = {
            "Accept": "application/json",
            "X-Tidal-Token": self._config["client_id"],
            "User-Agent": "OrpheusMonitor/1.0",
        }
        if token:
            headers["Authorization"] = "Bearer " + token
        status, raw = self._http("GET", url, headers=headers, body=None)
        return status, _json_body(raw)

    # ── connect flow (device code) ────────────────────────────────────────────
    def connect_start(self) -> tuple[dict, int]:
        with self._lock:
            if not self._config_ok:
                return {"error": "provider_unconfigured", "detail": _MSG_NOT_CONFIGURED}, 409
            now = self._clock()
            for op_id in [k for k, v in self._ops.items() if v["expires_at"] <= now]:
                self._ops.pop(op_id, None)
            if len(self._ops) >= MAX_PENDING_OPS:
                return {"error": "too_many_operations", "detail": "Слишком много операций входа"}, 409

        status, body = self._post_json(self._config["device_url"], {
            "client_id": self._config["client_id"],
            "scope": self._config["scope"],
        })
        if status != 200 or not body:
            if status == 429:
                return {"error": "rate_limited", "detail": "TIDAL ограничил частоту входов"}, 429
            return {"error": "upstream_unavailable", "detail": "TIDAL недоступен"}, 502
        device_code = body.get("deviceCode") or body.get("device_code")
        user_code = body.get("userCode") or body.get("user_code")
        verification = (body.get("verificationUriComplete") or body.get("verification_uri_complete")
                        or body.get("verificationUri") or body.get("verification_uri")
                        or "https://link.tidal.com")
        if not isinstance(device_code, str) or not device_code:
            return {"error": "upstream_unavailable", "detail": "TIDAL не выдал код устройства"}, 502

        op_id = "op_" + secrets.token_urlsafe(18)
        expires_in = min(DEVICE_TTL_S, int(body.get("expiresIn") or body.get("expires_in") or DEVICE_TTL_S))
        with self._lock:
            self._ops[op_id] = {
                "op_id": op_id,
                "device_code": device_code,
                "expires_at": self._clock() + expires_in,
            }
        return {
            "operation": {
                "op_id": op_id,
                "source_id": self.id,
                "method": "device",
                "verification_url": str(verification),
                "user_code": str(user_code or ""),
                "expires_in": expires_in,
            }
        }, 200

    def _token_fields(self, **extra) -> dict:
        fields = {"client_id": self._config["client_id"]}
        if self._config.get("client_secret"):
            fields["client_secret"] = self._config["client_secret"]
        fields.update(extra)
        return fields

    def connect_complete(self, op_id: str, payload: dict) -> tuple[dict, int]:
        with self._lock:
            op = self._ops.get(op_id) if isinstance(op_id, str) else None
            if op is None or op["expires_at"] <= self._clock():
                return {"error": "invalid_operation", "detail": _MSG_OPERATION_GONE}, 409
            device_code = op["device_code"]
            deadline = op["expires_at"]

        tokens = None
        while True:
            fields = self._token_fields(
                grant_type="urn:ietf:params:oauth:grant-type:device_code",
                device_code=device_code,
            )
            status, body = self._post_json(self._config["token_url"], fields)
            if status == 200 and isinstance(body, dict) and isinstance(body.get("access_token"), str):
                tokens = body
                break
            error = str((body or {}).get("error") or "")
            if error in ("authorization_pending", "slow_down"):
                if self._clock() >= deadline:
                    return {"error": "authorization_pending", "detail": _MSG_PENDING}, 409
                self._sleep(DEVICE_POLL_STEP_S)
                continue
            if error in ("expired_token", "access_denied") or status in (400, 401):
                return {"error": "authorization_failed", "detail": "TIDAL отклонил вход"}, 409
            if status == 429:
                return {"error": "rate_limited", "detail": "TIDAL ограничил частоту входов"}, 429
            return {"error": "upstream_unavailable", "detail": "TIDAL недоступен"}, 502

        access = tokens["access_token"]
        refresh = tokens.get("refresh_token") if isinstance(tokens.get("refresh_token"), str) else None
        ttl = int(tokens.get("expires_in") or STATE_TTL_S)
        creds = {
            "access_token": access,
            "refresh_token": refresh,
            "expires_at": self._clock() + max(60, min(ttl, STATE_TTL_S)),
            "account_mask": "TIDAL",
            "available_quality": self._quality_from_token(tokens),
        }
        with self._lock:
            self._ops.pop(op_id, None)
            if not self._store(creds):
                return {"error": "storage_error", "detail": _MSG_STORAGE}, 409
            self._last_error_code = None
            self._last_error_detail = None
            return {"source": self._status_locked()}, 200

    @staticmethod
    def _quality_from_token(tokens: dict) -> str:
        blob = json.dumps(tokens, ensure_ascii=False).lower()
        if "hi_res" in blob or "hires" in blob or "hi-res" in blob or "hifi_plus" in blob:
            return "hires"
        return "cd"

    def connect_cancel(self, op_id: str) -> tuple[dict, int]:
        with self._lock:
            cancelled = isinstance(op_id, str) and bool(self._ops.pop(op_id, None))
            return {"source": self._status_locked(), "cancelled": cancelled}, 200

    def disconnect(self) -> dict:
        with self._lock:
            self._creds = None
            self._ops.clear()
            self._last_error_code = None
            self._last_error_detail = None
            try:
                if self._path.exists():
                    self._path.unlink()
            except OSError:
                self._last_error_code = "storage_error"
                self._last_error_detail = _MSG_STORAGE
            return self._status_locked()

    def refresh_session(self) -> bool:
        with self._lock:
            if self._creds is None or not self._creds.get("refresh_token") or not self._config_ok:
                self._last_error_code = "session_expired"
                self._last_error_detail = _MSG_SESSION_EXPIRED
                return False
            refresh_token = self._creds["refresh_token"]
        status, body = self._post_json(self._config["token_url"], self._token_fields(
            grant_type="refresh_token", refresh_token=refresh_token))
        if status != 200 or not isinstance(body, dict) or not isinstance(body.get("access_token"), str):
            with self._lock:
                self._last_error_code = "session_expired"
                self._last_error_detail = _MSG_SESSION_EXPIRED
            return False
        with self._lock:
            if self._creds is None:
                return False
            new_creds = dict(self._creds)
            new_creds.update({
                "access_token": body["access_token"],
                "refresh_token": body.get("refresh_token") or refresh_token,
                "expires_at": self._clock() + max(60, min(int(body.get("expires_in") or STATE_TTL_S), STATE_TTL_S)),
            })
            return self._store(new_creds)

    # ── check ─────────────────────────────────────────────────────────────────
    def check(self) -> dict:
        with self._lock:
            if not self._config_ok:
                self._last_check_at = self._clock()
                self._last_check_ok = False
                self._last_error_code = "provider_unconfigured"
                self._last_error_detail = _MSG_NOT_CONFIGURED
                return {"ok": False, "state": "not_connected", "error_code": "provider_unconfigured",
                        "detail": _MSG_NOT_CONFIGURED, "catalog_ok": False, "file_check_ok": False}
            state, _label, _mask = self._state_locked()
            if self._creds is None:
                self._last_check_at = self._clock()
                self._last_check_ok = False
                self._last_error_code = "not_connected"
                self._last_error_detail = _MSG_NOT_CONNECTED
                return {"ok": False, "state": state, "error_code": "not_connected",
                        "detail": _MSG_NOT_CONNECTED, "catalog_ok": False, "file_check_ok": False}
            token = self._creds["access_token"]

        status, body = self._api_get("/sessions", {}, token=token)
        with self._lock:
            self._last_check_at = self._clock()
            if status == 200:
                country = str((body or {}).get("countryCode") or "")[:2]
                self._last_check_ok = True
                self._last_error_code = None
                self._last_error_detail = None
                if country and len(country) == 2:
                    self._config["country_code"] = country.upper()
                return {"ok": True, "state": "connected", "error_code": None,
                        "detail": "Аккаунт TIDAL доступен", "catalog_ok": True, "file_check_ok": False}
            if status == 401:
                self._creds = None
                try:
                    if self._path.exists():
                        self._path.unlink()
                except OSError:
                    pass
                self._last_check_ok = False
                self._last_error_code = "session_expired"
                self._last_error_detail = _MSG_SESSION_EXPIRED
                return {"ok": False, "state": "expired", "error_code": "session_expired",
                        "detail": _MSG_SESSION_EXPIRED, "catalog_ok": False, "file_check_ok": False}
            if status == 429:
                self._last_check_ok = False
                self._last_error_code = "rate_limited"
                self._last_error_detail = "TIDAL ограничил частоту запросов"
                return {"ok": False, "state": "connected", "error_code": "rate_limited",
                        "detail": self._last_error_detail, "catalog_ok": False, "file_check_ok": False}
            self._last_check_ok = False
            self._last_error_code = "upstream_unavailable"
            self._last_error_detail = "TIDAL недоступен"
            return {"ok": False, "state": "connected", "error_code": "upstream_unavailable",
                    "detail": self._last_error_detail, "catalog_ok": False, "file_check_ok": False}

    # ── resolve ───────────────────────────────────────────────────────────────
    @staticmethod
    def _wanted_plan(quality: str) -> list[str] | None:
        if quality in ("cd", "flac"):
            return ["LOSSLESS", "HI_RES_LOSSLESS"]
        if quality == "hi-res":
            return ["HI_RES_LOSSLESS", "LOSSLESS"]
        if quality in ("aac320", "lossy", "medium"):
            return ["HIGH"]
        return None

    def _find_track(self, query: dict, token: str) -> tuple[dict | None, ResolveOutcome | None]:
        isrc = str(query.get("isrc") or "").strip()
        title = str(query.get("title") or "").strip()
        artist = str(query.get("artist") or "").strip()
        want_version = str(query.get("version") or "").strip()
        duration_ms = int(query.get("duration_ms") or 0)

        search_for = isrc or (title + (" " + artist if artist else "")).strip()
        if not search_for:
            return None, ResolveOutcome(ok=False, http_status=400, error_code="bad_request",
                                        detail="Нет ни ISRC, ни названия", source_id=self.id)
        status, body = self._api_get(
            "/search/tracks",
            {"query": search_for, "limit": 20, "countryCode": self._config["country_code"]},
            token=token,
        )
        if status == 401:
            return None, ResolveOutcome(ok=False, http_status=401, error_code="session_expired",
                                        detail=_MSG_SESSION_EXPIRED, source_id=self.id)
        if status == 429:
            return None, ResolveOutcome(ok=False, http_status=429, error_code="rate_limited",
                                        detail="TIDAL ограничил частоту запросов", retry_after=30,
                                        source_id=self.id)
        if status == 0:
            return None, ResolveOutcome(ok=False, http_status=504, error_code="upstream_timeout",
                                        detail="TIDAL не ответил", source_id=self.id)
        if status != 200 or not body:
            return None, ResolveOutcome(ok=False, http_status=503, error_code="upstream_unavailable",
                                        detail="TIDAL недоступен", source_id=self.id)

        items = body.get("items")
        if not isinstance(items, list) or not items:
            return None, ResolveOutcome(ok=False, http_status=404, error_code="not_found",
                                        detail="Запись не найдена в TIDAL", source_id=self.id)

        best, best_score = None, -1
        for item in items:
            if not isinstance(item, dict) or not isinstance(item.get("id"), (int, str)):
                continue
            item_isrc = str(item.get("isrc") or "").strip().upper()
            item_title = item.get("title") if isinstance(item.get("title"), str) else ""
            artists = item.get("artists") if isinstance(item.get("artists"), list) else []
            names = " ".join(a.get("name", "") for a in artists if isinstance(a, dict))
            item_duration = _duration_ms(item.get("duration"))
            item_version = str(item.get("version") or "").strip()
            score = 0
            if isrc and item_isrc == isrc.upper():
                score += 100
            if _norm(item_title) == _norm(title):
                score += 30
            elif _norm(title) and _norm(title) in _norm(item_title):
                score += 10
            if artist and _norm(artist) in _norm(names):
                score += 20
            if item_version == want_version:
                score += 20
            if duration_ms and item_duration and abs(item_duration - duration_ms) <= DURATION_TOLERANCE_MS:
                score += 25
            if score > best_score:
                best, best_score = item, score

        if best is None or best_score <= 0:
            return None, ResolveOutcome(ok=False, http_status=404, error_code="not_found",
                                        detail="Запись не найдена в TIDAL", source_id=self.id)
        got_duration = _duration_ms(best.get("duration"))
        if duration_ms and got_duration and abs(got_duration - duration_ms) > DURATION_TOLERANCE_MS:
            return None, ResolveOutcome(ok=False, http_status=422, error_code="duration_mismatch",
                                        detail="Длительность найденной записи не совпадает", source_id=self.id)
        if str(best.get("version") or "").strip() != want_version:
            return None, ResolveOutcome(ok=False, http_status=422, error_code="version_mismatch",
                                        detail="Версия записи не совпадает", source_id=self.id)
        return best, None

    @staticmethod
    def _direct_url(body: dict) -> str:
        """A single-file stream URL, or "" when TIDAL returned a segmented DASH manifest."""
        mime = str(body.get("manifestMimeType") or "").lower()
        raw = body.get("manifest")
        if isinstance(raw, str):
            try:
                manifest = json.loads(raw)
            except (ValueError, TypeError):
                manifest = None
        elif isinstance(raw, dict):
            manifest = raw
        else:
            manifest = None
        if not isinstance(manifest, dict):
            return ""
        urls = manifest.get("urls")
        if not isinstance(urls, list) or not urls:
            return ""
        if "dash" in mime or len(urls) > 1:
            return ""
        url = urls[0]
        return url if isinstance(url, str) and url.startswith("https://") else ""

    def resolve(self, query: dict, trust_scope: str = "owner_granted") -> ResolveOutcome:
        if trust_scope != "owner_granted":
            return ResolveOutcome(ok=False, http_status=403, error_code="download_forbidden",
                                  detail="Личный аккаунт доступен только устройствам владельца",
                                  source_id=self.id)
        quality = str(query.get("quality") or "cd").strip().lower()
        ladder = self._wanted_plan(quality)
        if ladder is None:
            return ResolveOutcome(ok=False, http_status=422, error_code="quality_unavailable",
                                  detail="Такого качества у TIDAL нет", source_id=self.id)
        with self._lock:
            if not self._config_ok:
                return ResolveOutcome(ok=False, http_status=503, error_code="provider_unconfigured",
                                      detail=_MSG_NOT_CONFIGURED, source_id=self.id)
            if self._creds is None:
                return ResolveOutcome(ok=False, http_status=401, error_code="session_expired",
                                      detail=_MSG_SESSION_EXPIRED, source_id=self.id)
            if self._creds["expires_at"] <= self._clock() and not self.refresh_session():
                return ResolveOutcome(ok=False, http_status=401, error_code="session_expired",
                                      detail=_MSG_SESSION_EXPIRED, source_id=self.id)
            token = self._creds["access_token"]

        track, error = self._find_track(query, token)
        if error is not None:
            return error
        if str(self._creds.get("available_quality") or "cd") != "hires":
            ladder = [q for q in ladder if q in ("HIGH", "LOSSLESS")] or ladder

        track_id = str(track.get("id"))
        last_error = None
        for audio_quality in ladder:
            status, body = self._api_get(
                f"/tracks/{track_id}/playbackinfopostpaywall",
                {"audioquality": audio_quality, "playbackmode": "STREAM",
                 "assetpresentation": "FULL", "countryCode": self._config["country_code"]},
                token=token,
            )
            if status == 200 and isinstance(body, dict):
                url = self._direct_url(body)
                if not url:
                    # Segmented Hi-Res stream: not proxied today, try the next ladder step.
                    last_error = ResolveOutcome(ok=False, http_status=422, error_code="quality_unavailable",
                                                detail="TIDAL отдал сегментированный поток", source_id=self.id)
                    continue
                is_flac = audio_quality != "HIGH"
                bit_depth = 24 if audio_quality == "HI_RES_LOSSLESS" else (16 if is_flac else 0)
                sample_rate = 96000 if bit_depth == 24 else (44100 if is_flac else 0)
                quality_id = "hi-res" if bit_depth == 24 else ("cd" if is_flac else "aac-320")
                return ResolveOutcome(
                    ok=True,
                    source_id=self.id,
                    provider=self.label,
                    fmt="flac" if is_flac else "m4a",
                    bit_depth=bit_depth,
                    sample_rate=sample_rate,
                    bitrate=0 if is_flac else 320000,
                    duration_ms=_duration_ms(track.get("duration")),
                    version=str(track.get("version") or ""),
                    isrc_matched=bool(query.get("isrc")) and str(track.get("isrc") or "").strip().upper() == str(query.get("isrc") or "").strip().upper(),
                    track_key="tidal:" + track_id,
                    content_type="audio/flac" if is_flac else "audio/mp4",
                    media_url=url,
                    upstream_host_suffixes=STREAM_HOST_SUFFIXES,
                    upstream_expires_at=self._clock() + STREAM_LINK_TTL_S,
                    quality_id=quality_id,
                    visibility="private",
                )
            if status == 401:
                with self._lock:
                    self._last_error_code = "session_expired"
                    self._last_error_detail = _MSG_SESSION_EXPIRED
                return ResolveOutcome(ok=False, http_status=401, error_code="session_expired",
                                      detail=_MSG_SESSION_EXPIRED, source_id=self.id)
            if status == 429:
                return ResolveOutcome(ok=False, http_status=429, error_code="rate_limited",
                                      detail="TIDAL ограничил частоту запросов", retry_after=30,
                                      source_id=self.id)
            last_error = ResolveOutcome(ok=False, http_status=422, error_code="quality_unavailable",
                                        detail="TIDAL не выдал запись в этом качестве", source_id=self.id)

        return last_error or ResolveOutcome(ok=False, http_status=422, error_code="quality_unavailable",
                                             detail="Запись недоступна в TIDAL", source_id=self.id)

    def is_grant_authorized(self, track_key: str, media_sha256: str, trust_scope: str) -> bool:
        return trust_scope == "owner_granted"
