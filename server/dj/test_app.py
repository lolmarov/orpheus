import hashlib
import io
import json
import unittest
import uuid

import account
from app import create_app

KEY = "A" * 43
KEY_HASH = hashlib.sha256(KEY.encode("ascii")).hexdigest()
SERVICE_TOKEN = "svc-token"
TIME = 1_700_000_000.0


class Clock:
    def __init__(self, value=TIME):
        self.value = value

    def __call__(self):
        return self.value


class FakeUpstream:
    def __init__(self, responder):
        self.responder = responder
        self.calls = []

    def __call__(self, method, path, payload, token):
        self.calls.append({"method": method, "path": path, "payload": payload, "token": token})
        return self.responder(method, path, payload, token)


def call(app, method, path, body=None, headers=None, content_type="application/json", auth=None):
    raw = b"" if body is None else (body if isinstance(body, bytes) else json.dumps(body).encode("utf-8"))
    environ = {
        "REQUEST_METHOD": method,
        "PATH_INFO": path,
        "SERVER_NAME": "localhost",
        "SERVER_PORT": "80",
        "SERVER_PROTOCOL": "HTTP/1.0",
        "wsgi.version": (1, 0),
        "wsgi.url_scheme": "http",
        "wsgi.input": io.BytesIO(raw),
        "wsgi.errors": io.StringIO(),
        "wsgi.multithread": False,
        "wsgi.multiprocess": False,
        "wsgi.run_once": False,
        "CONTENT_LENGTH": str(len(raw)),
    }
    if content_type is not None:
        environ["CONTENT_TYPE"] = content_type
    if auth is not None:
        environ["HTTP_AUTHORIZATION"] = auth
    for key, value in (headers or {}).items():
        environ["HTTP_" + key.upper().replace("-", "_")] = value

    captured = {}

    def start_response(status, response_headers):
        captured["status"] = status
        captured["headers"] = response_headers

    chunks = app(environ, start_response)
    data = b"".join(chunks)
    if hasattr(chunks, "close"):
        chunks.close()
    payload = json.loads(data.decode("utf-8")) if data else None
    return captured["status"], payload, captured["headers"]


def mbid(n):
    return str(uuid.UUID(int=n))


def popularity_responder(method, path, payload, token):
    assert method == "POST"
    assert path == "/1/popularity/recording"
    assert isinstance(payload, dict)
    items = []
    for item in reversed(payload["recording_mbids"]):
        if item == mbid(999):
            items.append({"recording_mbid": item})
        else:
            items.append({
                "recording_mbid": item,
                "total_user_count": 10 + int(uuid.UUID(item).int),
                "total_listen_count": 100 + int(uuid.UUID(item).int),
            })
    return 200, items, {"Content-Type": "application/json"}


def lookup_responder(method, path, payload, token):
    assert method == "GET"
    assert path == "/1/metadata/lookup/"
    assert isinstance(payload, dict)
    recording = payload.get("recording_name")
    if recording == mbid(999):
        return 404, {"error": "not found"}, {"Content-Type": "application/json"}
    return 200, {
        "recording_mbid": mbid(51),
        "recording_name": recording,
        "artist_credit_name": payload.get("artist_name"),
        "artist_credit_mbids": [mbid(7)],
        "release_name": payload.get("release_name"),
        "releases": [],
        "extra_noise": True,
    }, {"Content-Type": "application/json"}


class Base(unittest.TestCase):
    def build(self, token=SERVICE_TOKEN, responder=popularity_responder):
        self.clock = Clock()
        self.upstream = FakeUpstream(responder)
        app = create_app({KEY_HASH}, token, self.upstream, self.clock)
        return app

    def bearer(self, key=KEY):
        return "Bearer " + key

    def assert_status(self, result, expected):
        status, body, _ = result
        self.assertEqual(status.split()[0], str(expected), body)
        return body


