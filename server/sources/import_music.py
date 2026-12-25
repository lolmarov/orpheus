"""Owner-only batch import. Never run in the HTTP service or from a device request."""
from __future__ import annotations

import argparse
import ast
import contextlib
import hashlib
import html
import http.client
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time

from accounts import IMPORT_TOOLS
from adapters import (LibraryAdapter, MAX_MEDIA_BYTES, MAX_MANIFEST_BYTES,
                      MAX_LIBRARY_ENTRIES, _LIBRARY_FILE_DURATION_TOLERANCE_MS, _safe_library_path)


def _deezer_api(port, path, body=None):
    # The instance is local to the owner. No proxy, external URL or redirects.
    if type(port) is not int or not 1 <= port <= 65535:
        raise ValueError("invalid local port")
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=8)
    try:
        conn.request("GET" if body is None else "POST", path,
                     None if body is None else json.dumps(body),
                     headers={"Content-Type": "application/json"})
        resp = conn.getresponse()
        if resp.status != 200:
            raise ValueError("client failed")
        raw = resp.read(2_000_001)
        if len(raw) > 2_000_000:
            raise ValueError("queue too large")
        return json.loads(raw)
    finally:
        conn.close()


def _deezer(track, cfg):
    root = Path(cfg["music_root"]).resolve(strict=True)
    port = cfg["port"]
    task = _deezer_api(port, "/download", {"type": "track", "music_id": int(track),
                                          "add_to_playlist": False, "create_zip": False})["task_id"]
    if type(task) is not int:
        raise ValueError("invalid task")
    deadline = time.monotonic() + 150
    while time.monotonic() < deadline:
        row = next((r for r in _deezer_api(port, "/queue") if r.get("id") == task), None)
        if not row or row.get("state") == "failed":
            raise ValueError("missing or failed task")
        if row.get("state") == "mission accomplished":
            # Upstream serializes a Python list as escaped HTML, not JSON.
            text = html.unescape(row["result"])
            if len(text) > 4096 or not re.fullmatch(r"\[['\"].*['\"]\]", text):
                raise ValueError("invalid task result")
            names = ast.literal_eval(text)
            if type(names) is list and len(names) == 1:
                path = _safe_library_path(root, names[0])
                if path and path.suffix.lower() == ".flac":
                    return path
            raise ValueError("no FLAC")
        time.sleep(1)
    raise TimeoutError("download timed out")


def _fetch(provider, track, cfg, work):
    if provider == "deezer":
        return _deezer(track, cfg)
    if provider == "tidal":
        # Separate, already signed-in Tidekeeper profile for this account.
        profile = Path(cfg["profile"]).resolve(strict=True)
        subprocess.run(["tidekeeper", "-c", str(profile), "-o", str(work),
                        "-q", "HiFi", "-l", "https://tidal.com/browse/track/" + track],
                       stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                       stderr=subprocess.DEVNULL, timeout=180, check=True, cwd=work)
    elif provider == "qobuz":
        # Use only credentials explicitly provisioned by the owner.
        from qobuz_dl.core import QobuzDL
        with open(os.devnull, "w") as sink, contextlib.redirect_stdout(sink), contextlib.redirect_stderr(sink):
            client = QobuzDL(directory=str(work), quality=6, no_cover=True, quality_fallback=False)
            client.initialize_client(cfg["email"], cfg["password"], cfg["app_id"], cfg["secrets"])
            client.download_from_id(track, album=False)
    else:
        raise ValueError("unknown provider")
    files = list(work.rglob("*.flac"))
    if len(files) != 1 or not _safe_library_path(work, files[0].relative_to(work).as_posix()):
        raise ValueError("no unique FLAC")
    return files[0]


def _entry(row):
    track = row["track_id"]
    if (row.get("allow_download") is not True or row.get("visibility", "private") != "private"
            or not isinstance(track, str) or not re.fullmatch(r"[1-9][0-9]{0,17}", track)
            or not re.fullmatch(r"[A-Z]{2}[A-Z0-9]{3}[0-9]{7}", row["isrc"])
            or type(row.get("duration_ms")) is not int or row["duration_ms"] <= 0
            or any(not isinstance(row[k], str) or not row[k].strip() for k in ("title", "artist"))
            or not isinstance(row.get("version", ""), str)):
        raise ValueError("invalid or unauthorized entry")
    return dict(catalog_id=track, title=row["title"], artist=row["artist"], isrc=row["isrc"],
                version=row.get("version", ""), duration_ms=row["duration_ms"],
                visibility="private", allow_download=True)


def import_catalog(job, library):
    """Replace one private catalogue only when the entire batch is valid."""
    provider, key = job["provider"], job["account"]
    if (provider not in IMPORT_TOOLS or not re.fullmatch(r"[a-z0-9_]{1,64}", key)
            or not isinstance(job["tracks"], list) or len(job["tracks"]) > MAX_LIBRARY_ENTRIES):
        raise ValueError("invalid batch")
    entries = [_entry(t) for t in job["tracks"]]
    if len({e["catalog_id"] for e in entries}) != len(entries):
        raise ValueError("duplicate track")
    root = library.resolve() / "imports" / provider / key
    if root.resolve() != root:
        raise ValueError("unexpected destination")
    root.mkdir(parents=True, exist_ok=True)
    verifier = LibraryAdapter(key, provider, root)
    for entry in entries:
        track = entry["catalog_id"]
        with tempfile.TemporaryDirectory(dir=root) as temp:
            work = Path(temp)
            src = _fetch(provider, track, job["client"], work)
            if not 0 < src.stat().st_size < MAX_MEDIA_BYTES or src.is_symlink():
                raise ValueError("invalid export")
            staged = work / ".import"
            with src.open("rb") as stream, staged.open("xb") as out:
                shutil.copyfileobj(stream, out)
            with staged.open("rb") as stream:
                digest = hashlib.file_digest(stream, "sha256").hexdigest()
            info = verifier._validate_media_file(staged, digest)
            if not info or abs(info["duration_ms"] - entry["duration_ms"]) > _LIBRARY_FILE_DURATION_TOLERANCE_MS:
                raise ValueError("wrong format or duration")
            entry.update(file=digest + ".flac", sha256=digest)
            os.replace(staged, root / entry["file"])
    data = json.dumps(entries, ensure_ascii=False).encode()
    if len(data) > MAX_MANIFEST_BYTES:
        raise ValueError("index too large")
    with tempfile.TemporaryDirectory(dir=root) as temp:
        manifest = Path(temp) / "index.json"
        manifest.write_bytes(data)
        os.replace(manifest, root / "index.json")
    return len(entries)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Import a private, authorized FLAC catalog")
    parser.add_argument("job", type=Path)
    parser.add_argument("--library", type=Path, default=Path("/srv/orpheus-library"))
    args = parser.parse_args()
    try:
        count = import_catalog(json.loads(args.job.read_text("utf-8")), args.library)
    except (Exception, SystemExit):
        raise SystemExit("Import failed. Previous catalog preserved.") from None
    print(f"Imported {count} tracks.")
