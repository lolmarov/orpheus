"""Source adapter contract, synthetic TestSourceAdapter, and unconnected placeholders."""
import re
import secrets
import threading
import time
from dataclasses import dataclass, field


def _norm(value: str) -> str:
    return re.sub(r"\s+", " ", re.sub(r"[^a-z0-9\s]", " ", (value or "").lower())).strip()


def make_synthetic_flac(duration_s: int = 180, sample_rate: int = 96000, bit_depth: int = 24) -> bytes:
    """Build a minimal valid fLaC STREAMINFO header for synthetic tests (no real audio)."""
    total_samples = max(1, duration_s * sample_rate)
    channels_minus_1 = 1  # stereo
    bps_minus_1 = max(3, min(31, bit_depth - 1))
    # 8 bytes: sample_rate (20b) | channels-1 (3b) | bps-1 (5b) | total_samples (36b)
    packed = (
        ((sample_rate & 0xFFFFF) << 44)
        | ((channels_minus_1 & 0x7) << 41)
        | ((bps_minus_1 & 0x1F) << 36)
        | (total_samples & 0xFFFFFFFFF)
    )
    streaminfo = (
        (4096).to_bytes(2, "big")
        + (4096).to_bytes(2, "big")
        + (0).to_bytes(3, "big")
        + (0).to_bytes(3, "big")
        + packed.to_bytes(8, "big")
        + (b"\x00" * 16)
    )
    # Metadata block header: 0x80 (last-metadata-block + STREAMINFO=0) + 24-bit length (34)
    return b"fLaC" + bytes([0x80, 0x00, 0x00, 34]) + streaminfo


@dataclass
class ResolveOutcome:
    ok: bool
    http_status: int = 200
    error_code: str = ""
    detail: str = ""
    retry_after: int = 0
    source_id: str = ""
    provider: str = ""
    fmt: str = ""
    bit_depth: int = 0
    sample_rate: int = 0
    bitrate: int = 0
    duration_ms: int = 0
    version: str = ""
    isrc_matched: bool = False
    track_key: str = ""
    content_type: str = "audio/flac"
    media_bytes: bytes = b""


class SourceAdapter:
    """Contract for server-side music source adapters."""

    id: str = ""
    label: str = ""
    role: str = "lossless"
    configured: bool = False

    def status(self) -> dict:
        raise NotImplementedError

    def check(self) -> dict:
        raise NotImplementedError

    def connect_start(self) -> tuple[dict, int]:
        raise NotImplementedError

    def connect_complete(self, op_id: str, payload: dict) -> tuple[dict, int]:
        raise NotImplementedError

    def connect_cancel(self, op_id: str) -> tuple[dict, int]:
        raise NotImplementedError

    def disconnect(self) -> dict:
        raise NotImplementedError

    def refresh_session(self) -> bool:
        raise NotImplementedError

    def resolve(self, query: dict) -> ResolveOutcome:
        raise NotImplementedError


class UnconnectedPlaceholderAdapter(SourceAdapter):
    """Explicit unconnected placeholder until owner configures a real provider & verifies license."""

    def __init__(self, source_id: str, label: str, role: str = "lossless"):
        self.id = source_id
        self.label = label
        self.role = role
        self.configured = False
        self._last_check_at: float | None = None

    def status(self) -> dict:
        return {
            "id": self.id,
            "label": self.label,
            "role": self.role,
            "configured": False,
            "state": "not_connected",
            "state_label": "Аккаунт не подключён",
            "account_mask": None,
            "capabilities": [],
            "session_expires_at": None,
            "last_check_at": self._last_check_at,
            "last_check_ok": False if self._last_check_at else None,
            "last_error_code": "not_connected",
            "last_error_detail": "Аккаунт не подключён",
        }

    def check(self) -> dict:
        self._last_check_at = time.time()
        return {
            "ok": False,
            "catalog_ok": False,
            "file_check_ok": False,
            "state": "not_connected",
            "error_code": "not_connected",
            "detail": "Аккаунт не подключён",
        }

    def connect_start(self) -> tuple[dict, int]:
        return {
            "error": "provider_unconfigured",
            "detail": "Аккаунт не подключён: требуется выбор провайдера и проверка условий лицензии",
        }, 501

    def connect_complete(self, op_id: str, payload: dict) -> tuple[dict, int]:
        return {
            "error": "provider_unconfigured",
            "detail": "Аккаунт не подключён: провайдер не настроен",
        }, 501

    def connect_cancel(self, op_id: str) -> tuple[dict, int]:
        return {"source": self.status(), "cancelled": False}, 200

    def disconnect(self) -> dict:
        return self.status()

    def refresh_session(self) -> bool:
        return False

    def resolve(self, query: dict) -> ResolveOutcome:
        return ResolveOutcome(
            ok=False,
            http_status=503,
            error_code="not_connected",
            detail="Аккаунт не подключён",
            source_id=self.id,
        )


