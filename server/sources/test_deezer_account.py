"""Unit tests for DeezerAccount (ARL auth, matching, BF_CBC_STRIPE decrypt, and range alignment)."""
from __future__ import annotations

import io
import json
import tempfile
import unittest
import urllib.parse
import warnings
from pathlib import Path

from deezer_account import (
    DeezerAccount,
    DeezerDecryptStream,
    STRIPE_SIZE,
    align_deezer_range,
    deezer_blowfish_key,
)


def _encrypt_deezer_payload(track_id: str, plaintext: bytes) -> bytes:
    with warnings.catch_warnings():
        warnings.simplefilter("ignore")
        try:
            from cryptography.hazmat.decrepit.ciphers.algorithms import Blowfish
        except ImportError:
            from cryptography.hazmat.primitives.ciphers.algorithms import Blowfish
        from cryptography.hazmat.primitives.ciphers import Cipher, modes

    key = deezer_blowfish_key(track_id)
    iv = b"\x00\x01\x02\x03\x04\x05\x06\x07"
    out = bytearray()
    for idx in range(0, len(plaintext), STRIPE_SIZE):
        stripe = plaintext[idx:idx + STRIPE_SIZE]
        block_index = idx // STRIPE_SIZE
        if len(stripe) == STRIPE_SIZE and block_index % 3 == 0:
            with warnings.catch_warnings():
                warnings.simplefilter("ignore")
                enc = Cipher(Blowfish(key), modes.CBC(iv)).encryptor()
                out.extend(enc.update(stripe) + enc.finalize())
        else:
            out.extend(stripe)
    return bytes(out)


class _Clock:
    def __init__(self, now=1700000000.0):
        self.now = now

    def __call__(self):
        return self.now

    def advance(self, seconds):
        self.now += seconds


class _FakeHttp:
    def __init__(self):
        self.user_id = 424242
        self.user_status = 200
        self.lossless = True
        self.hq = True
        self.track_id = 3135556
        self.track_url = "https://e-cdns-proxy-0.dzcdn.net/mobile/1/test-track"

    def __call__(self, method, url, headers=None, body=None, timeout=12.0):
        if "method=deezer.getUserData" in url:
            if self.user_status != 200:
                return self.user_status, b"{}"
            return 200, json.dumps({
                "results": {
                    "checkForm": "csrf123",
                    "OFFER_NAME": "Deezer Family",
                    "USER": {
                        "USER_ID": self.user_id,
                        "EMAIL": "owner@example.com",
                        "OPTIONS": {
                            "license_token": "lic_abc",
                            "web_lossless": self.lossless,
                            "web_hq": self.hq,
                            "expiration_timestamp": 1799485913,
                        },
                    },
                }
            }).encode("utf-8")
        if "/track/isrc:" in url or "/search/track" in url:
            track = {
                "id": self.track_id,
                "title": "Get Lucky",
                "isrc": "USQX91300108",
                "duration": 369,
                "artist": {"name": "Daft Punk"},
                "contributors": [{"name": "Daft Punk"}, {"name": "Pharrell Williams"}],
            }
            if "/track/isrc:" in url:
                return 200, json.dumps(track).encode("utf-8")
            return 200, json.dumps({"data": [track]}).encode("utf-8")
        if "method=song.getData" in url:
            return 200, json.dumps({"results": {"TRACK_TOKEN": "tok_xyz"}}).encode("utf-8")
        if "media.deezer.com/v1/get_url" in url:
            return 200, json.dumps({
                "data": [{
                    "media": [{
                        "sources": [{"url": self.track_url}],
                    }]
                }]
            }).encode("utf-8")
        return 404, b"{}"


