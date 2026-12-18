"""Auth, pairing, device revocation, rate/concurrency caps, and short-lived single-track grants."""
import hashlib
import hmac
import json
import os
import secrets
import tempfile
import threading
import time
from collections import deque
from pathlib import Path


def sha256_hex(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


class AuthStore:
    """Thread-safe owner auth, device pairing/revocation, caps, and single-track grants."""

    RATE_WINDOW_S = 60.0
    RATE_LIMIT_PER_DEVICE = 30
    PAIR_CLAIM_LIMIT_PER_MIN = 20
    CONCURRENCY_CAP_PER_DEVICE = 2

    def __init__(self, owner_token_hash: str = "", state_path: Path | None = None, clock=time.time):
        self._lock = threading.Lock()
        self._clock = clock
        self.owner_token_hash = (owner_token_hash or "").strip().lower()
        self.state_path = Path(state_path) if state_path else None
        self._devices: dict[str, dict] = {}
        self._token_index: dict[str, str] = {}
        self._pair_codes: dict[str, dict] = {}
        self._pair_attempts: deque[float] = deque()
        self._rate_windows: dict[str, deque[float]] = {}
        self._active_counts: dict[str, int] = {}
        self._grants: dict[str, dict] = {}
        if self.state_path and self.state_path.exists():
            self._load()

    def _load(self) -> None:
        raw = json.loads(self.state_path.read_text(encoding="utf-8"))
        if not isinstance(raw, dict):
            return
        devices_obj = raw.get("devices") if "devices" in raw and isinstance(raw.get("devices"), dict) else raw
        for dev_id, rec in devices_obj.items():
            if isinstance(rec, dict) and isinstance(rec.get("token_hash"), str):
                self._devices[dev_id] = dict(rec)
                self._token_index[rec["token_hash"]] = dev_id
        codes_obj = raw.get("pair_codes")
        if isinstance(codes_obj, dict):
            now = self._clock()
            for code, entry in codes_obj.items():
                if isinstance(entry, dict) and entry.get("expires_at", 0) > now:
                    self._pair_codes[code] = dict(entry)

    def _save(self) -> None:
        if not self.state_path:
            return
        self.state_path.parent.mkdir(parents=True, exist_ok=True)
        now = self._clock()
        active_codes = {c: v for c, v in self._pair_codes.items() if v.get("expires_at", 0) > now}
        payload = json.dumps(
            {"devices": self._devices, "pair_codes": active_codes},
            ensure_ascii=False,
            sort_keys=True,
        )
        with tempfile.NamedTemporaryFile("w", dir=self.state_path.parent, delete=False, encoding="utf-8") as f:
            f.write(payload)
            f.flush()
            if hasattr(os, "fchown") and hasattr(os, "geteuid") and os.geteuid() == 0:
                try:
                    import grp
                    gid = grp.getgrnam("orpheus-sources").gr_gid
                    os.fchown(f.fileno(), 0, gid)
                except (ImportError, KeyError, OSError):
                    pass
            if hasattr(os, "fchmod"):
                try:
                    os.fchmod(f.fileno(), 0o640)
                except OSError:
                    pass
            tmp_name = f.name
        os.replace(tmp_name, self.state_path)

    def verify_owner(self, bearer_token: str) -> bool:
        if not self.owner_token_hash or not bearer_token:
            return False
        candidate = sha256_hex(bearer_token)
        return hmac.compare_digest(candidate, self.owner_token_hash)

    def _prune_locked(self, now: float) -> None:
        expired_codes = [c for c, v in self._pair_codes.items() if v["expires_at"] <= now]
        for c in expired_codes:
            del self._pair_codes[c]
        while self._pair_attempts and self._pair_attempts[0] <= now - self.RATE_WINDOW_S:
            self._pair_attempts.popleft()
        expired_grants = [gid for gid, g in self._grants.items() if g["expires_at"] <= now]
        for gid in expired_grants:
            del self._grants[gid]

    def create_pair_code(self, label: str, ttl_s: int = 600) -> dict:
        clean_label = (label or "Device").strip()[:48] or "Device"
        with self._lock:
            now = self._clock()
            self._prune_locked(now)
            if len(self._pair_codes) >= 64:
                oldest = min(self._pair_codes, key=lambda k: self._pair_codes[k]["created_at"])
                del self._pair_codes[oldest]
            code = secrets.token_urlsafe(9)
            self._pair_codes[code] = {
                "label": clean_label,
                "created_at": now,
                "expires_at": now + ttl_s,
            }
            self._save()
            return {"pair_code": code, "expires_in": ttl_s, "label": clean_label}

    def claim_pair_code(self, pair_code: str, device_name: str | None = None) -> tuple[dict | None, str | None]:
        with self._lock:
            now = self._clock()
            self._prune_locked(now)
            if len(self._pair_attempts) >= self.PAIR_CLAIM_LIMIT_PER_MIN:
                return None, "rate_limited"
            self._pair_attempts.append(now)
            entry = self._pair_codes.pop(pair_code, None)
            if not entry:
                # Reload if an external provisioning CLI wrote a newer pair code to disk.
                if self.state_path and self.state_path.exists():
                    self._load()
                    entry = self._pair_codes.pop(pair_code, None)
            if not entry or entry["expires_at"] <= now:
                self._save()
                return None, "invalid_pair_code"
            dev_id = "dev_" + secrets.token_hex(6)
            raw_token = secrets.token_urlsafe(32)
            tok_hash = sha256_hex(raw_token)
            label = (device_name or entry["label"]).strip()[:48] or entry["label"]
            self._devices[dev_id] = {
                "device_id": dev_id,
                "label": label,
                "token_hash": tok_hash,
                "created_at": now,
                "last_seen_at": now,
                "revoked": False,
                "revoked_at": None,
            }
            self._token_index[tok_hash] = dev_id
            self._save()
            return {"device_id": dev_id, "device_token": raw_token, "label": label}, None

    def authenticate_device(self, bearer_token: str) -> tuple[dict | None, str | None]:
        if not bearer_token:
            return None, "unauthorized"
        tok_hash = sha256_hex(bearer_token)
        with self._lock:
            dev_id = self._token_index.get(tok_hash)
            if not dev_id:
                return None, "unauthorized"
            rec = self._devices.get(dev_id)
            if not rec:
                return None, "unauthorized"
            if rec.get("revoked"):
                return None, "device_revoked"
            rec["last_seen_at"] = self._clock()
            return self._public_device(rec), None

    @staticmethod
    def _public_device(rec: dict) -> dict:
        return {
            "device_id": rec["device_id"],
            "label": rec["label"],
            "created_at": rec["created_at"],
            "last_seen_at": rec["last_seen_at"],
            "revoked": bool(rec.get("revoked")),
            "revoked_at": rec.get("revoked_at"),
        }

    def list_devices(self) -> list[dict]:
        with self._lock:
            return [self._public_device(rec) for rec in self._devices.values()]

    def active_device_count(self) -> int:
        with self._lock:
            return sum(1 for rec in self._devices.values() if not rec.get("revoked"))

    def revoke_device(self, device_id: str) -> dict | None:
        with self._lock:
            rec = self._devices.get(device_id)
            if not rec:
                return None
            rec["revoked"] = True
            rec["revoked_at"] = self._clock()
            for gid in [k for k, g in self._grants.items() if g["device_id"] == device_id]:
                del self._grants[gid]
            self._save()
            return self._public_device(rec)

    def try_acquire_device_slot(self, device_id: str) -> str | None:
        with self._lock:
            now = self._clock()
            win = self._rate_windows.setdefault(device_id, deque())
            while win and win[0] <= now - self.RATE_WINDOW_S:
                win.popleft()
            if len(win) >= self.RATE_LIMIT_PER_DEVICE:
                return "device_rate_limit"
            active = self._active_counts.get(device_id, 0)
            if active >= self.CONCURRENCY_CAP_PER_DEVICE:
                return "device_concurrency_limit"
            win.append(now)
            self._active_counts[device_id] = active + 1
            return None

    def release_device_slot(self, device_id: str) -> None:
        with self._lock:
            active = self._active_counts.get(device_id, 0)
            if active <= 1:
                self._active_counts.pop(device_id, None)
            else:
                self._active_counts[device_id] = active - 1

    def active_requests_for_test(self) -> int:
        with self._lock:
            return sum(self._active_counts.values())

    def issue_grant(
        self,
        device_id: str,
        source_id: str,
        track_key: str,
        fmt: str,
        content_type: str,
        data_bytes: bytes,
        ttl_s: int = 120,
        max_uses: int = 2,
    ) -> dict:
        with self._lock:
            now = self._clock()
            self._prune_locked(now)
            grant_id = secrets.token_urlsafe(24)
            self._grants[grant_id] = {
                "grant_id": grant_id,
                "device_id": device_id,
                "source_id": source_id,
                "track_key": track_key,
                "format": fmt,
                "content_type": content_type,
                "data_bytes": data_bytes,
                "expires_at": now + ttl_s,
                "uses": 0,
                "max_uses": max_uses,
            }
            return {
                "grant_id": grant_id,
                "grant_url": f"/v1/grants/{grant_id}",
                "expires_in": ttl_s,
            }

    def consume_grant(self, grant_id: str, device_id: str) -> tuple[dict | None, int, str | None]:
        with self._lock:
            now = self._clock()
            grant = self._grants.get(grant_id)
            if not grant:
                return None, 404, "grant_not_found"
            if grant["device_id"] != device_id:
                return None, 403, "grant_device_mismatch"
            if grant["expires_at"] <= now:
                del self._grants[grant_id]
                return None, 410, "grant_expired"
            if grant["uses"] >= grant["max_uses"]:
                del self._grants[grant_id]
                return None, 410, "grant_exhausted"
            grant["uses"] += 1
            snapshot = {
                "grant_id": grant["grant_id"],
                "content_type": grant["content_type"],
                "data_bytes": grant["data_bytes"],
                "format": grant["format"],
            }
            if grant["uses"] >= grant["max_uses"]:
                del self._grants[grant_id]
            return snapshot, 200, None