class ConcurrentLookupTests(Base):
    def test_slow_miss_does_not_block_cached_or_unrelated_requests(self):
        from concurrent.futures import ThreadPoolExecutor
        from threading import Event
        started, release = Event(), Event()

        def respond(method, path, payload, token):
            if payload["recording_mbids"] == [mbid(2)]:
                started.set()
                release.wait(5)
            return popularity_responder(method, path, payload, token)

        app = self.build(responder=respond)
        def request(n):
            return call(app, "POST", "/v1/popularity", {"recording_mbids": [mbid(n)]}, auth=self.bearer())

        self.assert_status(request(1), 200)
        with ThreadPoolExecutor(4) as pool:
            slow = pool.submit(request, 2)
            try:
                self.assertTrue(started.wait(1))
                same = pool.submit(request, 2)
                self.assert_status(pool.submit(request, 1).result(1), 200)
                self.assert_status(pool.submit(request, 3).result(1), 200)
            finally:
                release.set()
            self.assert_status(slow.result(), 200)
            self.assert_status(same.result(), 200)
        self.assertEqual(len(self.upstream.calls), 3)

    def test_third_distinct_miss_returns_503_busy_while_cached_succeeds(self):
        from concurrent.futures import ThreadPoolExecutor
        from threading import Event, Lock
        both_in_flight, release = Event(), Event()
        gate = Lock()
        active = 0

        def respond(method, path, payload, token):
            nonlocal active
            if payload["recording_mbids"] in ([mbid(2)], [mbid(3)]):
                with gate:
                    active += 1
                    if active == 2:
                        both_in_flight.set()
                release.wait(10)
            return popularity_responder(method, path, payload, token)

        app = self.build(responder=respond)
        def request(n):
            return call(app, "POST", "/v1/popularity", {"recording_mbids": [mbid(n)]}, auth=self.bearer())

        self.assert_status(request(1), 200)
        with ThreadPoolExecutor(4) as pool:
            slow_a = pool.submit(request, 2)
            slow_b = pool.submit(request, 3)
            try:
                self.assertTrue(both_in_flight.wait(2))
                self.assert_status(pool.submit(request, 1).result(1), 200)
                status, body, headers = request(4)
                self.assertEqual(status.split()[0], "503", body)
                self.assertEqual(body, {"error": "busy"})
                self.assertIn(("Retry-After", "3"), headers)
            finally:
                release.set()
            self.assert_status(slow_a.result(), 200)
            self.assert_status(slow_b.result(), 200)
        self.assertEqual(len(self.upstream.calls), 3)


class HealthTests(Base):
    def test_health_without_key(self):
        app = self.build()
        status, body, headers = call(app, "GET", "/health")
        self.assertEqual(status.split()[0], "200")
        self.assertIs(body["lookup"], True)
        self.assertEqual(self.upstream.calls, [])

    def test_health_lookup_false_without_token(self):
        app = self.build(token="")
        status, body, _ = call(app, "GET", "/health")
        self.assertEqual(status.split()[0], "200")
        self.assertIs(body["lookup"], False)

    def test_unknown_path_with_key_404(self):
        for responder in (popularity_responder, lookup_responder):
            app = self.build(responder=responder)
            self.assert_status(call(app, "GET", "/nope", auth=self.bearer()), 404)


