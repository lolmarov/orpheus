"""App self-update storage and HTTP helpers for orpheus-sources.

Stores at most the current and previous release metadata plus their APK files
under `releases_dir` (default: `/var/lib/orpheus-sources/releases`).
Never buffers whole APKs in RAM (respects systemd MemoryMax=192M).
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import tempfile
import threading
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import BinaryIO

ALLOWED_ABIS = ("arm64-v8a", "armeabi-v7a", "universal")
ALLOWED_CHANNELS = ("stable", "beta")
MAX_APK_BYTES = 150 * 1024 * 1024
MAX_CHANGELOG_BYTES = 32768
MAX_SUMMARY_CHARS = 300
MAX_HIGHLIGHTS = 6
MAX_HIGHLIGHT_CHARS = 240
STREAM_CHUNK_BYTES = 65536
_SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
_VERSION_NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,31}$")
_APK_FILE_RE = re.compile(r"^(\d+)-(arm64-v8a|armeabi-v7a|universal)\.apk$")
_ZIP_LOCAL_HEADER = b"PK\x03\x04"


class AppUpdateError(Exception):
    """Domain error mapped directly to an HTTP status and machine code."""

    def __init__(self, status: int, code: str, message: str = ""):
        super().__init__(message or code)
        self.status = status
        self.code = code
        self.message = message or code


class FileRangeStream:
    """Streams a slice of an open binary file in 64 KiB chunks."""

    def __init__(self, file_obj: BinaryIO, remaining: int):
        self._file = file_obj
        self._remaining = max(0, int(remaining))
        self._closed = False

    def __iter__(self):
        return self

    def __next__(self) -> bytes:
        if self._closed or self._remaining <= 0:
            self.close()
            raise StopIteration
        chunk = self._file.read(min(STREAM_CHUNK_BYTES, self._remaining))
        if not chunk:
            self.close()
            raise StopIteration
        self._remaining -= len(chunk)
        return chunk

    def close(self) -> None:
        if not self._closed:
            self._closed = True
            try:
                self._file.close()
            except OSError:
                pass

    def __del__(self):
        self.close()


def _utc_now_iso() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def _sha256_file(path: Path) -> tuple[int, str]:
    h = hashlib.sha256()
    size = 0
    with path.open("rb") as f:
        while True:
            buf = f.read(STREAM_CHUNK_BYTES)
            if not buf:
                break
            size += len(buf)
            h.update(buf)
    return size, h.hexdigest()


def _atomic_write_json(path: Path, data: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    raw = json.dumps(data, ensure_ascii=False, indent=2).encode("utf-8")
    fd, tmp_name = tempfile.mkstemp(prefix=".tmp-", suffix=".json", dir=str(path.parent))
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(raw)
            f.flush()
            try:
                os.fsync(f.fileno())
            except OSError:
                pass
        try:
            os.chmod(tmp_name, 0o640)
        except OSError:
            pass
        os.replace(tmp_name, path)
    except BaseException:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise


def _read_json_if_exists(path: Path) -> dict | None:
    if not path.exists():
        return None
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        return data if isinstance(data, dict) else None
    except (OSError, ValueError):
        return None


def _validate_version_code(value) -> int:
    if isinstance(value, bool):
        raise AppUpdateError(400, "invalid_version_code")
    try:
        vc = int(value)
    except (TypeError, ValueError):
        raise AppUpdateError(400, "invalid_version_code")
    if vc <= 0 or vc > 2_000_000_000:
        raise AppUpdateError(400, "invalid_version_code")
    return vc


def _validate_abi(abi: str) -> str:
    val = (abi or "").strip()
    if val not in ALLOWED_ABIS:
        raise AppUpdateError(400, "invalid_abi")
    return val


def _validate_channel(channel: str | None) -> str:
    val = (channel or "stable").strip().lower()
    if val not in ALLOWED_CHANNELS:
        raise AppUpdateError(400, "invalid_channel")
    return val


class AppUpdateStore:
    """Manages APK files and current/previous release manifests atomically."""

    def __init__(self, releases_dir: Path, clock=time.time):
        self.root = Path(releases_dir)
        self.apk_dir = self.root / "apk"
        self.current_path = self.root / "current.json"
        self.previous_path = self.root / "previous.json"
        self._clock = clock
        self._lock = threading.RLock()

    def _apk_path_locked(self, version_code: int, abi: str) -> Path:
        vc = _validate_version_code(version_code)
        clean_abi = _validate_abi(abi)
        base = self.apk_dir.resolve()
        candidate = (base / f"{vc}-{clean_abi}.apk").resolve()
        if candidate.parent != base:
            raise AppUpdateError(400, "invalid_path")
        return candidate

    def save_apk_stream(
        self,
        version_code: int,
        abi: str,
        stream: BinaryIO,
        content_length: int,
        expected_sha256: str = "",
    ) -> dict:
        vc = _validate_version_code(version_code)
        clean_abi = _validate_abi(abi)
        if content_length <= 0:
            raise AppUpdateError(400, "invalid_content_length")
        if content_length > MAX_APK_BYTES:
            raise AppUpdateError(413, "apk_too_large")
        exp = (expected_sha256 or "").strip().lower()
        if exp and not _SHA256_RE.match(exp):
            raise AppUpdateError(400, "invalid_sha256")

        self.apk_dir.mkdir(parents=True, exist_ok=True)
        dest = self._apk_path_locked(vc, clean_abi)
        fd, tmp_name = tempfile.mkstemp(prefix=".upload-", suffix=".apk", dir=str(self.apk_dir))
        hasher = hashlib.sha256()
        received = 0
        header = b""
        try:
            with os.fdopen(fd, "wb") as out:
                remaining = content_length
                while remaining > 0:
                    chunk = stream.read(min(STREAM_CHUNK_BYTES, remaining))
                    if not chunk:
                        break
                    if len(header) < 4:
                        header += chunk[: 4 - len(header)]
                    out.write(chunk)
                    hasher.update(chunk)
                    received += len(chunk)
                    remaining -= len(chunk)
                out.flush()
                try:
                    os.fsync(out.fileno())
                except OSError:
                    pass
            if received != content_length:
                raise AppUpdateError(400, "incomplete_upload")
            if header != _ZIP_LOCAL_HEADER:
                raise AppUpdateError(400, "invalid_apk_archive")
            actual_sha = hasher.hexdigest()
            if exp and actual_sha != exp:
                raise AppUpdateError(422, "sha256_mismatch")
            try:
                os.chmod(tmp_name, 0o640)
            except OSError:
                pass
            with self._lock:
                os.replace(tmp_name, dest)
            return {
                "ok": True,
                "version_code": vc,
                "abi": clean_abi,
                "size_bytes": received,
                "sha256": actual_sha,
            }
        except BaseException:
            try:
                os.unlink(tmp_name)
            except OSError:
                pass
            raise

    def publish_release(self, payload: dict) -> dict:
        if not isinstance(payload, dict):
            raise AppUpdateError(400, "bad_request")
        vc = _validate_version_code(payload.get("version_code"))
        version_name = str(payload.get("version_name") or "").strip()
        if not _VERSION_NAME_RE.match(version_name):
            raise AppUpdateError(400, "invalid_version_name")
        channel = _validate_channel(payload.get("channel"))
        summary = str(payload.get("summary") or "").strip()
        if len(summary) > MAX_SUMMARY_CHARS:
            raise AppUpdateError(400, "summary_too_long")

        raw_highlights = payload.get("highlights") or []
        if not isinstance(raw_highlights, list) or len(raw_highlights) > MAX_HIGHLIGHTS:
            raise AppUpdateError(400, "invalid_highlights")
        highlights: list[str] = []
        for item in raw_highlights:
            s = str(item or "").strip()
            if s:
                if len(s) > MAX_HIGHLIGHT_CHARS:
                    raise AppUpdateError(400, "highlight_too_long")
                highlights.append(s)

        changelog_md = str(payload.get("changelog_md") or "").strip()
        if len(changelog_md.encode("utf-8")) > MAX_CHANGELOG_BYTES:
            raise AppUpdateError(400, "changelog_too_large")

        min_sup_raw = payload.get("min_supported_version_code", 0)
        if isinstance(min_sup_raw, bool):
            raise AppUpdateError(400, "invalid_min_supported_version_code")
        try:
            min_supported = int(min_sup_raw or 0)
        except (TypeError, ValueError):
            raise AppUpdateError(400, "invalid_min_supported_version_code")
        if min_supported < 0 or min_supported > vc:
            raise AppUpdateError(400, "invalid_min_supported_version_code")

        mandatory = bool(payload.get("mandatory", False))
        published_at = str(payload.get("published_at") or "").strip() or _utc_now_iso()

        raw_apks = payload.get("apks")
        with self._lock:
            verified_apks: dict[str, dict] = {}
            if raw_apks is None or raw_apks == {}:
                for abi in ALLOWED_ABIS:
                    p = self._apk_path_locked(vc, abi)
                    if p.is_file():
                        sz, sha = _sha256_file(p)
                        if sz <= 0 or sz > MAX_APK_BYTES:
                            raise AppUpdateError(400, "invalid_apk_size")
                        verified_apks[abi] = {"abi": abi, "size_bytes": sz, "sha256": sha}
            elif isinstance(raw_apks, dict):
                for abi_key, exp_val in raw_apks.items():
                    clean_abi = _validate_abi(str(abi_key))
                    if isinstance(exp_val, dict):
                        exp_sha = str(exp_val.get("sha256") or "").strip().lower()
                    else:
                        exp_sha = str(exp_val or "").strip().lower()
                    if exp_sha and not _SHA256_RE.match(exp_sha):
                        raise AppUpdateError(400, "invalid_sha256")
                    p = self._apk_path_locked(vc, clean_abi)
                    if not p.is_file():
                        raise AppUpdateError(404, "apk_not_found", f"APK missing for {clean_abi}")
                    sz, sha = _sha256_file(p)
                    if exp_sha and sha != exp_sha:
                        raise AppUpdateError(422, "sha256_mismatch", f"SHA-256 mismatch for {clean_abi}")
                    verified_apks[clean_abi] = {"abi": clean_abi, "size_bytes": sz, "sha256": sha}
            else:
                raise AppUpdateError(400, "invalid_apks")

            if not verified_apks:
                raise AppUpdateError(400, "no_apk_uploaded")

            release = {
                "version_code": vc,
                "version_name": version_name,
                "channel": channel,
                "published_at": published_at,
                "summary": summary,
                "highlights": highlights,
                "changelog_md": changelog_md,
                "min_supported_version_code": min_supported,
                "mandatory": mandatory,
                "apks": verified_apks,
            }

            old_current = _read_json_if_exists(self.current_path)
            if old_current is not None and old_current.get("version_code") != vc:
                _atomic_write_json(self.previous_path, old_current)
            _atomic_write_json(self.current_path, release)
            self._prune_old_apks_locked()
            return release

    def rollback_release(self) -> dict:
        with self._lock:
            prev = _read_json_if_exists(self.previous_path)
            if not prev:
                raise AppUpdateError(404, "no_previous_release")
            vc = _validate_version_code(prev.get("version_code"))
            apks = prev.get("apks") or {}
            if not isinstance(apks, dict) or not apks:
                raise AppUpdateError(409, "previous_release_invalid")
            for abi in apks:
                if not self._apk_path_locked(vc, abi).is_file():
                    raise AppUpdateError(409, "previous_apk_missing")
            old_current = _read_json_if_exists(self.current_path)
            _atomic_write_json(self.current_path, prev)
            if old_current is not None and old_current.get("version_code") != vc:
                _atomic_write_json(self.previous_path, old_current)
            return prev

    def delete_release(self) -> dict:
        with self._lock:
            old_current = _read_json_if_exists(self.current_path)
            if old_current is None:
                return {"ok": True, "removed": False}
            _atomic_write_json(self.previous_path, old_current)
            try:
                self.current_path.unlink()
            except FileNotFoundError:
                pass
            return {"ok": True, "removed": True, "version_code": old_current.get("version_code")}

    def _prune_old_apks_locked(self) -> None:
        if not self.apk_dir.is_dir():
            return
        keep: set[str] = set()
        for path in (self.current_path, self.previous_path):
            rel = _read_json_if_exists(path)
            if not rel:
                continue
            vc = rel.get("version_code")
            for abi in (rel.get("apks") or {}):
                keep.add(f"{vc}-{abi}.apk")
        for entry in self.apk_dir.iterdir():
            if not entry.is_file():
                continue
            m = _APK_FILE_RE.match(entry.name)
            if m and entry.name not in keep:
                try:
                    entry.unlink()
                except OSError:
                    pass

    def owner_status(self) -> dict:
        with self._lock:
            files = []
            if self.apk_dir.is_dir():
                for entry in sorted(self.apk_dir.iterdir(), key=lambda p: p.name):
                    if not entry.is_file() or not _APK_FILE_RE.match(entry.name):
                        continue
                    try:
                        st = entry.stat()
                        files.append({
                            "name": entry.name,
                            "size_bytes": st.st_size,
                            "mtime": int(st.st_mtime),
                        })
                    except OSError:
                        continue
            return {
                "current": _read_json_if_exists(self.current_path),
                "previous": _read_json_if_exists(self.previous_path),
                "files": files,
            }

    def check_update(
        self,
        client_version_code: int,
        abi: str,
        channel: str = "stable",
    ) -> tuple[str, dict]:
        try:
            client_vc = max(0, int(client_version_code))
        except (TypeError, ValueError):
            raise AppUpdateError(400, "invalid_version_code")
        req_abi = _validate_abi(abi)
        req_channel = _validate_channel(channel)

        with self._lock:
            rel = _read_json_if_exists(self.current_path)
            if not rel:
                payload = {"update_available": False, "latest": None}
                return '"empty"', payload
            if rel.get("channel", "stable") != req_channel:
                payload = {"update_available": False, "latest": None}
                return '"channel-empty"', payload

            apks = rel.get("apks") or {}
            chosen_abi = req_abi if req_abi in apks else ("universal" if "universal" in apks else None)
            if not chosen_abi:
                payload = {"update_available": False, "latest": None}
                return '"abi-none"', payload

            apk_meta = apks[chosen_abi]
            vc = int(rel["version_code"])
            apk_path = self._apk_path_locked(vc, chosen_abi)
            if not apk_path.is_file():
                payload = {"update_available": False, "latest": None}
                return '"missing"', payload

            min_sup = int(rel.get("min_supported_version_code") or 0)
            update_available = vc > client_vc
            mandatory = bool(rel.get("mandatory", False) or (min_sup > 0 and client_vc < min_sup))
            sha = str(apk_meta["sha256"])

            latest = {
                "version_code": vc,
                "version_name": rel["version_name"],
                "channel": rel.get("channel", "stable"),
                "published_at": rel.get("published_at", ""),
                "summary": rel.get("summary", ""),
                "highlights": list(rel.get("highlights") or []),
                "changelog_md": rel.get("changelog_md", ""),
                "min_supported_version_code": min_sup,
                "mandatory": mandatory,
                "apk": {
                    "abi": chosen_abi,
                    "size_bytes": int(apk_meta["size_bytes"]),
                    "sha256": sha,
                    "url": f"/v1/app/releases/{vc}/{chosen_abi}.apk",
                },
            }
            payload = {
                "update_available": update_available,
                "latest": latest,
            }
            etag_seed = json.dumps(
                {
                    "vc": vc,
                    "abi": chosen_abi,
                    "sha": sha,
                    "ua": update_available,
                    "m": mandatory,
                    "cl": rel.get("changelog_md", ""),
                    "hl": rel.get("highlights") or [],
                    "sum": rel.get("summary", ""),
                },
                sort_keys=True,
                ensure_ascii=False,
            ).encode("utf-8")
            etag = f'"{hashlib.sha256(etag_seed).hexdigest()[:24]}"'
            return etag, payload

    def open_apk_file(self, version_code: int, abi: str) -> tuple[Path, int, str, str]:
        vc = _validate_version_code(version_code)
        clean_abi = _validate_abi(abi)
        with self._lock:
            rel = _read_json_if_exists(self.current_path)
            if not rel or int(rel.get("version_code") or 0) != vc:
                prev = _read_json_if_exists(self.previous_path)
                if prev and int(prev.get("version_code") or 0) == vc:
                    rel = prev
                else:
                    raise AppUpdateError(404, "release_not_found")
            apks = rel.get("apks") or {}
            apk_meta = apks.get(clean_abi)
            if not apk_meta:
                raise AppUpdateError(404, "apk_not_found")
            path = self._apk_path_locked(vc, clean_abi)
            if not path.is_file():
                raise AppUpdateError(404, "apk_not_found")
            size = int(path.stat().st_size)
            sha = str(apk_meta.get("sha256") or "")
            ver_name = str(rel.get("version_name") or str(vc))
            return path, size, sha, ver_name