class DeezerAccountTests(unittest.TestCase):
    VALID_ARL = "a" * 128

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.tmpdir = Path(tmp.name)
        self.clock = _Clock()
        self.http = _FakeHttp()
        self.account = DeezerAccount(
            "deezer_account", "Deezer", {}, self.tmpdir,
            http=self.http, clock=self.clock,
            probe_stream=lambda url, tid: (206, b"fLaC\x00\x00\x00\x22\x10\x00\x10\x00\x00\x00\x00\x00"),
        )

    def _connect(self):
        start, code = self.account.connect_start()
        self.assertEqual(code, 200)
        op_id = start["operation"]["op_id"]
        body, code = self.account.connect_complete(op_id, {"token": self.VALID_ARL})
        self.assertEqual(code, 200, body)
        return body

    def test_connect_check_resolve_and_expiry_behavior(self):
        self.assertEqual(self.account.status()["state"], "not_connected")
        self.assertTrue(self.account.status()["can_connect"])
        self._connect()
        st = self.account.status()
        self.assertEqual(st["state"], "connected")
        self.assertEqual(st["capabilities"], ["flac", "mp3-320"])
        self.assertEqual(st["subscription_plan"], "Deezer Family")
        self.assertEqual(st["subscription_expires_at"], "2027-01-09")
        self.assertTrue(st["subscription_is_rolling"])
        self.assertFalse(st["subscription_canceled"])
        self.assertNotIn(self.VALID_ARL, json.dumps(st))

        # Stays connected past local 30-day rolling window until Deezer actually rejects.
        old_exp = st["session_expires_at"]
        self.clock.advance(40 * 24 * 3600)
        self.assertEqual(self.account.status()["state"], "connected")
        outcome = self.account.resolve({"title": "Get Lucky", "artist": "Daft Punk", "duration_ms": 369000, "quality": "cd"})
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.fmt, "flac")
        self.assertEqual(outcome.bit_depth, 16)
        self.assertEqual(outcome.sample_rate, 44100)
        self.assertEqual(outcome.decrypt["scheme"], "deezer_bf_cbc_stripe")
        self.assertEqual(outcome.visibility, "public")

        check = self.account.check()
        self.assertTrue(check["ok"], check)
        self.assertTrue(check["file_check_ok"])
        self.assertGreater(self.account.status()["session_expires_at"], old_exp)

        # MP3 320 request returns mp3.
        mp3 = self.account.resolve({"title": "Get Lucky", "artist": "Daft Punk", "duration_ms": 369000, "quality": "aac320"})
        self.assertTrue(mp3.ok, mp3)
        self.assertEqual(mp3.fmt, "mp3")
        self.assertEqual(mp3.bitrate, 320000)

        # Real rejection clears session.
        self.http.user_id = 0
        dead = self.account.check()
        self.assertFalse(dead["ok"])
        self.assertEqual(dead["error_code"], "session_expired")
        self.assertEqual(self.account.status()["state"], "not_connected")

    def test_blowfish_stripe_decrypt_full_and_ranged(self):
        track_id = "3135556"
        plain = b"fLaC" + (b"0123456789ABCDEF" * 700) + b"TAIL_BYTES"
        enc = _encrypt_deezer_payload(track_id, plain)
        self.assertNotEqual(enc[:2048], plain[:2048])

        # Full stream decrypt read in small chunks.
        stream = DeezerDecryptStream(io.BytesIO(enc), track_id)
        chunks = []
        while True:
            c = stream.read(1500)
            if not c:
                break
            self.assertLessEqual(len(c), 1500)
            chunks.append(c)
        self.assertEqual(b"".join(chunks), plain)

        # Range alignment + trimmed decrypt in middle of an encrypted stripe (block 3).
        req_start = STRIPE_SIZE * 3 + 123
        req_end = STRIPE_SIZE * 4 + 50
        up_range, trim, _, _ = align_deezer_range(f"bytes={req_start}-{req_end}")
        aligned_start = STRIPE_SIZE * 3
        self.assertEqual(up_range, f"bytes={aligned_start}-{req_end}")
        self.assertEqual(trim, 123)
        ranged_stream = DeezerDecryptStream(
            io.BytesIO(enc[aligned_start:req_end + 1]),
            track_id,
            start_byte=aligned_start,
            trim_prefix=trim,
        )
        got = ranged_stream.read(10000)
        self.assertEqual(got, plain[req_start:req_end + 1])

    def test_matching_parity_plus_suffix_and_oembed_recovery(self):
        self._connect()
        orig_http = self.http
        calls = []

        def custom_http(method, url, headers=None, body=None, timeout=0):
            calls.append(url)
            if "youtube.com/oembed" in url:
                return 200, json.dumps({"title": "Skrillex & Damian Marley - Make It Bun Dem [OFFICIAL VIDEO]"}).encode("utf-8")
            if "api.deezer.com/search/track" in url:
                q = urllib.parse.parse_qs(urllib.parse.urlsplit(url).query).get("q", [""])[0]
                if "aiobahn" in q.lower() and "+81" not in q:
                    return 200, json.dumps({"data": [{
                        "id": 901, "title": "DEMON'S SHOT (feat. DEMONDICE)", "duration": 255,
                        "artist": {"name": "Aiobahn"}, "contributors": [{"name": "DEMONDICE"}],
                    }]}).encode("utf-8")
                if q.lower().startswith("make it bun dem ") and "remix" not in q.lower():
                    return 200, json.dumps({"data": [{
                        "id": 902, "title": "Make It Bun Dem", "duration": 214,
                        "artist": {"name": "Skrillex"}, "contributors": [{"name": "Damian Marley"}],
                    }]}).encode("utf-8")
                return 200, json.dumps({"data": []}).encode("utf-8")
            return orig_http(method, url, headers=headers, body=body, timeout=timeout)

        self.account._http = custom_http
        # +81 suffix stripped in fallback search and artist comparison.
        shot = self.account.resolve({
            "title": "DEMON'S SHOT (feat. DEMONDICE)",
            "artist": "Aiobahn +81",
            "duration_ms": 255000,
            "quality": "cd",
        })
        self.assertTrue(shot.ok, shot)
        self.assertEqual(shot.track_key, "901")

        # Content-ID corrupted YTM title recovered via YouTube oEmbed.
        bun = self.account.resolve({
            "catalog_id": "ytmusic:track:BGpzGu9Yp6Y",
            "title": "Make It Bun Dem (Electro Body trance remix by Sthilmann)",
            "artist": "Skrillex, Damian Marley",
            "duration_ms": 214000,
            "quality": "cd",
        })
        self.assertTrue(bun.ok, bun)
        self.assertEqual(bun.track_key, "902")
        self.assertTrue(any("youtube.com/oembed" in u for u in calls))


if __name__ == "__main__":
    unittest.main()
