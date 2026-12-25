"""Auth, pairing, Keystore auto-registration, revocation, multi-layer caps, and track grants."""
from __future__ import annotations

import hashlib
import hmac
import json
import math
import os
import re
import secrets
import tempfile
import threading
import time
from collections import OrderedDict, deque
from pathlib import Path

from ecdsa_p256 import (
    EcdsaFormatError,
    encode_spki_pem,
    parse_spki_pem,
    public_key_fingerprint,
    verify_p256_sha256,
)

_INSTALL_ID_RE = re.compile(r"^[A-Za-z0-9._-]{8,128}$")
_CHALLENGE_ID_RE = re.compile(r"^[A-Za-z0-9._-]{8,128}$")


def sha256_hex(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def build_install_sign_payload(
    action: str,
    challenge_id: str,
    nonce: str,
    installation_id: str,
    app_version: str = "",
) -> bytes:
    """Canonical UTF-8 payload signed by Android Keystore / client ECDSA P-256 key."""
    return (
        f"orpheus-install-v1\n{action}\n{challenge_id}\n{nonce}\n{installation_id}\n{app_version}"
    ).encode("utf-8")


def _clean_label(value: object, default: str = "Device") -> str:
    if not isinstance(value, str):
        return default
    cleaned = "".join(ch for ch in value.strip() if ch.isprintable())[:48].strip()
    return cleaned or default


def _clean_app_version(value: object) -> str | None:
    if value is None:
        return ""
    if not isinstance(value, str):
        return None
    text = value.strip()
    if len(text) > 64:
        return None
    if any(ord(ch) < 0x20 or ord(ch) > 0x7E for ch in text):
        return None
    return text


class AuthStore:
    """Thread-safe owner auth, device pairing/auto-registration, revocation, caps, and grants."""

    RATE_WINDOW_S = 60.0
    VOLUME_WINDOW_S = 3600.0

    # Layer 1: per installation / device
    RATE_LIMIT_PER_DEVICE = 30
    CONCURRENCY_CAP_PER_DEVICE = 2
    VOLUME_LIMIT_PER_DEVICE_BYTES = 512 * 1024 * 1024  # 512 MiB / hour

    # Layer 2: per client IP (higher burst than single installation to tolerate CGNAT)
    RATE_LIMIT_PER_IP = 180
    CHALLENGE_RATE_LIMIT_PER_IP = 60
    REGISTER_RATE_LIMIT_PER_IP = 30
    VOLUME_LIMIT_PER_IP_BYTES = 2 * 1024 * 1024 * 1024  # 2 GiB / hour

    # Layer 3: per source_id
    RATE_LIMIT_PER_SOURCE = 120
    CONCURRENCY_CAP_PER_SOURCE = 16
    VOLUME_LIMIT_PER_SOURCE_BYTES = 4 * 1024 * 1024 * 1024  # 4 GiB / hour

    # Layer 4: global service cap
    RATE_LIMIT_GLOBAL = 600
    CONCURRENCY_CAP_GLOBAL = 24
    VOLUME_LIMIT_GLOBAL_BYTES = 8 * 1024 * 1024 * 1024  # 8 GiB / hour

    PAIR_CLAIM_LIMIT_PER_MIN = 20

    CHALLENGE_TTL_S = 120
    MAX_PENDING_CHALLENGES = 4096
    MAX_AUTO_DEVICES = 10000
    MAX_RATE_KEYS = 8192
    AUTO_TOKEN_TTL_S = 3600
    DEFAULT_GRANT_MAX_USES = 16

    def __init__(self, owner_token_hash: str = "", state_path: Path | None = None, clock=time.time,
                 *, download_quotas_enabled: bool = False):
        self._lock = threading.Lock()
        self.download_quotas_enabled = download_quotas_enabled
        self._clock = clock
        self.owner_token_hash = (owner_token_hash or "").strip().lower()
        self.state_path = Path(state_path) if state_path else None

        self._auto_register_enabled: bool = True
        self._devices: dict[str, dict] = {}
        self._token_index: dict[str, str] = {}
        self._install_index: dict[str, str] = {}
        self._fp_index: dict[str, str] = {}
        self._revoked_installs: set[str] = set()
        self._revoked_fps: set[str] = set()

        self._pair_codes: dict[str, dict] = {}
        self._pair_attempts: deque[float] = deque()
        self._challenges: OrderedDict[str, dict] = OrderedDict()

        # Bounded LRU sliding-window rate trackers
        self._rate_windows: OrderedDict[str, deque[float]] = OrderedDict()
        self._ip_rate_windows: OrderedDict[str, deque[float]] = OrderedDict()
        self._ip_auth_windows: OrderedDict[tuple[str, str], deque[float]] = OrderedDict()
        self._source_rate_windows: OrderedDict[str, deque[float]] = OrderedDict()
        self._global_rate_window: deque[float] = deque()

        # Active concurrency counters
        self._active_counts: dict[str, int] = {}
        self._active_source_counts: dict[str, int] = {}
        self._active_global_count: int = 0

        # Bounded LRU sliding-window volume trackers: deque[(ts, bytes)]
        self._device_volume: OrderedDict[str, deque[tuple[float, int]]] = OrderedDict()
        self._ip_volume: OrderedDict[str, deque[tuple[float, int]]] = OrderedDict()
        self._source_volume: OrderedDict[str, deque[tuple[float, int]]] = OrderedDict()
        self._global_volume: deque[tuple[float, int]] = deque()

        self._grants: dict[str, dict] = {}

        if self.state_path and self.state_path.exists():
            self._load()

    @property
    def auto_register_enabled(self) -> bool:
        with self._lock:
            return self._auto_register_enabled

    def set_auto_register_enabled(self, enabled: bool) -> bool:
        if not isinstance(enabled, bool):
            raise ValueError("auto_register_enabled must be bool")
        with self._lock:
            self._auto_register_enabled = enabled
            self._save()
            return self._auto_register_enabled

    def _index_device_locked(self, dev_id: str, rec: dict) -> None:
        # Backfill 0.2.0 fields without breaking legacy paired devices.
        rec.setdefault("auth_mode", "paired")
        rec.setdefault("trust_scope", "owner_granted" if rec["auth_mode"] == "paired" else "public")
        rec.setdefault("installation_id", None)
        rec.setdefault("public_key_pem", None)
        rec.setdefault("public_key_fp", None)
        rec.setdefault("app_version", "")
        rec.setdefault("expires_at", None)
        rec.setdefault("revoked", False)
        rec.setdefault("revoked_at", None)

        self._devices[dev_id] = rec
        tok_hash = rec.get("token_hash")
        if isinstance(tok_hash, str) and tok_hash:
            self._token_index[tok_hash] = dev_id
        inst_id = rec.get("installation_id")
        if isinstance(inst_id, str) and inst_id:
            self._install_index[inst_id] = dev_id
            if rec.get("revoked"):
                self._revoked_installs.add(inst_id)
        fp = rec.get("public_key_fp")
        if isinstance(fp, str) and fp:
            if rec.get("revoked"):
                self._revoked_fps.add(fp)
            elif isinstance(inst_id, str) and inst_id:
                self._fp_index.setdefault(fp, inst_id)

    def _load(self) -> None:
        raw = json.loads(self.state_path.read_text(encoding="utf-8"))
        if not isinstance(raw, dict):
            return
        settings = raw.get("settings")
        if isinstance(settings, dict) and isinstance(settings.get("auto_register_enabled"), bool):
            self._auto_register_enabled = settings["auto_register_enabled"]
        devices_obj = raw.get("devices") if "devices" in raw and isinstance(raw.get("devices"), dict) else raw
        for dev_id, rec in devices_obj.items():
            if isinstance(rec, dict) and isinstance(rec.get("token_hash"), str):
                self._index_device_locked(dev_id, dict(rec))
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
            {
                "settings": {"auto_register_enabled": self._auto_register_enabled},
                "devices": self._devices,
                "pair_codes": active_codes,
            },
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
        expired_challenges = [cid for cid, ch in self._challenges.items() if ch["expires_at"] <= now]
        for cid in expired_challenges:
            del self._challenges[cid]

    # ── Legacy owner-paired device flow (0.2.0 backward compatible) ─────────

    def create_pair_code(self, label: str, ttl_s: int = 600) -> dict:
        clean_label = _clean_label(label, "Device")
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
            label = _clean_label(device_name, entry["label"])
            rec = {
                "device_id": dev_id,
                "label": label,
                "token_hash": tok_hash,
                "auth_mode": "paired",
                "trust_scope": "owner_granted",
                "installation_id": None,
                "public_key_pem": None,
                "public_key_fp": None,
                "app_version": "",
                "created_at": now,
                "last_seen_at": now,
                "expires_at": None,
                "revoked": False,
                "revoked_at": None,
            }
            self._index_device_locked(dev_id, rec)
            self._save()
            return {
                "device_id": dev_id,
                "device_token": raw_token,
                "label": label,
                "auth_mode": "paired",
                "trust_scope": "owner_granted",
            }, None

    # ── Public installation challenge / register / refresh (0.3.0) ──────────

    def issue_install_challenge(self, ttl_s: int | None = None) -> tuple[dict | None, int, str | None]:
        ttl = self.CHALLENGE_TTL_S if ttl_s is None else max(1, int(ttl_s))
        with self._lock:
            if not self._auto_register_enabled:
                return None, 503, "auto_register_disabled"
            now = self._clock()
            self._prune_locked(now)
            while len(self._challenges) >= self.MAX_PENDING_CHALLENGES:
                self._challenges.popitem(last=False)
            challenge_id = "chg_" + secrets.token_urlsafe(18)
            nonce = secrets.token_urlsafe(24)
            self._challenges[challenge_id] = {
                "challenge_id": challenge_id,
                "nonce": nonce,
                "created_at": now,
                "expires_at": now + ttl,
            }
            return {"challenge_id": challenge_id, "nonce": nonce, "expires_in": ttl}, 200, None

    def register_installation(
        self,
        installation_id: object,
        public_key_pem: object,
        challenge_id: object,
        signature: object,
        label: object = None,
        app_version: object = "",
    ) -> tuple[dict | None, int, str | None]:
        if not self.auto_register_enabled:
            return None, 503, "auto_register_disabled"
        if not isinstance(installation_id, str) or not _INSTALL_ID_RE.fullmatch(installation_id):
            return None, 400, "bad_request"
        if not isinstance(challenge_id, str) or not _CHALLENGE_ID_RE.fullmatch(challenge_id):
            return None, 400, "bad_request"
        if not isinstance(public_key_pem, str) or not isinstance(signature, str) or not signature.strip():
            return None, 400, "bad_request"
        clean_version = _clean_app_version(app_version)
        if clean_version is None:
            return None, 400, "bad_request"
        clean_label = _clean_label(label, "Orpheus Android")

        try:
            pub_point = parse_spki_pem(public_key_pem)
            canonical_pem = encode_spki_pem(pub_point)
            pub_fp = public_key_fingerprint(pub_point)
        except EcdsaFormatError:
            return None, 400, "invalid_public_key"

        with self._lock:
            if not self._auto_register_enabled:
                return None, 503, "auto_register_disabled"
            now = self._clock()
            self._prune_locked(now)
            challenge = self._challenges.pop(challenge_id, None)
            if not challenge or challenge["expires_at"] <= now:
                return None, 401, "invalid_challenge"
            nonce = challenge["nonce"]

        # Verify ECDSA outside lock to avoid blocking concurrent requests.
        payload = build_install_sign_payload("register", challenge_id, nonce, installation_id, clean_version)
        if not verify_p256_sha256(canonical_pem, payload, signature):
            return None, 401, "invalid_signature"

        with self._lock:
            if not self._auto_register_enabled:
                return None, 503, "auto_register_disabled"
            now = self._clock()
            if installation_id in self._revoked_installs or pub_fp in self._revoked_fps:
                return None, 403, "device_revoked"

            bound_inst = self._fp_index.get(pub_fp)
            if bound_inst is not None and bound_inst != installation_id:
                bound_dev_id = self._install_index.get(bound_inst)
                bound_rec = self._devices.get(bound_dev_id) if bound_dev_id else None
                if bound_rec is not None:
                    if bound_rec.get("revoked"):
                        self._revoked_fps.add(pub_fp)
                        return None, 403, "device_revoked"
                    return None, 409, "key_mismatch"
                # Stale index entry whose device was pruned
                self._fp_index.pop(pub_fp, None)

            existing_id = self._install_index.get(installation_id)
            if existing_id is not None:
                rec = self._devices.get(existing_id)
                if rec is not None:
                    if rec.get("revoked"):
                        self._revoked_installs.add(installation_id)
                        if rec.get("public_key_fp"):
                            self._revoked_fps.add(rec["public_key_fp"])
                        return None, 403, "device_revoked"
                    if rec.get("public_key_fp") != pub_fp:
                        return None, 409, "key_mismatch"
                    # Idempotent re-registration for same (installation_id, public_key_fp)
                    old_hash = rec.get("token_hash")
                    if old_hash and self._token_index.get(old_hash) == existing_id:
                        del self._token_index[old_hash]
                    raw_token = secrets.token_urlsafe(32)
                    tok_hash = sha256_hex(raw_token)
                    rec["token_hash"] = tok_hash
                    rec["last_seen_at"] = now
                    rec["expires_at"] = now + self.AUTO_TOKEN_TTL_S
                    if isinstance(label, str) and label.strip():
                        rec["label"] = clean_label
                    if clean_version:
                        rec["app_version"] = clean_version
                    self._token_index[tok_hash] = existing_id
                    self._fp_index[pub_fp] = installation_id
                    self._save()
                    return {
                        "device_id": existing_id,
                        "access_token": raw_token,
                        "expires_in": self.AUTO_TOKEN_TTL_S,
                        "auth_mode": "auto",
                        "trust_scope": rec.get("trust_scope", "public"),
                    }, 200, None

            # Enforce bounded cap on auto-registered devices, pruning oldest expired non-revoked first
            auto_ids = [did for did, r in self._devices.items() if r.get("auth_mode") == "auto"]
            if len(auto_ids) >= self.MAX_AUTO_DEVICES:
                expired_auto = [
                    did for did in auto_ids
                    if not self._devices[did].get("revoked")
                    and self._devices[did].get("expires_at") is not None
                    and self._devices[did]["expires_at"] <= now
                ]
                expired_auto.sort(key=lambda did: self._devices[did].get("last_seen_at", 0.0))
                need = (len(auto_ids) - self.MAX_AUTO_DEVICES) + 1
                for evict_id in expired_auto[:need]:
                    ev = self._devices.pop(evict_id, None)
                    if ev:
                        th = ev.get("token_hash")
                        if th and self._token_index.get(th) == evict_id:
                            del self._token_index[th]
                        ei = ev.get("installation_id")
                        if ei and self._install_index.get(ei) == evict_id:
                            del self._install_index[ei]
                        efp = ev.get("public_key_fp")
                        if efp and self._fp_index.get(efp) == ei:
                            del self._fp_index[efp]
                        for gid in [k for k, g in self._grants.items() if g["device_id"] == evict_id]:
                            del self._grants[gid]
                remaining_auto = sum(1 for r in self._devices.values() if r.get("auth_mode") == "auto")
                if remaining_auto >= self.MAX_AUTO_DEVICES:
                    return None, 503, "service_unavailable"

            dev_id = "dev_" + secrets.token_hex(6)
            raw_token = secrets.token_urlsafe(32)
            tok_hash = sha256_hex(raw_token)
            rec = {
                "device_id": dev_id,
                "label": clean_label,
                "token_hash": tok_hash,
                "auth_mode": "auto",
                "trust_scope": "public",
                "installation_id": installation_id,
                "public_key_pem": canonical_pem,
                "public_key_fp": pub_fp,
                "app_version": clean_version,
                "created_at": now,
                "last_seen_at": now,
                "expires_at": now + self.AUTO_TOKEN_TTL_S,
                "revoked": False,
                "revoked_at": None,
            }
            self._index_device_locked(dev_id, rec)
            self._save()
            return {
                "device_id": dev_id,
                "access_token": raw_token,
                "expires_in": self.AUTO_TOKEN_TTL_S,
                "auth_mode": "auto",
                "trust_scope": "public",
            }, 200, None

    def refresh_installation(
        self,
        installation_id: object,
        challenge_id: object,
        signature: object,
        app_version: object = "",
    ) -> tuple[dict | None, int, str | None]:
        if not isinstance(installation_id, str) or not _INSTALL_ID_RE.fullmatch(installation_id):
            return None, 400, "bad_request"
        if not isinstance(challenge_id, str) or not _CHALLENGE_ID_RE.fullmatch(challenge_id):
            return None, 400, "bad_request"
        if not isinstance(signature, str) or not signature.strip():
            return None, 400, "bad_request"
        clean_version = _clean_app_version(app_version)
        if clean_version is None:
            return None, 400, "bad_request"

        with self._lock:
            now = self._clock()
            self._prune_locked(now)
            challenge = self._challenges.pop(challenge_id, None)
            if not challenge or challenge["expires_at"] <= now:
                return None, 401, "invalid_challenge"
            nonce = challenge["nonce"]
            if installation_id in self._revoked_installs:
                return None, 403, "device_revoked"
            dev_id = self._install_index.get(installation_id)
            rec = self._devices.get(dev_id) if dev_id else None
            if not rec or rec.get("auth_mode") != "auto" or not rec.get("public_key_pem"):
                return None, 401, "unauthorized"
            if rec.get("revoked") or rec.get("public_key_fp") in self._revoked_fps:
                return None, 403, "device_revoked"
            stored_pem = rec["public_key_pem"]

        payload = build_install_sign_payload("refresh", challenge_id, nonce, installation_id, clean_version)
        if not verify_p256_sha256(stored_pem, payload, signature):
            return None, 401, "invalid_signature"

        with self._lock:
            now = self._clock()
            if installation_id in self._revoked_installs:
                return None, 403, "device_revoked"
            dev_id = self._install_index.get(installation_id)
            rec = self._devices.get(dev_id) if dev_id else None
            if not rec or rec.get("auth_mode") != "auto":
                return None, 401, "unauthorized"
            if rec.get("revoked") or rec.get("public_key_fp") in self._revoked_fps:
                return None, 403, "device_revoked"
            old_hash = rec.get("token_hash")
            if old_hash and self._token_index.get(old_hash) == dev_id:
                del self._token_index[old_hash]
            raw_token = secrets.token_urlsafe(32)
            tok_hash = sha256_hex(raw_token)
            rec["token_hash"] = tok_hash
            rec["last_seen_at"] = now
            rec["expires_at"] = now + self.AUTO_TOKEN_TTL_S
            if clean_version:
                rec["app_version"] = clean_version
            self._token_index[tok_hash] = dev_id
            self._save()
            return {
                "device_id": dev_id,
                "access_token": raw_token,
                "expires_in": self.AUTO_TOKEN_TTL_S,
                "auth_mode": "auto",
                "trust_scope": rec.get("trust_scope", "public"),
            }, 200, None

    # ── Device authentication & owner management ────────────────────────────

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
            if (
                rec.get("revoked")
                or (rec.get("public_key_fp") and rec.get("public_key_fp") in self._revoked_fps)
                or (rec.get("installation_id") and rec.get("installation_id") in self._revoked_installs)
            ):
                return None, "device_revoked"
            now = self._clock()
            expires_at = rec.get("expires_at")
            if expires_at is not None and expires_at <= now:
                return None, "session_expired"
            rec["last_seen_at"] = now
            return self._public_device_locked(rec, now), None

    def _public_device_locked(self, rec: dict, now: float) -> dict:
        revoked = bool(rec.get("revoked"))
        expires_at = rec.get("expires_at")
        if revoked:
            status = "revoked"
        elif expires_at is not None and expires_at <= now:
            status = "expired"
        else:
            status = "active"
        return {
            "device_id": rec["device_id"],
            "label": rec["label"],
            "auth_mode": rec.get("auth_mode", "paired"),
            "trust_scope": rec.get("trust_scope", "owner_granted"),
            "installation_id": rec.get("installation_id"),
            "created_at": rec["created_at"],
            "last_seen_at": rec["last_seen_at"],
            "expires_at": expires_at,
            "revoked": revoked,
            "revoked_at": rec.get("revoked_at"),
            "status": status,
        }

    def list_devices(self) -> list[dict]:
        with self._lock:
            now = self._clock()
            return [self._public_device_locked(rec, now) for rec in self._devices.values()]

    def active_device_count(self) -> int:
        with self._lock:
            return sum(1 for rec in self._devices.values() if not rec.get("revoked"))

    def revoke_device(self, device_id: str) -> dict | None:
        with self._lock:
            rec = self._devices.get(device_id)
            if not rec:
                return None
            now = self._clock()
            target_inst = rec.get("installation_id")
            target_fp = rec.get("public_key_fp")
            if target_inst:
                self._revoked_installs.add(target_inst)
            if target_fp:
                self._revoked_fps.add(target_fp)
                self._fp_index.pop(target_fp, None)

            revoked_ids = set()
            for did, item in self._devices.items():
                if (
                    did == device_id
                    or (target_fp and item.get("public_key_fp") == target_fp)
                    or (target_inst and item.get("installation_id") == target_inst)
                ):
                    item["revoked"] = True
                    if item.get("revoked_at") is None:
                        item["revoked_at"] = now
                    if item.get("installation_id"):
                        self._revoked_installs.add(item["installation_id"])
                    if item.get("public_key_fp"):
                        self._revoked_fps.add(item["public_key_fp"])
                        self._fp_index.pop(item["public_key_fp"], None)
                    revoked_ids.add(did)

            for gid in [k for k, g in self._grants.items() if g["device_id"] in revoked_ids]:
                del self._grants[gid]
            self._save()
            return self._public_device_locked(rec, now)

    # ── Multi-layer sliding-window rate, concurrency, and volume limits ─────

    @staticmethod
    def _prune_ts_deque(win: deque[float], cutoff: float) -> None:
        while win and win[0] <= cutoff:
            win.popleft()

    @staticmethod
    def _prune_vol_deque(win: deque[tuple[float, int]], cutoff: float) -> None:
        while win and win[0][0] <= cutoff:
            win.popleft()

    @staticmethod
    def _retry_after_for_ts(win: deque[float], window_s: float, now: float) -> int:
        if not win:
            return 1
        return max(1, int(math.ceil((win[0] + window_s) - now)))

    @staticmethod
    def _retry_after_for_vol(win: deque[tuple[float, int]], window_s: float, now: float) -> int:
        if not win:
            return 60
        return max(1, int(math.ceil((win[0][0] + window_s) - now)))

    def _lru_deque_locked(self, mapping: OrderedDict, key) -> deque:
        win = mapping.get(key)
        if win is not None:
            mapping.move_to_end(key)
            return win
        while len(mapping) >= self.MAX_RATE_KEYS:
            mapping.popitem(last=False)
        win = deque()
        mapping[key] = win
        return win

    def check_ip_request_rate(self, client_ip: str) -> tuple[int, str | None]:
        """Lightweight per-IP + global sliding-window rate check for /v1/status and auth failures."""
        ip_key = (client_ip or "unknown").strip()[:64] or "unknown"
        with self._lock:
            now = self._clock()
            cutoff = now - self.RATE_WINDOW_S

            self._prune_ts_deque(self._global_rate_window, cutoff)
            if len(self._global_rate_window) >= self.RATE_LIMIT_GLOBAL:
                return self._retry_after_for_ts(self._global_rate_window, self.RATE_WINDOW_S, now), "global_rate_limit"

            ip_win = self._lru_deque_locked(self._ip_rate_windows, ip_key)
            self._prune_ts_deque(ip_win, cutoff)
            if len(ip_win) >= self.RATE_LIMIT_PER_IP:
                return self._retry_after_for_ts(ip_win, self.RATE_WINDOW_S, now), "ip_rate_limit"

            self._global_rate_window.append(now)
            ip_win.append(now)
            return 0, None

    def check_public_ip_rate(self, client_ip: str, bucket: str) -> tuple[int, str | None]:
        """Enforce per-IP + global sliding-window rate limits for challenge/register/refresh."""
        ip_key = (client_ip or "unknown").strip()[:64] or "unknown"
        limit = (
            self.CHALLENGE_RATE_LIMIT_PER_IP
            if bucket == "challenge"
            else self.REGISTER_RATE_LIMIT_PER_IP
        )
        with self._lock:
            now = self._clock()
            cutoff = now - self.RATE_WINDOW_S

            self._prune_ts_deque(self._global_rate_window, cutoff)
            if len(self._global_rate_window) >= self.RATE_LIMIT_GLOBAL:
                return self._retry_after_for_ts(self._global_rate_window, self.RATE_WINDOW_S, now), "global_rate_limit"

            ip_win = self._lru_deque_locked(self._ip_rate_windows, ip_key)
            self._prune_ts_deque(ip_win, cutoff)
            if len(ip_win) >= self.RATE_LIMIT_PER_IP:
                return self._retry_after_for_ts(ip_win, self.RATE_WINDOW_S, now), "ip_rate_limit"

            bucket_win = self._lru_deque_locked(self._ip_auth_windows, (ip_key, bucket))
            self._prune_ts_deque(bucket_win, cutoff)
            if len(bucket_win) >= limit:
                return self._retry_after_for_ts(bucket_win, self.RATE_WINDOW_S, now), f"ip_{bucket}_rate_limit"

            self._global_rate_window.append(now)
            ip_win.append(now)
            bucket_win.append(now)
            return 0, None

    def try_acquire_request_slot(
        self,
        device_key: str,
        client_ip: str = "",
        source_id: str | None = None,
        grant_id: str | None = None,
        device_id: str | None = None,
    ) -> tuple[int, str | None]:
        """Keep overload protection and throttle invalid grants even without download quotas."""
        ip_key = (client_ip or "").strip()[:64]
        with self._lock:
            # This pre-check only selects the rate policy. consume_grant still
            # validates ownership, scope, expiry and remaining uses atomically.
            grant = self._grants.get(grant_id) if grant_id is not None else None
            invalid_grant = grant_id is not None and (not grant or grant["device_id"] != device_id)
            count_rate = self.download_quotas_enabled or invalid_grant
            if count_rate:
                now = self._clock()
                cutoff = now - self.RATE_WINDOW_S

                # Check rate limits first (without mutating anything until all layers pass)
                dev_win = self._lru_deque_locked(self._rate_windows, device_key)
                self._prune_ts_deque(dev_win, cutoff)
                if len(dev_win) >= self.RATE_LIMIT_PER_DEVICE:
                    return self._retry_after_for_ts(dev_win, self.RATE_WINDOW_S, now), "device_rate_limit"

                ip_win = None
                if ip_key:
                    ip_win = self._lru_deque_locked(self._ip_rate_windows, ip_key)
                    self._prune_ts_deque(ip_win, cutoff)
                    if len(ip_win) >= self.RATE_LIMIT_PER_IP:
                        return self._retry_after_for_ts(ip_win, self.RATE_WINDOW_S, now), "ip_rate_limit"

                src_win = None
                if source_id:
                    src_win = self._lru_deque_locked(self._source_rate_windows, source_id)
                    self._prune_ts_deque(src_win, cutoff)
                    if len(src_win) >= self.RATE_LIMIT_PER_SOURCE:
                        return self._retry_after_for_ts(src_win, self.RATE_WINDOW_S, now), "source_rate_limit"

                self._prune_ts_deque(self._global_rate_window, cutoff)
                if len(self._global_rate_window) >= self.RATE_LIMIT_GLOBAL:
                    return self._retry_after_for_ts(self._global_rate_window, self.RATE_WINDOW_S, now), "global_rate_limit"

            # Check concurrency caps across device, source, and global
            active_dev = self._active_counts.get(device_key, 0)
            if count_rate and active_dev >= self.CONCURRENCY_CAP_PER_DEVICE:
                return 15, "device_concurrency_limit"
            if source_id:
                active_src = self._active_source_counts.get(source_id, 0)
                if active_src >= self.CONCURRENCY_CAP_PER_SOURCE:
                    return 15, "source_concurrency_limit"
            if self._active_global_count >= self.CONCURRENCY_CAP_GLOBAL:
                return 15, "global_concurrency_limit"

            # Commit all counters atomically
            if count_rate:
                dev_win.append(now)
                if ip_win is not None:
                    ip_win.append(now)
                if src_win is not None:
                    src_win.append(now)
                self._global_rate_window.append(now)
            self._active_counts[device_key] = active_dev + 1
            if source_id:
                self._active_source_counts[source_id] = self._active_source_counts.get(source_id, 0) + 1
            self._active_global_count += 1
            return 0, None

    def try_acquire_source_slot(self, source_id: str) -> tuple[int, str | None]:
        """Acquire per-source rate + concurrency slot (used after consume_grant identifies source_id)."""
        if not source_id:
            return 0, None
        with self._lock:
            active_src = self._active_source_counts.get(source_id, 0)
            if active_src >= self.CONCURRENCY_CAP_PER_SOURCE:
                return 15, "source_concurrency_limit"
            retry_after, reason = self._check_source_rate_locked(source_id)
            if reason:
                return retry_after, reason
            self._active_source_counts[source_id] = active_src + 1
            return 0, None

    def release_request_slot(self, device_key: str, source_id: str | None = None) -> None:
        with self._lock:
            active_dev = self._active_counts.get(device_key, 0)
            if active_dev <= 1:
                self._active_counts.pop(device_key, None)
            else:
                self._active_counts[device_key] = active_dev - 1
            if source_id:
                active_src = self._active_source_counts.get(source_id, 0)
                if active_src <= 1:
                    self._active_source_counts.pop(source_id, None)
                else:
                    self._active_source_counts[source_id] = active_src - 1
            if self._active_global_count > 0:
                self._active_global_count -= 1

    def check_source_rate(self, source_id: str) -> tuple[int, str | None]:
        """Record and check per-source sliding-window rate limit."""
        with self._lock:
            return self._check_source_rate_locked(source_id)

    def _check_source_rate_locked(self, source_id: str) -> tuple[int, str | None]:
        if not source_id or not self.download_quotas_enabled:
            return 0, None
        now = self._clock()
        src_win = self._lru_deque_locked(self._source_rate_windows, source_id)
        self._prune_ts_deque(src_win, now - self.RATE_WINDOW_S)
        if len(src_win) >= self.RATE_LIMIT_PER_SOURCE:
            return self._retry_after_for_ts(src_win, self.RATE_WINDOW_S, now), "source_rate_limit"
        src_win.append(now)
        return 0, None

    def check_and_record_volume(
        self,
        device_key: str,
        client_ip: str,
        source_id: str | None,
        num_bytes: int,
    ) -> tuple[int, str | None]:
        """Enforce sliding-window egress volume caps across device, IP, source, and global layers."""
        if not self.download_quotas_enabled or num_bytes <= 0:
            return 0, None
        ip_key = (client_ip or "").strip()[:64]
        with self._lock:
            now = self._clock()
            cutoff = now - self.VOLUME_WINDOW_S

            dev_vol = self._lru_deque_locked(self._device_volume, device_key)
            self._prune_vol_deque(dev_vol, cutoff)
            if sum(b for _, b in dev_vol) + num_bytes > self.VOLUME_LIMIT_PER_DEVICE_BYTES:
                return self._retry_after_for_vol(dev_vol, self.VOLUME_WINDOW_S, now), "device_volume_limit"

            ip_vol = None
            if ip_key:
                ip_vol = self._lru_deque_locked(self._ip_volume, ip_key)
                self._prune_vol_deque(ip_vol, cutoff)
                if sum(b for _, b in ip_vol) + num_bytes > self.VOLUME_LIMIT_PER_IP_BYTES:
                    return self._retry_after_for_vol(ip_vol, self.VOLUME_WINDOW_S, now), "ip_volume_limit"

            src_vol = None
            if source_id:
                src_vol = self._lru_deque_locked(self._source_volume, source_id)
                self._prune_vol_deque(src_vol, cutoff)
                if sum(b for _, b in src_vol) + num_bytes > self.VOLUME_LIMIT_PER_SOURCE_BYTES:
                    return self._retry_after_for_vol(src_vol, self.VOLUME_WINDOW_S, now), "source_volume_limit"

            self._prune_vol_deque(self._global_volume, cutoff)
            if sum(b for _, b in self._global_volume) + num_bytes > self.VOLUME_LIMIT_GLOBAL_BYTES:
                return self._retry_after_for_vol(self._global_volume, self.VOLUME_WINDOW_S, now), "global_volume_limit"

            dev_vol.append((now, num_bytes))
            if ip_vol is not None:
                ip_vol.append((now, num_bytes))
            if src_vol is not None:
                src_vol.append((now, num_bytes))
            self._global_volume.append((now, num_bytes))
            return 0, None

    # Backward-compatible helpers
    def try_acquire_device_slot(self, device_id: str) -> str | None:
        _, reason = self.try_acquire_request_slot(device_id)
        return reason

    def release_device_slot(self, device_id: str) -> None:
        self.release_request_slot(device_id)

    def active_requests_for_test(self) -> int:
        with self._lock:
            return sum(self._active_counts.values())

    # ── Single-track grants with Range resume budget and ACL visibility ─────

    def issue_grant(
        self,
        device_id: str,
        source_id: str,
        track_key: str,
        fmt: str,
        content_type: str,
        data_bytes: bytes,
        ttl_s: int = 120,
        max_uses: int | None = None,
        media_path: Path | None = None,
        media_sha256: str = "",
        visibility: str = "private",
        media_url: str = "",
        upstream_host_suffixes: tuple = (),
        upstream_headers: dict | None = None,
        upstream_expires_at: float | None = None,
        size: int = 0,
        dash: dict | None = None,
        decrypt: dict | None = None,
    ) -> dict:
        uses_cap = self.DEFAULT_GRANT_MAX_USES if max_uses is None else max(1, int(max_uses))
        digest = media_sha256 or (hashlib.sha256(data_bytes).hexdigest() if data_bytes else "")
        vis = "public" if visibility == "public" else "private"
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
                "media_path": media_path,
                "media_sha256": digest,
                "visibility": vis,
                "expires_at": now + ttl_s,
                "uses": 0,
                "max_uses": uses_cap,
                "media_url": media_url or "",
                "upstream_host_suffixes": tuple(str(s) for s in (upstream_host_suffixes or ())),
                "upstream_headers": dict(upstream_headers or {}),
                "upstream_expires_at": upstream_expires_at,
                "size": int(size or 0),
                "dash": dash,
                "decrypt": decrypt,
            }
            return {
                "grant_id": grant_id,
                "grant_url": f"/v1/grants/{grant_id}",
                "expires_in": ttl_s,
            }

    def consume_grant(
        self,
        grant_id: str,
        device_id: str,
        trust_scope: str = "owner_granted",
    ) -> tuple[dict | None, int, str | None]:
        with self._lock:
            now = self._clock()
            grant = self._grants.get(grant_id)
            if not grant:
                return None, 404, "not_found"
            if grant["device_id"] != device_id:
                return None, 403, "download_forbidden"
            if grant["expires_at"] <= now:
                del self._grants[grant_id]
                return None, 410, "grant_expired"
            if trust_scope != "owner_granted" and grant.get("visibility") != "public":
                return None, 403, "download_forbidden"
            if grant["uses"] >= grant["max_uses"]:
                del self._grants[grant_id]
                return None, 410, "grant_exhausted"
            grant["uses"] += 1
            snapshot = {
                "grant_id": grant["grant_id"],
                "track_key": grant["track_key"],
                "content_type": grant["content_type"],
                "data_bytes": grant["data_bytes"],
                "source_id": grant["source_id"],
                "media_path": grant["media_path"],
                "media_sha256": grant["media_sha256"],
                "visibility": grant.get("visibility", "private"),
                "format": grant["format"],
                "range_requests": grant["uses"],
                "max_uses": grant["max_uses"],
                "media_url": grant.get("media_url") or "",
                "upstream_host_suffixes": tuple(grant.get("upstream_host_suffixes") or ()),
                "upstream_headers": dict(grant.get("upstream_headers") or {}),
                "upstream_expires_at": grant.get("upstream_expires_at"),
                "size": grant.get("size") or 0,
                "dash": grant.get("dash"),
                "decrypt": grant.get("decrypt"),
            }
            if grant["uses"] >= grant["max_uses"]:
                del self._grants[grant_id]
            return snapshot, 200, None
