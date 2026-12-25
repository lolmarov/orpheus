"""Root-only local provisioning for orpheus-sources. Tokens are displayed only on issuance."""
import argparse
import getpass
import grp
import hashlib
import json
import os
import re
import secrets
import subprocess
import tempfile
from pathlib import Path

from app_updates import AppUpdateStore
from auth import AuthStore

CONFIG_DIR = Path(os.environ.get("ORPHEUS_SOURCES_CONFIG_DIR", "/etc/orpheus-sources"))
STATE_DIR = Path(os.environ.get("ORPHEUS_SOURCES_STATE_DIR", "/var/lib/orpheus-sources"))
RELEASES_DIR = Path(os.environ.get("ORPHEUS_RELEASES_DIR", str(STATE_DIR / "releases")))
OWNER_HASH = CONFIG_DIR / "owner-token-hash"
DEVICES = STATE_DIR / "devices.json"


def save(path: Path, contents: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile("w", dir=path.parent, delete=False, encoding="utf-8") as f:
        f.write(contents)
        f.flush()
        os.fchown(f.fileno(), 0, grp.getgrnam("orpheus-sources").gr_gid)
        os.fchmod(f.fileno(), 0o640)
    os.replace(f.name, path)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "action",
        choices=["set-owner-token", "generate-owner-token", "pair-device", "revoke-device", "list-devices", "publish-release"],
    )
    parser.add_argument("arg", nargs="?")
    parser.add_argument("--apk", help="Path to APK file (for publish-release)")
    parser.add_argument("--version-code", type=int, help="Android versionCode")
    parser.add_argument("--version-name", help="Android versionName")
    parser.add_argument("--abi", default="arm64-v8a", help="APK ABI: arm64-v8a, armeabi-v7a, universal")
    parser.add_argument("--channel", default="stable", help="Release channel: stable or beta")
    parser.add_argument("--summary", default="", help="Short release summary")
    parser.add_argument("--highlight", action="append", default=[], help="Release highlight bullet (repeatable)")
    parser.add_argument("--changelog-file", help="Path to UTF-8 Markdown changelog")
    parser.add_argument("--min-supported", type=int, default=0, help="Minimum supported versionCode")
    parser.add_argument("--mandatory", action="store_true", help="Mark release mandatory")
    args = parser.parse_args()
    if hasattr(os, "getuid") and os.getuid() != 0:
        parser.error("run as root")

    if args.action == "publish-release":
        if not args.apk or not args.version_code or not args.version_name:
            parser.error("provide --apk, --version-code and --version-name")
        apk_path = Path(args.apk)
        if not apk_path.is_file():
            parser.error(f"APK not found: {apk_path}")
        changelog_md = Path(args.changelog_file).read_text(encoding="utf-8") if args.changelog_file else ""
        updates = AppUpdateStore(RELEASES_DIR)
        with apk_path.open("rb") as fh:
            upload = updates.save_apk_stream(
                args.version_code,
                args.abi,
                fh,
                apk_path.stat().st_size,
            )
        rel = updates.publish_release({
            "version_code": args.version_code,
            "version_name": args.version_name,
            "channel": args.channel,
            "summary": args.summary,
            "highlights": args.highlight,
            "changelog_md": changelog_md,
            "min_supported_version_code": args.min_supported,
            "mandatory": args.mandatory,
            "apks": {args.abi: upload["sha256"]},
        })
        if hasattr(os, "chown"):
            import pwd
            uid = pwd.getpwnam("orpheus-sources").pw_uid
            gid = grp.getgrnam("orpheus-sources").gr_gid
            for p in [RELEASES_DIR, RELEASES_DIR / "apk", *RELEASES_DIR.rglob("*")]:
                try:
                    os.chown(p, uid, gid)
                    os.chmod(p, 0o750 if p.is_dir() else 0o640)
                except OSError:
                    pass
        print(json.dumps({"ok": True, "version_code": rel["version_code"], "version_name": rel["version_name"], "abi": args.abi, "sha256": upload["sha256"]}, ensure_ascii=False))
        return

    if args.action == "set-owner-token":
        value = getpass.getpass("Owner bearer token: ").strip()
        if not re.fullmatch(r"[A-Za-z0-9_.-]{24,128}", value):
            parser.error("invalid token format (24-128 chars)")
        save(OWNER_HASH, hashlib.sha256(value.encode("utf-8")).hexdigest())
        subprocess.run(["systemctl", "restart", "orpheus-sources.service"], check=True)
        print("owner token updated")
        return

    if args.action == "generate-owner-token":
        token = secrets.token_urlsafe(32)
        save(OWNER_HASH, hashlib.sha256(token.encode("utf-8")).hexdigest())
        subprocess.run(["systemctl", "restart", "orpheus-sources.service"], check=True)
        print(token)
        return

    store = AuthStore(state_path=DEVICES)
    if args.action == "list-devices":
        for d in store.list_devices():
            state = "revoked" if d["revoked"] else "active"
            print(f"{d['device_id']}  {state}  {d['label']}")
        return

    if args.action == "pair-device":
        label = (args.arg or "Phone").strip()
        res = store.create_pair_code(label)
        print(res["pair_code"])
        return

    if args.action == "revoke-device":
        if not args.arg:
            parser.error("provide device_id")
        dev = store.revoke_device(args.arg)
        if not dev:
            parser.error("unknown device")
        subprocess.run(["systemctl", "restart", "orpheus-sources.service"], check=True)
        print(f"revoked {dev['device_id']}")


if __name__ == "__main__":
    main()
