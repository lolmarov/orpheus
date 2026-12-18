"""Root-only local provisioning for orpheus-sources. Tokens are displayed only on issuance."""
import argparse
import getpass
import grp
import hashlib
import os
import re
import secrets
import subprocess
import tempfile
from pathlib import Path

from auth import AuthStore

CONFIG_DIR = Path(os.environ.get("ORPHEUS_SOURCES_CONFIG_DIR", "/etc/orpheus-sources"))
STATE_DIR = Path(os.environ.get("ORPHEUS_SOURCES_STATE_DIR", "/var/lib/orpheus-sources"))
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
    parser.add_argument("action", choices=["set-owner-token", "generate-owner-token", "pair-device", "revoke-device", "list-devices"])
    parser.add_argument("arg", nargs="?")
    args = parser.parse_args()
    if hasattr(os, "getuid") and os.getuid() != 0:
        parser.error("run as root")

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
