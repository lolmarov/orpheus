"""Root-only local provisioning. Client keys are displayed only on issuance."""
import argparse
import getpass
import grp
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import tempfile

root = Path("/etc/orpheus-dj")
clients = root / "clients.json"
token = root / "listenbrainz-token"


def save(path, contents):
    with tempfile.NamedTemporaryFile("w", dir=root, delete=False) as f:
        f.write(contents)
        f.flush()
        os.fchown(f.fileno(), 0, grp.getgrnam("orpheus-dj").gr_gid)
        os.fchmod(f.fileno(), 0o640)
    os.replace(f.name, path)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["issue", "revoke", "list", "set-token", "clear-token"])
    parser.add_argument("name", nargs="?")
    args = parser.parse_args()
    if os.getuid() != 0:
        parser.error("run as root")
    records = json.loads(clients.read_text())
    new = None
    if args.action == "list":
        print("\n".join(sorted(records)))
        return
    if args.action == "set-token":
        value = getpass.getpass("ListenBrainz user token: ").strip()
        if not re.fullmatch(r"[a-zA-Z0-9_-]{20,128}", value):
            parser.error("invalid token format")
        save(token, value)
    elif args.action == "clear-token":
        token.unlink(missing_ok=True)
    else:
        if not re.fullmatch(r"[a-zA-Z0-9_-]{1,48}", args.name or ""):
            parser.error("provide a device label")
        if args.action == "issue":
            if args.name in records:
                parser.error("label already exists")
            new = secrets.token_urlsafe(32)
            records[args.name] = hashlib.sha256(new.encode("ascii")).hexdigest()
        else:
            if args.name not in records:
                parser.error("unknown device")
            del records[args.name]
        save(clients, json.dumps(records))
    subprocess.run(["systemctl", "restart", "orpheus-dj.service"], check=True)
    if new:
        print(new)


if __name__ == "__main__":
    main()
