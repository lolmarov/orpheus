"""Server-side OAuth account adapters for official TIDAL PKCE and Deezer approved-app OAuth.

OAuth is used for account metadata only. This adapter never captures streams or downloads
audio from a subscription, never reports ``configured=True`` for download routing, and never
claims FLAC/audio availability or license coverage. Tokens stay server-side in 0600 files.
"""
from __future__ import annotations

import base64
import hashlib
import json
import math
import os
import re
import secrets
import tempfile
import threading
import time
import urllib.parse
import urllib.request
from pathlib import Path

from adapters import ResolveOutcome, SourceAdapter

PROVIDER_TIDAL = "tidal"
PROVIDER_DEEZER = "deezer"

TIDAL_AUTHORIZE_URL = "https://login.tidal.com/authorize"
TIDAL_TOKEN_URL = "https://auth.tidal.com/v1/oauth2/token"
DEEZER_AUTHORIZE_URL = "https://connect.deezer.com/oauth/auth.php"
DEEZER_TOKEN_URL = "https://connect.deezer.com/oauth/access_token.php"

_FIXED_ENDPOINTS = {TIDAL_TOKEN_URL, DEEZER_TOKEN_URL}
_ALLOWED_HOSTS = {"login.tidal.com", "auth.tidal.com", "connect.deezer.com"}
_PROVIDER_LABELS = {PROVIDER_TIDAL: "TIDAL", PROVIDER_DEEZER: "Deezer"}
_PROVIDERS = {PROVIDER_TIDAL, PROVIDER_DEEZER}

_SOURCE_ID_RE = re.compile(r"[A-Za-z0-9_-]{1,64}")

STATE_TTL_S = 600
HTTP_TIMEOUT_S = 10.0
REFRESH_FAILURE_COOLDOWN_S = 30
MAX_PENDING_OPS = 8
MAX_STATE_LEN = 128
MAX_CODE_LEN = 2048
MAX_TOKEN_LEN = 4096
MAX_SECRET_LEN = 512
MAX_SCOPE_LEN = 512
MAX_REDIRECT_LEN = 2048
MAX_BODY_BYTES = 65536
MAX_FORM_BYTES = 16384
MAX_FORM_FIELDS = 32
DEFAULT_TOKEN_TTL_S = 3600
MAX_TOKEN_TTL_S = 31536000  # 365 days

_NOTE_METADATA = (
    "Только метаданные: OAuth-доступ не предоставляет аудиофайлы "
    "и не подтверждает лицензию."
)
_NOTE_CONFIG = (
    "OAuth-клиент не настроен: проверьте client_id, redirect_uri "
    "(HTTPS, путь /oauth/callback) и scope."
)

_MSG_NOT_CONNECTED = "Аккаунт не подключён"
_MSG_NOT_CONFIGURED = "OAuth-клиент не настроен: проверьте конфигурацию"
_MSG_SESSION_EXPIRED = "Сессия OAuth истекла, требуется повторное подключение"
_MSG_STORAGE_ERROR = "Не удалось сохранить учётные данные OAuth"
_MSG_AUTH_FAILED = "Не удалось завершить OAuth-авторизацию"
_MSG_PENDING = "Ожидается подтверждение авторизации"
_MSG_OPERATION_GONE = "Операция подключения не найдена или истекла"
_MSG_OPERATION_CANCELLED = "Операция подключения отменена"
_MSG_METADATA_ONLY = (
    "OAuth подключён: доступны только метаданные, доступ к аудио не предоставляется"
)


