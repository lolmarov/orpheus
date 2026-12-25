"""Exercise the actual private/public split and a file grant without provider credentials."""
import hashlib
import json
import tempfile
import unittest
from pathlib import Path

from accounts import Accounts
from adapters import make_test_flac
from app import create_app, restricted
from auth import AuthStore
from test_sources import OWNER_TOKEN, wsgi_call as invoke


def wsgi_call(app, method, path, body=None, auth=None):
    return invoke(app, method, path, body, "Bearer " + auth if auth else None)


class DeploymentTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.music = self.root / "music"
        self.music.mkdir()
        self.auth = AuthStore(owner_token_hash=hashlib.sha256(OWNER_TOKEN.encode()).hexdigest())
        self.restart()

    def restart(self):
        self.accounts = Accounts(self.root, self.root / "providers.json", self.music)
        app = create_app(self.auth, accounts=self.accounts)
        self.public = restricted(app, public=True)
        self.private = restricted(app, public=False)

    def owner(self, path, data=None, expected=200):
        code, body, _ = wsgi_call(self.private, "GET" if data is None else "POST",
                                  "/owner/" + path, data, OWNER_TOKEN)
        self.assertEqual(expected, code, body)
        return body

    def pair(self):
        pair = self.owner("devices/pair", {"label": "Monitor"})
        data = {"pair_code": pair["pair_code"]}
        status, dev, _ = wsgi_call(self.public, "POST", "/v1/pair/claim", data)
        self.assertEqual(status, 200)
        self.assertEqual(wsgi_call(self.public, "POST", "/v1/pair/claim", data)[0], 401)
        return dev

    def test_public_routes_and_real_auth_boundary(self):
        for path in ["/owner/sources", "/owner/devices/pair", "/oauth/callback", "/owner/status"]:
            self.assertEqual(wsgi_call(self.public, "GET", path, auth=OWNER_TOKEN)[0], 404)
        self.assertEqual(wsgi_call(self.private, "GET", "/owner/sources")[0], 401)
        device = self.pair()
        self.assertEqual(wsgi_call(self.private, "GET", "/owner/status", auth=device["device_token"])[0], 401)
        self.assertEqual(wsgi_call(self.public, "GET", "/v1/status", auth=OWNER_TOKEN)[0], 401)
        self.assertEqual(self.owner("status")["active_sources"], 0)
        self.assertNotIn("test_source", str(self.owner("sources")))

    def test_independent_accounts_and_order_survive_restart(self):
        for pid in ("qobuz", "tidal", "deezer"):
            data = {"provider_id": pid, "priority": 75, "label": "Second"}
            row = self.owner("accounts", data)["source"]
            self.assertEqual(row["can_connect"], pid == "deezer")
            self.assertTrue(row["removable"])
            other = self.owner("accounts", data)["source"]
            self.assertNotEqual(row["id"], other["id"])
            self.owner("sources/" + row["id"] + "/priority", {"priority": 1})
            self.restart()
            self.assertEqual(self.owner("sources")["sources"][0]["id"], row["id"])
            self.owner("sources/" + row["id"] + "/remove", {})
            self.owner("sources/" + other["id"] + "/remove", {})
        self.owner("accounts", {"provider_id": "fake", "label": "wrong"}, 400)
        self.owner("sources/library/remove", {}, 409)
        self.owner("sources/library/priority", {"priority": True}, 400)

    def test_local_audio_reaches_only_the_paired_device(self):
        audio = make_test_flac()
        (self.music / "our.flac").write_bytes(audio)
        track = dict(title="Generated", artist="Orpheus", catalog_id="my-id",
                     version="", duration_ms=500, isrc="USABC1234567", allow_download=True)
        (self.music / "index.json").write_text(json.dumps([{**track, "file": "our.flac"}]))
        self.restart()
        dev = self.pair()
        other = self.pair()
        code, body, _ = wsgi_call(self.public, "POST", "/v1/resolve", track, dev["device_token"])
        self.assertEqual(code, 200, body)
        self.assertNotIn(str(self.root), str(body))
        url = body["grant_url"]
        self.assertEqual(wsgi_call(self.public, "GET", url, auth=other["device_token"])[0], 403)
        status, content, headers = wsgi_call(self.public, "GET", url, auth=dev["device_token"])
        self.assertEqual(status, 200)
        self.assertGreater(len(content), 10000)
        self.assertEqual(content, audio)
        self.assertEqual(headers["content-type"], "audio/flac")
        # A grant for a path must not authorize a later replacement at that path.
        replacement = audio[:4] + b"\x00" + audio[5:42] + b"\x81\x00\x00\x01\x00" + audio[42:]
        (self.music / "our.flac").write_bytes(replacement)
        status, content, _ = wsgi_call(self.public, "GET", url, auth=dev["device_token"])
        self.assertIn(status, (403, 410))
        self.assertIsInstance(content, dict)
        self.owner("devices/" + dev["device_id"] + "/revoke", {})
        c_rev, b_rev, _ = wsgi_call(self.public, "GET", url, auth=dev["device_token"])
        self.assertEqual(c_rev, 403)
        self.assertEqual(b_rev["error"], "device_revoked")