class PopularityTests(Base):
    def payload(self, n=3):
        return {"recording_mbids": [mbid(i) for i in range(1, n + 1)]}

    def test_order_and_nulls(self):
        app = self.build()
        ids = [mbid(1), mbid(999), mbid(3)]
        body = self.assert_status(
            call(app, "POST", "/v1/popularity", {"recording_mbids": ids}, auth=self.bearer()), 200
        )
        self.assertEqual([i["recording_mbid"] for i in body["items"]], ids)
        self.assertIsNone(body["items"][1]["total_user_count"])
        self.assertIsNone(body["items"][1]["total_listen_count"])
        self.assertEqual(body["items"][0]["total_listen_count"], 101)
        self.assertEqual(self.upstream.calls[0]["path"], "/1/popularity/recording")
        self.assertIsInstance(self.upstream.calls[0]["payload"], dict)
        for item in body["items"]:
            self.assertEqual(set(item), {"recording_mbid", "total_user_count", "total_listen_count"})

    def test_cache_same_request(self):
        app = self.build()
        body = self.payload()
        for _ in range(2):
            self.assert_status(call(app, "POST", "/v1/popularity", body, auth=self.bearer()), 200)
        self.assertEqual(len(self.upstream.calls), 1)

    def test_missing_key_401(self):
        app = self.build()
        self.assert_status(call(app, "POST", "/v1/popularity", self.payload()), 401)
        self.assert_status(call(app, "POST", "/v1/popularity", self.payload(), auth=self.bearer("B"*43)), 401)
        self.assertEqual(self.upstream.calls, [])

    def test_invalid_ids_and_bounds_400(self):
        app = self.build()
        bad = [
            {"recording_mbids": []},
            {"recording_mbids": [mbid(i) for i in range(1, 52)]},
            {"recording_mbids": ["not-a-uuid"]},
            {"recording_mbids": [mbid(1), 5]},
            {"recording_mbids": mbid(1)},
            {"recording_mbids": None},
            {},
        ]
        for body in bad:
            with self.subTest(body=body):
                self.assert_status(call(app, "POST", "/v1/popularity", body, auth=self.bearer()), 400)
        self.assertEqual(self.upstream.calls, [])

    def test_garbage_json_400(self):
        app = self.build()
        self.assert_status(call(app, "POST", "/v1/popularity", b"{not json", auth=self.bearer()), 400)

    def test_wrong_content_type_415(self):
        app = self.build()
        self.assert_status(
            call(app, "POST", "/v1/popularity", self.payload(), auth=self.bearer(), content_type="text/plain"), 415
        )

    def test_rate_limit_429(self):
        state = {"n": 0}

        def responder(method, path, payload, token):
            state["n"] += 1
            if state["n"] == 1:
                return 429, {"error": "rate limited"}, {"X-RateLimit-Reset-In": "20"}
            return popularity_responder(method, path, payload, token)

        app = self.build(responder=responder)
        body = self.payload()
        self.assert_status(call(app, "POST", "/v1/popularity", body, auth=self.bearer()), 429)
        self.clock.value = TIME + 10
        self.assert_status(call(app, "POST", "/v1/popularity", body, auth=self.bearer()), 429)
        calls_before = len(self.upstream.calls)
        self.assertEqual(calls_before, 1)
        self.clock.value = TIME + 21
        self.assert_status(call(app, "POST", "/v1/popularity", body, auth=self.bearer()), 200)
        self.assertEqual(len(self.upstream.calls), 2)


class LookupTests(Base):
    def test_lookup_normalized(self):
        app = self.build(responder=lookup_responder)
        body = self.assert_status(
            call(
                app, "POST", "/v1/lookup",
                {"artist_name": "Artist", "recording_name": "Track", "release_name": "Album"},
                auth=self.bearer(),
            ),
            200,
        )
        self.assertEqual(
            body,
            {"recording_mbid": mbid(51), "recording_name": "Track", "artist_credit_name": "Artist", "release_name": "Album"},
        )
        self.assertEqual(self.upstream.calls[0]["method"], "GET")
        self.assertEqual(self.upstream.calls[0]["path"], "/1/metadata/lookup/")
        self.assertIsInstance(self.upstream.calls[0]["payload"], dict)

    def test_lookup_optional_release(self):
        app = self.build(responder=lookup_responder)
        self.assert_status(
            call(app, "POST", "/v1/lookup", {"artist_name": "A", "recording_name": "T"}, auth=self.bearer()), 200
        )

    def test_no_token_503(self):
        app = self.build(token="", responder=lookup_responder)
        self.assert_status(
            call(app, "POST", "/v1/lookup", {"artist_name": "A", "recording_name": "T"}, auth=self.bearer()), 503
        )
        self.assertEqual(self.upstream.calls, [])

    def test_lookup_missing_key_401(self):
        app = self.build(responder=lookup_responder)
        self.assert_status(call(app, "POST", "/v1/lookup", {"artist_name": "A", "recording_name": "T"}), 401)

    def test_lookup_wrong_key_401(self):
        app = self.build(responder=lookup_responder)
        self.assert_status(
            call(app, "POST", "/v1/lookup", {"artist_name": "A", "recording_name": "T"}, auth=self.bearer("C" * 43)), 401
        )

    def test_lookup_bad_bodies_400(self):
        app = self.build(responder=lookup_responder)
        bad = [
            {},
            {"artist_name": "A"},
            {"recording_name": "T"},
            {"artist_name": "", "recording_name": "T"},
            {"artist_name": "A", "recording_name": 5},
            {"artist_name": ["A"], "recording_name": "T"},
            {"artist_name": "A", "recording_name": "T", "release_name": 7},
            {"artist_name": "A", "recording_name": "T", "release_name": None},
            {"artist_name": "A", "recording_name": "nope", "release_name": False},
        ]
        for body in bad:
            with self.subTest(body=body):
                self.assert_status(call(app, "POST", "/v1/lookup", body, auth=self.bearer()), 400)

    def test_lookup_garbage_json_400(self):
        app = self.build(responder=lookup_responder)
        self.assert_status(
            call(app, "POST", "/v1/lookup", b"garbage", auth=self.bearer()), 400
        )

    def test_lookup_wrong_content_type_415(self):
        app = self.build(responder=lookup_responder)
        self.assert_status(
            call(app, "POST", "/v1/lookup", {"artist_name": "A", "recording_name": "T"},
                 auth=self.bearer(), content_type="application/x-www-form-urlencoded"),
            415,
        )

    def test_lookup_rate_limit_429(self):
        state = {"n": 0}

        def responder(method, path, payload, token):
            state["n"] += 1
            if state["n"] == 1:
                return 429, {}, {"X-RateLimit-Reset-In": "20"}
            return lookup_responder(method, path, payload, token)

        app = self.build(responder=responder)
        body = {"artist_name": "A", "recording_name": "T"}
        self.assert_status(call(app, "POST", "/v1/lookup", body, auth=self.bearer()), 429)
        self.clock.value = TIME + 19
        self.assert_status(call(app, "POST", "/v1/lookup", body, auth=self.bearer()), 429)
        self.assertEqual(len(self.upstream.calls), 1)
        self.clock.value = TIME + 20
        self.assert_status(call(app, "POST", "/v1/lookup", body, auth=self.bearer()), 200)
        self.assertEqual(len(self.upstream.calls), 2)


