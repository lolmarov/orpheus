"""Local-only account setup. Read one token from SSH stdin, print only a status."""
import http.client
import json
import re
import sys
import time


def configure(value, validate, read, write, restart, on_error=None):
    previous = read()
    candidate = previous if value is None else value
    if candidate is None:
        return "EMPTY"
    if not re.fullmatch(r"[a-zA-Z0-9_-]{20,128}", candidate):
        return "INVALID"
    try:
        if not validate(candidate):
            return "INVALID"
    except (OSError, ValueError, http.client.HTTPException):
        return "OFFLINE"
    if value is not None and candidate != previous:
        write(candidate)
        try:
            restart()
        except Exception as update_err:
            try:
                write(previous)
            except Exception as rollback_err:
                if on_error is not None:
                    on_error("ROLLBACK_WRITE_FAILED", update_err, rollback_err)
                return "ROLLBACK_WRITE_FAILED"
            try:
                restart()
            except Exception as rollback_err:
                if on_error is not None:
                    on_error("ROLLBACK_RESTART_FAILED", update_err, rollback_err)
                return "ROLLBACK_RESTART_FAILED"
            if on_error is not None:
                on_error("ERROR", update_err, None)
            return "ERROR"
    return "READY"


def run_configure(value, validate, read, write, restart, healthy, err=None):
    diagnostics = []

    def on_error(status, update_err, rollback_err):
        diagnostics.append((status, update_err, rollback_err))

    result = configure(value, validate, read, write, restart, on_error=on_error)
    if result in ("READY", "EMPTY"):
        try:
            is_healthy = bool(healthy())
        except Exception:
            is_healthy = False
        return result if is_healthy else "ERROR"
    if diagnostics:
        status, update_err, rollback_err = diagnostics[-1]
        try:
            is_healthy = bool(healthy())
        except Exception:
            is_healthy = False
        if err is not None:
            rb = type(rollback_err).__name__ if rollback_err is not None else "none"
            err.write(
                f"rollback={status} update_error={type(update_err).__name__} "
                f"rollback_error={rb} process_healthy={str(is_healthy).lower()}\n"
            )
        if result in ("ROLLBACK_WRITE_FAILED", "ROLLBACK_RESTART_FAILED"):
            return f"{result}:{'HEALTHY' if is_healthy else 'UNHEALTHY'}"
    return result


def validate(value):
    conn = http.client.HTTPSConnection("api.listenbrainz.org", timeout=6)
    try:
        conn.request("GET", "/1/validate-token", headers={
            "Authorization": "Token " + value, "User-Agent": "OrpheusDJ/0.5"})
        response = conn.getresponse()
        if response.status != 200:
            raise OSError()
        valid = json.loads(response.read(4096)).get("valid")
        if type(valid) is not bool:
            raise ValueError()
        return valid
    finally:
        conn.close()


def main():
    import fcntl
    import subprocess
    import manage

    def read():
        return manage.token.read_text().strip() if manage.token.exists() else None

    def write(value):
        if value is None:
            manage.token.unlink(missing_ok=True)
        else:
            manage.save(manage.token, value)

    def healthy():
        conn = http.client.HTTPConnection("127.0.0.1", 19187, timeout=1)
        try:
            conn.request("GET", "/health")
            response = conn.getresponse()
            data = json.loads(response.read(4096))
            return (response.status == 200 and data.get("service") == "orpheus-dj"
                    and data.get("ok") is True and data.get("lookup") is bool(read()))
        except (OSError, ValueError, http.client.HTTPException):
            return False
        finally:
            conn.close()

    def restart():
        subprocess.run(["systemctl", "restart", "orpheus-dj.service"], timeout=12, check=True)
        for _ in range(20):
            if healthy():
                return
            time.sleep(.2)
        raise RuntimeError()

    data = sys.stdin.buffer.readline(256).decode("ascii").strip()
    with (manage.root / ".account.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        return run_configure(data or None, validate, read, write, restart, healthy, err=sys.stderr)


if __name__ == "__main__":
    try:
        print(main())
    except Exception:
        print("ERROR")