class _NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    """Refuse every HTTP redirect so authorization data cannot be forwarded elsewhere."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def _validate_endpoint(url: str) -> None:
    if not isinstance(url, str) or url not in _FIXED_ENDPOINTS:
        raise ValueError("endpoint not allowed")
    parts = urllib.parse.urlsplit(url)
    if (
        parts.scheme != "https"
        or parts.netloc != parts.hostname
        or parts.hostname not in _ALLOWED_HOSTS
        or parts.username is not None
        or parts.password is not None
        or parts.query
        or parts.fragment
    ):
        raise ValueError("endpoint not allowed")


def _http_post_form(url: str, fields: dict, timeout: float = HTTP_TIMEOUT_S) -> tuple[int, bytes]:
    """POST a bounded form body to a fixed HTTPS endpoint without following redirects."""
    _validate_endpoint(url)
    if not isinstance(fields, dict) or len(fields) > MAX_FORM_FIELDS:
        raise ValueError("invalid form")
    clean: dict[str, str] = {}
    for key, value in fields.items():
        if not isinstance(key, str) or not isinstance(value, str):
            raise ValueError("invalid form field")
        if not key or len(key) > 64 or len(value) > MAX_TOKEN_LEN:
            raise ValueError("invalid form field")
        clean[key] = value
    data = urllib.parse.urlencode(clean).encode("utf-8")
    if len(data) > MAX_FORM_BYTES:
        raise ValueError("form too large")
    req = urllib.request.Request(
        url,
        data=data,
        method="POST",
        headers={
            "Content-Type": "application/x-www-form-urlencoded",
            "Accept": "application/json",
        },
    )
    opener = urllib.request.build_opener(_NoRedirectHandler())
    with opener.open(req, timeout=timeout) as resp:
        status = int(resp.status)
        body = resp.read(MAX_BODY_BYTES + 1)
    if len(body) > MAX_BODY_BYTES:
        raise ValueError("response too large")
    return status, body


def _ascii_clean(value, max_len: int, allow_space: bool = False) -> str | None:
    if not isinstance(value, str):
        return None
    text = value.strip()
    if not text or len(text) > max_len:
        return None
    for ch in text:
        code = ord(ch)
        if allow_space:
            if code < 0x20 or code > 0x7E:
                return None
        elif code <= 0x20 or code >= 0x7F:
            return None
    return text


def _valid_state(value) -> bool:
    return (
        isinstance(value, str)
        and 20 <= len(value) <= MAX_STATE_LEN
        and all(ch.isascii() and (ch.isalnum() or ch in "-_") for ch in value)
    )


def _valid_code(value) -> bool:
    if not isinstance(value, str) or not value or len(value) > MAX_CODE_LEN:
        return False
    return all(0x21 <= ord(ch) <= 0x7E for ch in value)


def _valid_token(value) -> bool:
    return (
        isinstance(value, str)
        and 0 < len(value) <= MAX_TOKEN_LEN
        and all(0x21 <= ord(ch) <= 0x7E for ch in value)
    )


def _valid_redirect_uri(value) -> str | None:
    uri = _ascii_clean(value, MAX_REDIRECT_LEN, allow_space=False)
    if not uri:
        return None
    try:
        parts = urllib.parse.urlsplit(uri)
        port = parts.port
    except ValueError:
        return None
    if (
        parts.scheme != "https"
        or not parts.netloc
        or not parts.hostname
    ):
        return None
    if parts.username is not None or parts.password is not None:
        return None
    if parts.query or parts.fragment or "?" in uri or "#" in uri:
        return None
    if parts.path != "/oauth/callback":
        return None
    host = parts.hostname
    if port is None:
        if parts.netloc != host or ":" in parts.netloc:
            return None
    elif (
        port != 9443
        or not host.endswith(".ts.net")
        or host == ".ts.net"
        or parts.netloc != f"{host}:9443"
    ):
        return None
    return uri


def _parse_config(provider_id: str, config) -> tuple[dict, bool]:
    cfg = {"client_id": "", "client_secret": None, "redirect_uri": "", "scope": ""}
    if not isinstance(config, dict):
        return cfg, False
    client_id = _ascii_clean(config.get("client_id"), 256, allow_space=False)
    redirect_uri = _valid_redirect_uri(config.get("redirect_uri"))
    scope = _ascii_clean(config.get("scope"), MAX_SCOPE_LEN, allow_space=True)
    secret_raw = config.get("client_secret")
    client_secret = None
    secret_ok = True
    if provider_id == PROVIDER_DEEZER:
        secret_ok = False
    if secret_raw is not None:
        if isinstance(secret_raw, str) and 0 < len(secret_raw) <= MAX_SECRET_LEN and all(
            0x21 <= ord(ch) <= 0x7E for ch in secret_raw
        ):
            client_secret = secret_raw
            secret_ok = True
        elif provider_id == PROVIDER_DEEZER:
            secret_ok = False
    if client_id:
        cfg["client_id"] = client_id
    if redirect_uri:
        cfg["redirect_uri"] = redirect_uri
    if scope:
        cfg["scope"] = scope
    cfg["client_secret"] = client_secret
    ok = bool(client_id and redirect_uri and scope and secret_ok)
    return cfg, ok


def _atomic_write_json(path: Path, record: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    payload = json.dumps(record, ensure_ascii=False, sort_keys=True).encode("utf-8")
    fd, tmp_name = tempfile.mkstemp(prefix=".oauth-", suffix=".tmp", dir=str(path.parent))
    try:
        try:
            os.fchmod(fd, 0o600)
        except (AttributeError, OSError):
            pass
        with os.fdopen(fd, "wb") as handle:
            fd = -1
            handle.write(payload)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(tmp_name, path)
        tmp_name = None
        try:
            os.chmod(path, 0o600)
        except OSError:
            pass
    finally:
        if fd >= 0:
            try:
                os.close(fd)
            except OSError:
                pass
        if tmp_name is not None:
            try:
                os.unlink(tmp_name)
            except OSError:
                pass


def _load_credentials(path: Path, provider_id: str, source_id: str) -> dict | None:
    try:
        if not path.is_file() or path.stat().st_size > MAX_BODY_BYTES:
            return None
        obj = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError, UnicodeError, RecursionError):
        return None
    if not isinstance(obj, dict):
        return None
    if obj.get("provider_id") != provider_id:
        return None
    if obj.get("source_id") not in (None, source_id):
        return None
    access = obj.get("access_token")
    refresh = obj.get("refresh_token")
    expires = obj.get("expires_at")
    if not _valid_token(access):
        return None
    if refresh is not None and not _valid_token(refresh):
        return None
    if (
        not isinstance(expires, (int, float))
        or isinstance(expires, bool)
        or not math.isfinite(expires)
    ):
        return None
    try:
        os.chmod(path, 0o600)
    except OSError:
        pass
    return {"access_token": access, "refresh_token": refresh, "expires_at": float(expires)}


def _decode_json_body(body) -> dict | None:
    if not isinstance(body, (bytes, bytearray)) or len(body) > MAX_BODY_BYTES:
        return None
    try:
        obj = json.loads(bytes(body).decode("utf-8"))
    except (ValueError, UnicodeError, RecursionError):
        return None
    return obj if isinstance(obj, dict) else None


def _bound_ttl(value) -> int:
    if value is None or isinstance(value, bool):
        return DEFAULT_TOKEN_TTL_S
    try:
        if isinstance(value, str):
            if not value.isdigit() or len(value) > 12:
                return DEFAULT_TOKEN_TTL_S
            ttl = int(value)
        elif isinstance(value, (int, float)):
            if value != value or value <= 0:
                return DEFAULT_TOKEN_TTL_S
            ttl = int(value)
        else:
            return DEFAULT_TOKEN_TTL_S
    except (ValueError, OverflowError, TypeError):
        return DEFAULT_TOKEN_TTL_S
    if ttl <= 0:
        return DEFAULT_TOKEN_TTL_S
    return min(ttl, MAX_TOKEN_TTL_S)


def _extract_token(data: dict | None) -> dict | None:
    if not isinstance(data, dict):
        return None
    access = data.get("access_token")
    if not _valid_token(access):
        return None
    refresh = data.get("refresh_token")
    if not _valid_token(refresh):
        refresh = None
    ttl = _bound_ttl(data.get("expires_in", data.get("expires")))
    return {"access_token": access, "refresh_token": refresh, "expires_in": ttl}


def _pkce_pair() -> tuple[str, str]:
    verifier = secrets.token_urlsafe(64)
    digest = hashlib.sha256(verifier.encode("ascii")).digest()
    challenge = base64.urlsafe_b64encode(digest).rstrip(b"=").decode("ascii")
    return verifier, challenge


class OAuthAccount(SourceAdapter):
    """OAuth account metadata adapter with per-instance state and server-only tokens."""

    role = "metadata"
    configured = False

    def __init__(
        self,
        source_id: str,
        provider_id: str,
        label: str,
        config: dict,
        state_dir: Path,
        clock=time.time,
    ):
        if not isinstance(source_id, str) or not _SOURCE_ID_RE.fullmatch(source_id):
            raise ValueError("invalid source_id")
        pid = provider_id.strip().lower() if isinstance(provider_id, str) else ""
        if pid not in _PROVIDERS:
            raise ValueError("unsupported provider")
        if not callable(clock):
            raise ValueError("invalid clock")

        self.id = source_id
        self.provider_id = pid
        label_text = label.strip() if isinstance(label, str) else ""
        self.label = label_text[:128] or _PROVIDER_LABELS[pid]
        self.role = "metadata"
        self.configured = False

        self._clock = clock
        self._state_dir = Path(state_dir)
        self._token_path = self._state_dir / f"{source_id}.oauth.json"
        self._config, self._config_ok = _parse_config(pid, config)

        self._lock = threading.RLock()
        self._cond = threading.Condition(self._lock)
        self._refreshing = False
        self._refresh_gen = 0
        self._refresh_cooldown_until = 0.0
        self._refresh_cooldown_creds: dict | None = None
        self._epoch = 0

        self._creds: dict | None = _load_credentials(self._token_path, pid, source_id)
        self._ops: dict[str, dict] = {}
        self._state_to_op: dict[str, str] = {}
        self._inflight: dict[str, str] = {}

        self._last_check_at: float | None = None
        self._last_check_ok: bool | None = None
        self._last_error_code: str | None = None
        self._last_error_detail: str | None = None

    # ── status / check ──────────────────────────────────────────────────────
    def _note_locked(self) -> str:
        if self._config_ok:
            return _NOTE_METADATA
        suffix = " и client_secret" if self.provider_id == PROVIDER_DEEZER else ""
        return f"{_NOTE_METADATA} {_NOTE_CONFIG}{suffix}."

    def _status_locked(self) -> dict:
        connected = self._creds is not None
        now = self._clock()
        if not connected:
            state = "not_connected"
            state_label = _MSG_NOT_CONNECTED
            account_mask = None
        elif self._creds["expires_at"] <= now:
            state = "expired"
            state_label = "Сессия OAuth истекла"
            account_mask = f"{_PROVIDER_LABELS[self.provider_id]} (OAuth)"
        else:
            state = "connected"
            state_label = "OAuth подключён (только метаданные)"
            account_mask = f"{_PROVIDER_LABELS[self.provider_id]} (OAuth)"
        return {
            "id": self.id,
            "label": self.label,
            "role": self.role,
            "configured": False,
            "provider_id": self.provider_id,
            "can_connect": bool(self._config_ok),
            "note": self._note_locked(),
            "state": state,
            "state_label": state_label,
            "account_mask": account_mask,
            "capabilities": [],
            "session_expires_at": self._creds["expires_at"] if connected else None,
            "last_check_at": self._last_check_at,
            "last_check_ok": self._last_check_ok,
            "last_error_code": self._last_error_code,
            "last_error_detail": self._last_error_detail,
        }

    def status(self) -> dict:
        with self._cond:
            return self._status_locked()

    def _check_result(self, ok: bool, state: str, error_code: str | None, detail: str) -> dict:
        return {
            "ok": ok,
            "catalog_ok": False,
            "file_check_ok": False,
            "state": state,
            "error_code": error_code,
            "detail": detail,
            "metadata_only": True,
        }

    def check(self) -> dict:
        with self._cond:
            now = self._clock()
            self._last_check_at = now
            if not self._config_ok:
                self._last_check_ok = False
                self._last_error_code = "provider_unconfigured"
                self._last_error_detail = _MSG_NOT_CONFIGURED
                state = "not_connected" if self._creds is None else (
                    "expired" if self._creds["expires_at"] <= now else "connected"
                )
                return self._check_result(False, state, "provider_unconfigured", _MSG_NOT_CONFIGURED)
            if self._creds is None:
                self._last_check_ok = False
                self._last_error_code = "not_connected"
                self._last_error_detail = _MSG_NOT_CONNECTED
                return self._check_result(False, "not_connected", "not_connected", _MSG_NOT_CONNECTED)
            expired = self._creds["expires_at"] <= now

        if expired:
            refreshed = self.refresh_session()
            if not refreshed:
                with self._cond:
                    self._last_check_at = self._clock()
                    self._last_check_ok = False
                    if self._creds is None:
                        self._last_error_code = "not_connected"
                        self._last_error_detail = _MSG_NOT_CONNECTED
                        return self._check_result(False, "not_connected", "not_connected", _MSG_NOT_CONNECTED)
                    code = self._last_error_code or "session_expired"
                    detail = self._last_error_detail or _MSG_SESSION_EXPIRED
                    return self._check_result(False, "expired", code, detail)

        with self._cond:
            self._last_check_at = self._clock()
            if self._creds is None:
                self._last_check_ok = False
                self._last_error_code = "not_connected"
                self._last_error_detail = _MSG_NOT_CONNECTED
                return self._check_result(False, "not_connected", "not_connected", _MSG_NOT_CONNECTED)
            self._last_check_ok = True
            self._last_error_code = None
            self._last_error_detail = None
            return self._check_result(True, "connected", None, _MSG_METADATA_ONLY)

    # ── connect flow ────────────────────────────────────────────────────────
    def _drop_op_locked(self, op_id: str) -> None:
        op = self._ops.pop(op_id, None)
        if op:
            state = op.get("state")
            if isinstance(state, str) and self._state_to_op.get(state) == op_id:
                self._state_to_op.pop(state, None)

    def _prune_ops_locked(self, now: float) -> None:
        for op_id, op in list(self._ops.items()):
            if op["expires_at"] <= now:
                self._drop_op_locked(op_id)

    def connect_start(self) -> tuple[dict, int]:
        with self._cond:
            if not self._config_ok:
                return {"error": "provider_unconfigured", "detail": _MSG_NOT_CONFIGURED}, 409
            now = self._clock()
            self._prune_ops_locked(now)
            if len(self._ops) >= MAX_PENDING_OPS:
                return {
                    "error": "too_many_operations",
                    "detail": "Слишком много незавершённых операций подключения",
                }, 409

            op_id = "op_" + secrets.token_urlsafe(18)
            state = secrets.token_urlsafe(32)
            while state in self._state_to_op:
                state = secrets.token_urlsafe(32)
            cfg = self._config

            if self.provider_id == PROVIDER_TIDAL:
                verifier, challenge = _pkce_pair()
                query = urllib.parse.urlencode(
                    {
                        "response_type": "code",
                        "client_id": cfg["client_id"],
                        "redirect_uri": cfg["redirect_uri"],
                        "state": state,
                        "scope": cfg["scope"],
                        "code_challenge": challenge,
                        "code_challenge_method": "S256",
                    }
                )
                verification_url = f"{TIDAL_AUTHORIZE_URL}?{query}"
            else:
                verifier = ""
                query = urllib.parse.urlencode(
                    {
                        "app_id": cfg["client_id"],
                        "redirect_uri": cfg["redirect_uri"],
                        "perms": cfg["scope"],
                        "state": state,
                    }
                )
                verification_url = f"{DEEZER_AUTHORIZE_URL}?{query}"

            self._ops[op_id] = {
                "op_id": op_id,
                "state": state,
                "code_verifier": verifier,
                "verification_url": verification_url,
                "created_at": now,
                "expires_at": now + STATE_TTL_S,
                "staged_code": None,
            }
            self._state_to_op[state] = op_id
            return {
                "operation": {
                    "op_id": op_id,
                    "source_id": self.id,
                    "verification_url": verification_url,
                    "expires_in": STATE_TTL_S,
                }
            }, 200

    def callback(self, state: str, code: str) -> bool:
        """Stage an authorization result for a pending operation; never performs HTTP."""
        if not _valid_state(state):
            return False
        with self._cond:
            op_id = self._state_to_op.pop(state, None)
            if not op_id:
                return False
            op = self._ops.get(op_id)
            if not op or op.get("state") != state:
                return False
            if op["expires_at"] <= self._clock():
                self._drop_op_locked(op_id)
                return False
            if not _valid_code(code):
                # Denial or malformed result: fail closed and consume the state.
                self._drop_op_locked(op_id)
                return False
            op["staged_code"] = code
            return True

    def _exchange_authorization_code(self, cfg: dict, code: str, verifier: str) -> dict | None:
        if self.provider_id == PROVIDER_TIDAL:
            fields = {
                "grant_type": "authorization_code",
                "client_id": cfg["client_id"],
                "redirect_uri": cfg["redirect_uri"],
                "code": code,
                "code_verifier": verifier,
            }
            if cfg.get("client_secret"):
                fields["client_secret"] = cfg["client_secret"]
            url = TIDAL_TOKEN_URL
        else:
            fields = {
                "app_id": cfg["client_id"],
                "secret": cfg["client_secret"],
                "code": code,
                "output": "json",
            }
            url = DEEZER_TOKEN_URL
        status, body = _http_post_form(url, fields, timeout=HTTP_TIMEOUT_S)
        if status != 200:
            return None
        token = _extract_token(_decode_json_body(body))
        if token is None:
            return None
        return {
            "access_token": token["access_token"],
            "refresh_token": token["refresh_token"],
            "expires_at": self._clock() + token["expires_in"],
        }

    def _store_credentials_locked(self, creds: dict) -> bool:
        record = {
            "version": 1,
            "provider_id": self.provider_id,
            "source_id": self.id,
            "access_token": creds["access_token"],
            "refresh_token": creds.get("refresh_token"),
            "expires_at": creds["expires_at"],
        }
        try:
            _atomic_write_json(self._token_path, record)
        except (OSError, TypeError, ValueError):
            return False
        self._creds = dict(creds)
        self._reset_refresh_cooldown_locked()
        return True

    def _reset_refresh_cooldown_locked(self) -> None:
        self._refresh_cooldown_until = 0.0
        self._refresh_cooldown_creds = None

    def connect_complete(self, op_id: str, payload: dict) -> tuple[dict, int]:
        if not isinstance(op_id, str) or not op_id or len(op_id) > MAX_STATE_LEN:
            return {"error": "invalid_operation", "detail": _MSG_OPERATION_GONE}, 409
        with self._cond:
            now = self._clock()
            self._prune_ops_locked(now)
            op = self._ops.get(op_id)
            if op is None:
                return {"error": "invalid_operation", "detail": _MSG_OPERATION_GONE}, 409
            if op.get("staged_code") is None:
                return {"error": "authorization_pending", "detail": _MSG_PENDING}, 409
            code = op["staged_code"]
            verifier = op["code_verifier"]
            self._drop_op_locked(op_id)
            if not self._config_ok:
                return {"error": "provider_unconfigured", "detail": _MSG_NOT_CONFIGURED}, 409
            cfg = dict(self._config)
            flight_id = secrets.token_hex(8)
            self._inflight[op_id] = flight_id

        new_creds = None
        try:
            new_creds = self._exchange_authorization_code(cfg, code, verifier)
        except Exception:
            new_creds = None

        with self._cond:
            try:
                still_current = self._inflight.get(op_id) == flight_id
                if not still_current:
                    return {"error": "operation_cancelled", "detail": _MSG_OPERATION_CANCELLED}, 409
                if new_creds is None:
                    self._last_error_code = "authorization_failed"
                    self._last_error_detail = _MSG_AUTH_FAILED
                    return {"error": "authorization_failed", "detail": _MSG_AUTH_FAILED}, 409
                if not self._store_credentials_locked(new_creds):
                    self._last_error_code = "storage_error"
                    self._last_error_detail = _MSG_STORAGE_ERROR
                    return {"error": "storage_error", "detail": _MSG_STORAGE_ERROR}, 409
                self._last_error_code = None
                self._last_error_detail = None
                return {"source": self._status_locked()}, 200
            finally:
                if self._inflight.get(op_id) == flight_id:
                    self._inflight.pop(op_id, None)

    def connect_cancel(self, op_id: str) -> tuple[dict, int]:
        cancelled = False
        with self._cond:
            if isinstance(op_id, str) and op_id:
                if op_id in self._ops:
                    self._drop_op_locked(op_id)
                    cancelled = True
                elif op_id in self._inflight:
                    self._inflight.pop(op_id, None)
                    cancelled = True
            return {"source": self._status_locked(), "cancelled": cancelled}, 200

    def disconnect(self) -> dict:
        with self._cond:
            self._epoch += 1
            self._creds = None
            self._reset_refresh_cooldown_locked()
            self._ops.clear()
            self._state_to_op.clear()
            self._inflight.clear()
            self._last_error_code = None
            self._last_error_detail = None
            try:
                if self._token_path.exists():
                    self._token_path.unlink()
            except OSError:
                self._last_error_code = "storage_error"
                self._last_error_detail = _MSG_STORAGE_ERROR
            return self._status_locked()

    # ── refresh ─────────────────────────────────────────────────────────────
    def _exchange_refresh(self, cfg: dict, refresh_token: str) -> dict | None:
        if self.provider_id != PROVIDER_TIDAL:
            return None
        fields = {
            "grant_type": "refresh_token",
            "refresh_token": refresh_token,
            "client_id": cfg["client_id"],
        }
        if cfg.get("client_secret"):
            fields["client_secret"] = cfg["client_secret"]
        status, body = _http_post_form(TIDAL_TOKEN_URL, fields, timeout=HTTP_TIMEOUT_S)
        if status != 200:
            return None
        return _extract_token(_decode_json_body(body))

    def refresh_session(self) -> bool:
        with self._cond:
            seen_gen = self._refresh_gen
            while self._refreshing:
                self._cond.wait(timeout=1.0)
            if self._creds is None:
                return False
            if self._creds["expires_at"] > self._clock():
                return True
            if self._refresh_gen != seen_gen:
                # Another caller already attempted the refresh while we waited.
                return False
            if not self._config_ok:
                self._last_error_code = "provider_unconfigured"
                self._last_error_detail = _MSG_NOT_CONFIGURED
                return False
            if self.provider_id != PROVIDER_TIDAL or not self._creds.get("refresh_token"):
                self._last_error_code = "session_expired"
                self._last_error_detail = _MSG_SESSION_EXPIRED
                return False
            if (
                self._creds is self._refresh_cooldown_creds
                and self._clock() < self._refresh_cooldown_until
            ):
                if self._last_error_code is None:
                    self._last_error_code = "session_expired"
                    self._last_error_detail = _MSG_SESSION_EXPIRED
                return False
            self._refreshing = True
            creds_obj = self._creds
            refresh_token = creds_obj["refresh_token"]
            cfg = dict(self._config)

        result = None
        try:
            result = self._exchange_refresh(cfg, refresh_token)
        except Exception:
            result = None

        committed = False
        with self._cond:
            try:
                self._refresh_gen += 1
                if result is None:
                    self._last_error_code = "session_expired"
                    self._last_error_detail = _MSG_SESSION_EXPIRED
                    if self._creds is creds_obj:
                        self._refresh_cooldown_until = self._clock() + REFRESH_FAILURE_COOLDOWN_S
                        self._refresh_cooldown_creds = creds_obj
                elif self._creds is not creds_obj or self._creds is None:
                    # Session was disconnected or replaced while refreshing: do not resurrect it.
                    committed = False
                else:
                    new_creds = {
                        "access_token": result["access_token"],
                        "refresh_token": result.get("refresh_token") or refresh_token,
                        "expires_at": self._clock() + result["expires_in"],
                    }
                    if self._store_credentials_locked(new_creds):
                        self._last_error_code = None
                        self._last_error_detail = None
                        committed = True
                    else:
                        self._last_error_code = "storage_error"
                        self._last_error_detail = _MSG_STORAGE_ERROR
                        self._refresh_cooldown_until = self._clock() + REFRESH_FAILURE_COOLDOWN_S
                        self._refresh_cooldown_creds = creds_obj
            finally:
                self._refreshing = False
                self._cond.notify_all()
        return committed

    # ── download routing (intentionally unsupported) ────────────────────────
    def diagnostics(self) -> dict:
        st = self.status()
        return {
            "process_ok": True,
            "account_connected": st.get("state") == "connected",
            "catalog_found": False,
            "download_allowed": False,
            "flac_verified": False,
        }

    def resolve(self, query: dict, trust_scope: str = "owner_granted") -> ResolveOutcome:
        return ResolveOutcome(
            ok=False,
            http_status=501,
            error_code="metadata_only",
            detail="OAuth-аккаунт используется только для метаданных; загрузка из подписки не поддерживается",
            source_id=self.id,
        )