class AccountRollbackDiagnosticsTests(unittest.TestCase):
    OLD_TOKEN = "O" * 24
    NEW_TOKEN = "N" * 24

    def test_rollback_restart_failure_surfaces_reasons_and_health_without_secrets(self):
        for healthy_after, expected_suffix in ((False, "UNHEALTHY"), (True, "HEALTHY")):
            with self.subTest(healthy_after=healthy_after):
                err = io.StringIO()
                writes = []
                restarts = 0

                def write(value):
                    writes.append(value)

                def restart():
                    nonlocal restarts
                    restarts += 1
                    if restarts == 1:
                        raise RuntimeError("update restart boom")
                    raise TimeoutError("rollback restart boom")

                out = account.run_configure(
                    self.NEW_TOKEN,
                    lambda _: True,
                    lambda: self.OLD_TOKEN,
                    write,
                    restart,
                    lambda: healthy_after,
                    err=err,
                )
                self.assertEqual(out, f"ROLLBACK_RESTART_FAILED:{expected_suffix}")
                self.assertEqual(writes, [self.NEW_TOKEN, self.OLD_TOKEN])
                diag = err.getvalue()
                self.assertIn("rollback=ROLLBACK_RESTART_FAILED", diag)
                self.assertIn("update_error=RuntimeError", diag)
                self.assertIn("rollback_error=TimeoutError", diag)
                self.assertIn(f"process_healthy={str(healthy_after).lower()}", diag)
                self.assertNotIn(self.OLD_TOKEN, diag)
                self.assertNotIn(self.NEW_TOKEN, diag)

    def test_rollback_write_failure_surfaces_reasons_and_health(self):
        err = io.StringIO()
        writes = 0

        def write(value):
            nonlocal writes
            writes += 1
            if writes == 2:
                raise OSError("disk full")

        def restart():
            raise RuntimeError("restart failed")

        out = account.run_configure(
            self.NEW_TOKEN,
            lambda _: True,
            lambda: self.OLD_TOKEN,
            write,
            restart,
            lambda: False,
            err=err,
        )
        self.assertEqual(out, "ROLLBACK_WRITE_FAILED:UNHEALTHY")
        diag = err.getvalue()
        self.assertIn("rollback=ROLLBACK_WRITE_FAILED", diag)
        self.assertIn("update_error=RuntimeError", diag)
        self.assertIn("rollback_error=OSError", diag)
        self.assertIn("process_healthy=false", diag)
        self.assertNotIn(self.OLD_TOKEN, diag)
        self.assertNotIn(self.NEW_TOKEN, diag)

    def test_ready_or_empty_unhealthy_process_returns_error(self):
        for old in (None, self.OLD_TOKEN):
            with self.subTest(old=old):
                out = account.run_configure(
                    None,
                    lambda _: True,
                    lambda: old,
                    lambda _: None,
                    lambda: None,
                    lambda: False,
                    err=io.StringIO(),
                )
                self.assertEqual(out, "ERROR")


if __name__ == "__main__":
    unittest.main()