@dataclass
class _SyntheticTrack:
    catalog_id: str
    isrc: str
    title: str
    artist: str
    version: str
    duration_ms: int
    capabilities: dict = field(default_factory=dict)
    download_forbidden: bool = False


class TestSourceAdapter(SourceAdapter):
    """Synthetic owned test source with multi-version catalog, single-flight refresh, and failure injection."""

    def __init__(self, clock=time.time, initially_connected: bool = True):
        self.id = "test_source"
        self.label = "Test Source"
        self.role = "test"
        self.configured = True
        self._clock = clock
        self._lock = threading.Lock()
        self._refresh_cond = threading.Condition(self._lock)
        self._refreshing = False
        self.refresh_count = 0

        self._connected = initially_connected
        self._account_mask = "test***@orpheus.local" if initially_connected else None
        self._session_expired = False
        self._session_expires_at = clock() + 3600 if initially_connected else None
        self._pending_ops: dict[str, dict] = {}
        self._last_check_at: float | None = None
        self._last_check_ok: bool | None = None
        self._last_error_code: str | None = None
        self._last_error_detail: str | None = None

        self._injected: list[dict] = []
        self._refresh_fails = False
        self._slow_started: threading.Event | None = None
        self._slow_release: threading.Event | None = None

        self._catalog = [
            _SyntheticTrack(
                catalog_id="test:track-1",
                isrc="USTEST0000001",
                title="Orpheus Signal",
                artist="Test Artist",
                version="",
                duration_ms=180000,
                capabilities={
                    "flac": {"bit_depth": 24, "sample_rate": 96000},
                    "aac": {"bitrate": 256000},
                },
            ),
            _SyntheticTrack(
                catalog_id="test:track-1-live",
                isrc="USTEST0000002",
                title="Orpheus Signal",
                artist="Test Artist",
                version="Live",
                duration_ms=210000,
                capabilities={"flac": {"bit_depth": 16, "sample_rate": 44100}},
            ),
            _SyntheticTrack(
                catalog_id="test:track-2-aac",
                isrc="USTEST0000003",
                title="Orpheus Lossy Only",
                artist="Test Artist",
                version="",
                duration_ms=150000,
                capabilities={"aac": {"bitrate": 256000}},
            ),
            _SyntheticTrack(
                catalog_id="test:track-3-forbidden",
                isrc="USTEST0000004",
                title="Orpheus Restricted",
                artist="Test Artist",
                version="",
                duration_ms=165000,
                capabilities={"flac": {"bit_depth": 16, "sample_rate": 44100}},
                download_forbidden=True,
            ),
        ]

    @staticmethod
    def _mask_account(raw: str) -> str:
        s = (raw or "").strip()
        if "@" in s:
            local, dom = s.split("@", 1)
            return (local[:4] if len(local) > 4 else local[:1]) + "***@" + dom
        return (s[:3] + "***") if len(s) > 3 else "test***"

    def set_session_expired(self, expired: bool = True, refresh_fails: bool = False) -> None:
        with self._lock:
            self._session_expired = expired
            self._refresh_fails = refresh_fails

    def inject_failure(self, mode: str, count: int = 1, retry_after: int | None = None) -> None:
        with self._lock:
            for _ in range(max(1, count)):
                self._injected.append({"mode": mode, "retry_after": retry_after})

    def set_slow_gate(self, started: threading.Event | None, release: threading.Event | None) -> None:
        with self._lock:
            self._slow_started = started
            self._slow_release = release

    def status(self) -> dict:
        with self._lock:
            return self._status_locked()

    def _status_locked(self) -> dict:
        if not self._connected:
            state = "not_connected"
            label = "Аккаунт не подключён"
            caps = []
        elif self._session_expired:
            state = "expired"
            label = "Сессия истекла"
            caps = ["flac", "aac"]
        elif self._last_error_code == "rate_limited":
            state = "rate_limited"
            label = "Ограничение запросов"
            caps = ["flac", "aac"]
        else:
            state = "connected"
            label = "Работает"
            caps = ["flac", "aac"]
        return {
            "id": self.id,
            "label": self.label,
            "role": self.role,
            "configured": True,
            "state": state,
            "state_label": label,
            "account_mask": self._account_mask,
            "capabilities": caps,
            "session_expires_at": self._session_expires_at,
            "last_check_at": self._last_check_at,
            "last_check_ok": self._last_check_ok,
            "last_error_code": self._last_error_code,
            "last_error_detail": self._last_error_detail,
        }

    def check(self) -> dict:
        with self._lock:
            self._last_check_at = self._clock()
            if not self._connected:
                self._last_check_ok = False
                self._last_error_code = "not_connected"
                self._last_error_detail = "Аккаунт не подключён"
                return {
                    "ok": False,
                    "catalog_ok": False,
                    "file_check_ok": False,
                    "state": "not_connected",
                    "error_code": "not_connected",
                    "detail": "Аккаунт не подключён",
                }
            if self._injected:
                inj = self._injected.pop(0)
                code = inj["mode"]
                self._last_check_ok = False
                self._last_error_code = code
                self._last_error_detail = f"test failure: {code}"
                return {
                    "ok": False,
                    "catalog_ok": False,
                    "file_check_ok": False,
                    "state": "error",
                    "error_code": code,
                    "detail": self._last_error_detail,
                }
            self._last_check_ok = True
            self._last_error_code = None
            self._last_error_detail = None
            return {
                "ok": True,
                "catalog_ok": True,
                "file_check_ok": True,
                "state": "connected",
                "error_code": None,
                "detail": "Тестовый источник работает",
            }

    def connect_start(self) -> tuple[dict, int]:
        with self._lock:
            op_id = "op_" + secrets.token_hex(8)
            now = self._clock()
            self._pending_ops[op_id] = {"op_id": op_id, "created_at": now, "expires_at": now + 300}
            return {
                "operation": {
                    "op_id": op_id,
                    "source_id": self.id,
                    "flow_type": "test_device_code",
                    "device_code": "TEST-" + secrets.token_hex(3).upper(),
                    "expires_in": 300,
                }
            }, 200

    def connect_complete(self, op_id: str, payload: dict) -> tuple[dict, int]:
        with self._lock:
            op = self._pending_ops.pop(op_id, None)
            if not op or op["expires_at"] <= self._clock():
                return {"error": "invalid_operation", "detail": "Операция подключения не найдена или истекла"}, 400
            label = str((payload or {}).get("account_label") or "test@orpheus.local")
            self._connected = True
            self._account_mask = self._mask_account(label)
            self._session_expired = False
            self._session_expires_at = self._clock() + 3600
            self._last_error_code = None
            self._last_error_detail = None
            return {"source": self._status_locked()}, 200

    def connect_cancel(self, op_id: str) -> tuple[dict, int]:
        with self._lock:
            existed = self._pending_ops.pop(op_id, None) is not None
            # Prior working binding is preserved untouched.
            return {"source": self._status_locked(), "cancelled": existed}, 200

    def disconnect(self) -> dict:
        with self._lock:
            self._connected = False
            self._account_mask = None
            self._session_expired = False
            self._session_expires_at = None
            self._pending_ops.clear()
            self._last_error_code = None
            self._last_error_detail = None
            return self._status_locked()

    def refresh_session(self) -> bool:
        with self._refresh_cond:
            return self._ensure_session_locked()

    def _ensure_session_locked(self) -> bool:
        while self._refreshing:
            self._refresh_cond.wait(timeout=5)
        if not self._session_expired:
            return True
        self._refreshing = True
        try:
            self.refresh_count += 1
            if self._refresh_fails:
                self._last_error_code = "session_expired"
                self._last_error_detail = "Сессия истекла, требуется повторный вход"
                return False
            self._session_expired = False
            self._session_expires_at = self._clock() + 3600
            self._last_error_code = None
            self._last_error_detail = None
            return True
        finally:
            self._refreshing = False
            self._refresh_cond.notify_all()

    def resolve(self, query: dict) -> ResolveOutcome:
        slow_started = None
        slow_release = None
        with self._lock:
            slow_started = self._slow_started
            slow_release = self._slow_release

        if slow_started is not None and slow_release is not None:
            slow_started.set()
            slow_release.wait(timeout=5)

        with self._lock:
            if not self._connected:
                return ResolveOutcome(
                    ok=False,
                    http_status=503,
                    error_code="not_connected",
                    detail="Аккаунт не подключён",
                    source_id=self.id,
                )

            if self._injected:
                inj = self._injected.pop(0)
                mode = inj["mode"]
                self._last_error_code = mode
                if mode == "401":
                    return ResolveOutcome(ok=False, http_status=401, error_code="unauthorized", detail="Источник отклонил токен (401)", source_id=self.id)
                if mode == "403":
                    return ResolveOutcome(ok=False, http_status=403, error_code="forbidden", detail="Доступ запрещён источником (403)", source_id=self.id)
                if mode == "429":
                    ra = int(inj.get("retry_after") or 60)
                    return ResolveOutcome(ok=False, http_status=429, error_code="rate_limited", detail="Превышен лимит запросов источника", retry_after=ra, source_id=self.id)
                if mode == "timeout":
                    return ResolveOutcome(ok=False, http_status=504, error_code="upstream_timeout", detail="Таймаут ответа источника", source_id=self.id)
                if mode == "503":
                    return ResolveOutcome(ok=False, http_status=503, error_code="upstream_unavailable", detail="Источник временно недоступен", source_id=self.id)
                if mode == "expired_session":
                    self._session_expired = True

            if self._session_expired and not self._ensure_session_locked():
                return ResolveOutcome(
                    ok=False,
                    http_status=401,
                    error_code="session_expired",
                    detail="Войдите снова, чтобы скачивать FLAC",
                    source_id=self.id,
                )

            cat_id = str(query.get("catalog_id") or "").strip()
            isrc = str(query.get("isrc") or "").strip().upper()
            title = str(query.get("title") or "").strip()
            artist = str(query.get("artist") or "").strip()
            version = str(query.get("version") or "").strip()
            duration_ms = int(query.get("duration_ms") or 0)
            quality = str(query.get("quality") or "hi-res").lower()

            # Candidate lookup: catalog_id -> ISRC -> exact title+artist
            candidates = []
            by_id = [t for t in self._catalog if cat_id and t.catalog_id == cat_id]
            if by_id:
                candidates = by_id
            elif isrc:
                candidates = [t for t in self._catalog if t.isrc.upper() == isrc]
            if not candidates and title:
                candidates = [
                    t for t in self._catalog
                    if _norm(t.title) == _norm(title) and (not artist or _norm(t.artist) == _norm(artist))
                ]

            if not candidates:
                return ResolveOutcome(ok=False, http_status=404, error_code="not_found", detail="Запись не найдена в источнике", source_id=self.id)

            # Exact version & duration match across candidates
            picked = None
            saw_version_mismatch = False
            for t in candidates:
                if _norm(t.version) != _norm(version):
                    saw_version_mismatch = True
                    continue
                if duration_ms > 0 and t.duration_ms > 0 and abs(t.duration_ms - duration_ms) > 12000:
                    saw_version_mismatch = True
                    continue
                picked = t
                break

            if not picked:
                if saw_version_mismatch:
                    return ResolveOutcome(ok=False, http_status=422, error_code="version_mismatch", detail="Версия записи или длительность не совпадает", source_id=self.id)
                return ResolveOutcome(ok=False, http_status=404, error_code="not_found", detail="Запись не найдена", source_id=self.id)

            if picked.download_forbidden:
                return ResolveOutcome(ok=False, http_status=403, error_code="download_forbidden", detail="Скачивание этой записи запрещено условиями источника", source_id=self.id)

            lossy_wanted = quality in ("small", "lossy", "aac320")
            if lossy_wanted:
                if "aac" in picked.capabilities:
                    cap = picked.capabilities["aac"]
                    return ResolveOutcome(
                        ok=True,
                        source_id=self.id,
                        provider=self.label,
                        fmt="m4a",
                        bit_depth=16,
                        sample_rate=44100,
                        bitrate=cap["bitrate"],
                        duration_ms=picked.duration_ms,
                        version=picked.version,
                        isrc_matched=bool(isrc and picked.isrc.upper() == isrc),
                        track_key=picked.catalog_id,
                        content_type="audio/mp4",
                        media_bytes=b"\x00\x00\x00\x18ftypM4A \x00\x00\x00\x00M4A isom",
                    )
            else:
                if "flac" in picked.capabilities:
                    cap = picked.capabilities["flac"]
                    return ResolveOutcome(
                        ok=True,
                        source_id=self.id,
                        provider=self.label,
                        fmt="flac",
                        bit_depth=cap["bit_depth"],
                        sample_rate=cap["sample_rate"],
                        duration_ms=picked.duration_ms,
                        version=picked.version,
                        isrc_matched=bool(isrc and picked.isrc.upper() == isrc),
                        track_key=picked.catalog_id,
                        content_type="audio/flac",
                        media_bytes=make_synthetic_flac(
                            duration_s=max(1, picked.duration_ms // 1000),
                            sample_rate=cap["sample_rate"],
                            bit_depth=cap["bit_depth"],
                        ),
                    )
                return ResolveOutcome(
                    ok=False,
                    http_status=422,
                    error_code="quality_unavailable",
                    detail="FLAC недоступен для этой записи (только AAC)",
                    source_id=self.id,
                )

            return ResolveOutcome(
                ok=False,
                http_status=422,
                error_code="quality_unavailable",
                detail="Запрошенное качество недоступно",
                source_id=self.id,
            )
