"""Tests for server/sources 0.3.0: ECDSA P-256, auto-install, ACL, Range/ETag, multi-layer limits, owner API."""
from __future__ import annotations

import base64
import hashlib
import io
import json
import shutil
import tempfile
import threading
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from accounts import Accounts
from adapters import LibraryAdapter, TestSourceAdapter, UnconnectedPlaceholderAdapter, _SyntheticTrack, make_test_flac
from app import VERSION, _GrantStream, _extract_client_ip, build_waitress_options, create_app, restricted
from auth import AuthStore, build_install_sign_payload
from ecdsa_p256 import (
    EcdsaFormatError,
    G,
    N,
    P,
    _encode_der_tlv,
    _encode_positive_der_int,
    encode_der_signature,
    encode_spki_pem,
    generate_keypair,
    parse_der_signature,
    parse_spki_pem,
    public_key_fingerprint,
    scalar_mult,
    sign_p256_sha256,
    verify_p256_sha256,
)
from test_sources import OWNER_TOKEN, Clock

FLAC_MEDIA = make_test_flac()
FLAC_SHA256 = hashlib.sha256(FLAC_MEDIA).hexdigest()


def call_wsgi(
    app,
    method: str,
    path: str,
    body=None,
    auth: str | None = None,
    headers: dict | None = None,
    remote_addr: str = "127.0.0.1",
):
    raw = b"" if body is None else (body if isinstance(body, bytes) else json.dumps(body).encode("utf-8"))
    env = {
        "REQUEST_METHOD": method,
        "PATH_INFO": path,
        "SERVER_NAME": "127.0.0.1",
        "SERVER_PORT": "19189",
        "SERVER_PROTOCOL": "HTTP/1.1",
        "REMOTE_ADDR": remote_addr,
        "wsgi.version": (1, 0),
        "wsgi.url_scheme": "http",
        "wsgi.input": io.BytesIO(raw),
        "wsgi.errors": io.StringIO(),
        "wsgi.multithread": True,
        "wsgi.multiprocess": False,
        "wsgi.run_once": False,
        "CONTENT_LENGTH": str(len(raw)),
    }
    if body is not None:
        env["CONTENT_TYPE"] = "application/json"
    if auth is not None:
        env["HTTP_AUTHORIZATION"] = auth
    for k, v in (headers or {}).items():
        env["HTTP_" + k.upper().replace("-", "_")] = v

    captured = {}

    def start_response(status, response_headers):
        captured["status"] = status
        captured["headers"] = response_headers

    chunks = app(env, start_response)
    data = b"".join(chunks)
    if hasattr(chunks, "close"):
        chunks.close()
    hdrs = {k.lower(): v for k, v in captured["headers"]}
    ctype = hdrs.get("content-type", "")
    parsed = json.loads(data.decode("utf-8")) if ("application/json" in ctype and data) else data
    return int(captured["status"].split()[0]), parsed, hdrs


class EcdsaP256VerifierTests(unittest.TestCase):
    def test_valid_and_tampered_signatures(self):
        priv, pem = generate_keypair()
        msg = build_install_sign_payload("register", "chg_abc12345", "nonce_xyz", "install-001", "0.5.12")
        sig = sign_p256_sha256(priv, msg)

        self.assertTrue(verify_p256_sha256(pem, msg, sig))
        # Tampered message
        self.assertFalse(verify_p256_sha256(pem, msg + b" ", sig))
        # Tampered signature byte
        raw_sig = bytearray(base64.b64decode(sig))
        raw_sig[-1] ^= 0x01
        self.assertFalse(verify_p256_sha256(pem, msg, base64.b64encode(bytes(raw_sig)).decode()))
        # Wrong public key
        _, other_pem = generate_keypair()
        self.assertFalse(verify_p256_sha256(other_pem, msg, sig))

        # Verify compatibility with real OpenSSL/Node.js prime256v1 SPKI PEM + SHA256withECDSA DER
        import subprocess
        js = (
            "const c = require('crypto');"
            "const { publicKey, privateKey } = c.generateKeyPairSync('ec', { namedCurve: 'prime256v1' });"
            "const msg = 'orpheus-install-v1\\nregister\\nchg_ossl\\nnonce_ossl\\ninst_ossl\\n0.5.12';"
            "const sig = c.sign('sha256', Buffer.from(msg, 'utf8'), privateKey).toString('base64');"
            "console.log(JSON.stringify({ pem: publicKey.export({ type: 'spki', format: 'pem' }), msg, sig }));"
        )
        out = subprocess.check_output(["node", "-e", js], text=True)
        vec = json.loads(out)
        self.assertTrue(verify_p256_sha256(vec["pem"], vec["msg"].encode("utf-8"), vec["sig"]))
        self.assertFalse(verify_p256_sha256(vec["pem"], (vec["msg"] + "x").encode("utf-8"), vec["sig"]))

    def test_compressed_spki_key_and_canonical_fingerprint(self):
        priv, uncompressed_pem = generate_keypair()
        pt = parse_spki_pem(uncompressed_pem)
        x, y = pt
        prefix = b"\x03" if (y & 1) else b"\x02"
        alg = _encode_der_tlv(
            0x30,
            _encode_der_tlv(0x06, bytes.fromhex("2a8648ce3d0201"))
            + _encode_der_tlv(0x06, bytes.fromhex("2a8648ce3d030107")),
        )
        compressed_der = _encode_der_tlv(0x30, alg + _encode_der_tlv(0x03, b"\x00" + prefix + x.to_bytes(32, "big")))
        compressed_pem = (
            "-----BEGIN PUBLIC KEY-----\n"
            + base64.b64encode(compressed_der).decode("ascii")
            + "\n-----END PUBLIC KEY-----"
        )
        parsed_pt = parse_spki_pem(compressed_pem)
        self.assertEqual(parsed_pt, pt)
        self.assertEqual(public_key_fingerprint(parsed_pt), public_key_fingerprint(pt))
        msg = b"compressed-point-test"
        sig = sign_p256_sha256(priv, msg)
        self.assertTrue(verify_p256_sha256(compressed_pem, msg, sig))

    def test_rejects_off_curve_point_and_wrong_curve_oid(self):
        # Off-curve point: G with y incremented by 1
        bad_point = b"\x04" + G[0].to_bytes(32, "big") + ((G[1] + 1) % P).to_bytes(32, "big")
        alg_p256 = _encode_der_tlv(
            0x30,
            _encode_der_tlv(0x06, bytes.fromhex("2a8648ce3d0201"))
            + _encode_der_tlv(0x06, bytes.fromhex("2a8648ce3d030107")),
        )
        bad_der = _encode_der_tlv(0x30, alg_p256 + _encode_der_tlv(0x03, b"\x00" + bad_point))
        bad_pem = "-----BEGIN PUBLIC KEY-----\n" + base64.b64encode(bad_der).decode() + "\n-----END PUBLIC KEY-----"
        with self.assertRaises(EcdsaFormatError):
            parse_spki_pem(bad_pem)

        # Wrong curve OID: secp256k1 (1.3.132.0.10 -> 2b 81 04 00 0a)
        alg_k1 = _encode_der_tlv(
            0x30,
            _encode_der_tlv(0x06, bytes.fromhex("2a8648ce3d0201"))
            + _encode_der_tlv(0x06, bytes.fromhex("2b8104000a")),
        )
        good_point = b"\x04" + G[0].to_bytes(32, "big") + G[1].to_bytes(32, "big")
        k1_der = _encode_der_tlv(0x30, alg_k1 + _encode_der_tlv(0x03, b"\x00" + good_point))
        k1_pem = "-----BEGIN PUBLIC KEY-----\n" + base64.b64encode(k1_der).decode() + "\n-----END PUBLIC KEY-----"
        with self.assertRaises(EcdsaFormatError):
            parse_spki_pem(k1_pem)

    def test_rejects_zero_out_of_range_and_malformed_der_signatures(self):
        # r = 0, s = 1
        der_r0 = _encode_der_tlv(0x30, _encode_positive_der_int(0) + _encode_positive_der_int(1))
        with self.assertRaises(EcdsaFormatError):
            parse_der_signature(der_r0)

        # r = 1, s = N (out of range)
        der_sn = _encode_der_tlv(0x30, _encode_positive_der_int(1) + _encode_positive_der_int(N))
        with self.assertRaises(EcdsaFormatError):
            parse_der_signature(der_sn)

        # Negative INTEGER (high bit set without leading 0x00)
        der_neg = _encode_der_tlv(0x30, _encode_der_tlv(0x02, b"\x80") + _encode_positive_der_int(1))
        with self.assertRaises(EcdsaFormatError):
            parse_der_signature(der_neg)

        # Non-minimal leading zero in INTEGER
        der_pad = _encode_der_tlv(0x30, _encode_der_tlv(0x02, b"\x00\x01") + _encode_positive_der_int(1))
        with self.assertRaises(EcdsaFormatError):
            parse_der_signature(der_pad)

        # Trailing garbage byte after SEQUENCE
        valid_der = encode_der_signature(123, 456)
        with self.assertRaises(EcdsaFormatError):
            parse_der_signature(valid_der + b"\x00")

        # Indefinite length SEQUENCE
        with self.assertRaises(EcdsaFormatError):
            parse_der_signature(b"\x30\x80\x02\x01\x01\x02\x01\x01\x00\x00")

        # verify_p256_sha256 safely returns False for garbage
        _, pem = generate_keypair()
        self.assertFalse(verify_p256_sha256(pem, b"msg", base64.b64encode(der_r0).decode()))
        self.assertFalse(verify_p256_sha256(pem, b"msg", "!!!not-base64!!!"))


class AutoInstallAndAclBase(unittest.TestCase):
    def setUp(self):
        self.clock = Clock()
        self.tmpdir = Path(tempfile.mkdtemp(prefix="orpheus_auto_install_")).resolve()
        self.lib_dir = self.tmpdir / "library"
        self.lib_dir.mkdir(parents=True, exist_ok=True)
        (self.lib_dir / "public.flac").write_bytes(FLAC_MEDIA)
        (self.lib_dir / "private.flac").write_bytes(FLAC_MEDIA)
        (self.lib_dir / "nodl.flac").write_bytes(FLAC_MEDIA)

        self.manifest_entries = [
            {
                "file": "public.flac",
                "catalog_id": "cat:pub-1",
                "isrc": "USPUB0000001",
                "title": "Public Signal",
                "artist": "Open Artist",
                "version": "",
                "duration_ms": 500,
                "allow_download": True,
                "visibility": "public",
                "sha256": FLAC_SHA256,
            },
            {
                "file": "private.flac",
                "catalog_id": "cat:priv-1",
                "isrc": "USPRV0000001",
                "title": "Owner Private Vault",
                "artist": "Owner Artist",
                "version": "",
                "duration_ms": 500,
                "allow_download": True,
                # visibility omitted -> MUST default to "private"
                "sha256": FLAC_SHA256,
            },
            {
                "file": "nodl.flac",
                "catalog_id": "cat:pub-nodl",
                "isrc": "USPUB0000002",
                "title": "Public Stream Only",
                "artist": "Open Artist",
                "version": "",
                "duration_ms": 500,
                "allow_download": False,
                "visibility": "public",
                "sha256": FLAC_SHA256,
            },
        ]
        (self.lib_dir / "index.json").write_text(json.dumps(self.manifest_entries), encoding="utf-8")

        self.state_path = self.tmpdir / "devices.json"
        self.owner_hash = hashlib.sha256(OWNER_TOKEN.encode("utf-8")).hexdigest()
        self.store = AuthStore(owner_token_hash=self.owner_hash, state_path=self.state_path, clock=self.clock)
        self.lib_adapter = LibraryAdapter(
            "library", "Фонотека сервера", self.lib_dir, state_path=self.tmpdir / "lib_state.json", clock=self.clock
        )
        self.test_adapter = TestSourceAdapter(clock=self.clock)
        self.unconnected = UnconnectedPlaceholderAdapter("qobuz_account", "Qobuz", "lossless")
        self.app = create_app(
            auth_store=self.store,
            adapters=[self.lib_adapter, self.test_adapter, self.unconnected],
            clock=self.clock,
        )

    def tearDown(self):
        shutil.rmtree(self.tmpdir, ignore_errors=True)

    def owner_auth(self) -> str:
        return "Bearer " + OWNER_TOKEN

    def pair_device(self, label: str = "Owner Phone") -> tuple[str, str]:
        c1, p, _ = call_wsgi(self.app, "POST", "/owner/devices/pair", {"label": label}, auth=self.owner_auth())
        self.assertEqual(c1, 200, p)
        c2, claimed, _ = call_wsgi(self.app, "POST", "/v1/pair/claim", {"pair_code": p["pair_code"], "device_name": label})
        self.assertEqual(c2, 200, claimed)
        return claimed["device_id"], claimed["device_token"]

    def register_auto(
        self,
        installation_id: str,
        priv: int | None = None,
        pem: str | None = None,
        label: str = "Android Auto",
        app_version: str = "0.5.12",
        remote_addr: str = "203.0.113.10",
        headers: dict | None = None,
        app=None,
    ):
        target = app or self.app
        if priv is None or pem is None:
            priv, pem = generate_keypair()
        c_ch, ch, _ = call_wsgi(target, "POST", "/v1/install/challenge", remote_addr=remote_addr, headers=headers)
        self.assertEqual(c_ch, 200, ch)
        payload = build_install_sign_payload("register", ch["challenge_id"], ch["nonce"], installation_id, app_version)
        sig = sign_p256_sha256(priv, payload)
        c_reg, reg, _ = call_wsgi(
            target,
            "POST",
            "/v1/install/register",
            {
                "installation_id": installation_id,
                "public_key_pem": pem,
                "challenge_id": ch["challenge_id"],
                "signature": sig,
                "label": label,
                "app_version": app_version,
            },
            remote_addr=remote_addr,
            headers=headers,
        )
        return c_reg, reg, priv, pem, ch


class AutoInstallFlowTests(AutoInstallAndAclBase):
    def test_register_replay_key_mismatch_refresh_and_revocation(self):
        inst_id = "install-device-001"
        c_reg, reg, priv, pem, ch = self.register_auto(inst_id)
        self.assertEqual(c_reg, 200, reg)
        self.assertEqual(reg["auth_mode"], "auto")
        self.assertEqual(reg["trust_scope"], "public")
        self.assertEqual(reg["expires_in"], 3600)
        dev_id = reg["device_id"]
        tok1 = reg["access_token"]

        # Single-use challenge replay MUST fail
        payload_replay = build_install_sign_payload("register", ch["challenge_id"], ch["nonce"], inst_id, "0.5.12")
        c_rep, b_rep, _ = call_wsgi(
            self.app,
            "POST",
            "/v1/install/register",
            {
                "installation_id": inst_id,
                "public_key_pem": pem,
                "challenge_id": ch["challenge_id"],
                "signature": sign_p256_sha256(priv, payload_replay),
                "app_version": "0.5.12",
            },
        )
        self.assertEqual(c_rep, 401)
        self.assertEqual(b_rep["error"], "invalid_challenge")

        # Key mismatch for same installation_id -> 409 key_mismatch
        other_priv, other_pem = generate_keypair()
        c_km, b_km, _, _, _ = self.register_auto(inst_id, priv=other_priv, pem=other_pem)
        self.assertEqual(c_km, 409)
        self.assertEqual(b_km["error"], "key_mismatch")

        # Token expires -> 401 session_expired, then refresh succeeds & rotates token
        self.clock.advance(3605)
        c_exp, b_exp, _ = call_wsgi(self.app, "GET", "/v1/status", auth="Bearer " + tok1)
        self.assertEqual(c_exp, 401)
        self.assertEqual(b_exp["error"], "session_expired")

        # Owner devices view reports status="expired" before refresh
        _, devs_exp, _ = call_wsgi(self.app, "GET", "/owner/devices", auth=self.owner_auth())
        d_row = next(d for d in devs_exp["devices"] if d["device_id"] == dev_id)
        self.assertEqual(d_row["status"], "expired")
        self.assertEqual(d_row["auth_mode"], "auto")
        self.assertEqual(d_row["trust_scope"], "public")

        c_ch2, ch2, _ = call_wsgi(self.app, "POST", "/v1/install/challenge")
        self.assertEqual(c_ch2, 200)
        ref_payload = build_install_sign_payload("refresh", ch2["challenge_id"], ch2["nonce"], inst_id, "0.5.12")
        c_ref, ref, _ = call_wsgi(
            self.app,
            "POST",
            "/v1/install/refresh",
            {
                "installation_id": inst_id,
                "challenge_id": ch2["challenge_id"],
                "signature": sign_p256_sha256(priv, ref_payload),
                "app_version": "0.5.12",
            },
        )
        self.assertEqual(c_ref, 200, ref)
        self.assertEqual(ref["device_id"], dev_id)
        tok2 = ref["access_token"]
        self.assertNotEqual(tok1, tok2)

        # Old token rejected, new token works
        self.assertEqual(call_wsgi(self.app, "GET", "/v1/status", auth="Bearer " + tok1)[0], 401)
        self.assertEqual(call_wsgi(self.app, "GET", "/v1/status", auth="Bearer " + tok2)[0], 200)

        # Issue a grant before revocation
        c_res, res, _ = call_wsgi(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "cat:pub-1", "isrc": "USPUB0000001", "durationMs": 500, "quality": "hi-res"},
            auth="Bearer " + tok2,
        )
        self.assertEqual(c_res, 200, res)
        grant_url = res["grant_url"]

        # Revoke device -> 403 device_revoked on resolve, grant, status, refresh, AND re-register (by id OR key!)
        c_rv, rv, _ = call_wsgi(self.app, "POST", f"/owner/devices/{dev_id}/revoke", {}, auth=self.owner_auth())
        self.assertEqual(c_rv, 200)
        self.assertEqual(rv["device"]["status"], "revoked")

        for method, path, body in [
            ("GET", "/v1/status", None),
            ("POST", "/v1/resolve", {"catalogId": "cat:pub-1", "isrc": "USPUB0000001", "durationMs": 500, "quality": "hi-res"}),
            ("GET", grant_url, None),
        ]:
            code, b, _ = call_wsgi(self.app, method, path, body, auth="Bearer " + tok2)
            self.assertEqual(code, 403, (path, b))
            self.assertEqual(b["error"], "device_revoked")

        # Refresh after revoke -> 403 device_revoked
        _, ch3, _ = call_wsgi(self.app, "POST", "/v1/install/challenge")
        ref3 = build_install_sign_payload("refresh", ch3["challenge_id"], ch3["nonce"], inst_id, "0.5.12")
        c_ref3, b_ref3, _ = call_wsgi(
            self.app,
            "POST",
            "/v1/install/refresh",
            {
                "installation_id": inst_id,
                "challenge_id": ch3["challenge_id"],
                "signature": sign_p256_sha256(priv, ref3),
                "app_version": "0.5.12",
            },
        )
        self.assertEqual(c_ref3, 403)
        self.assertEqual(b_ref3["error"], "device_revoked")

        # Re-register with same installation_id -> 403 device_revoked
        c_rr1, b_rr1, _, _, _ = self.register_auto(inst_id, priv=priv, pem=pem)
        self.assertEqual(c_rr1, 403)
        self.assertEqual(b_rr1["error"], "device_revoked")

        # Re-register with NEW installation_id but SAME revoked public key -> 403 device_revoked
        c_rr2, b_rr2, _, _, _ = self.register_auto("install-new-id-999", priv=priv, pem=pem)
        self.assertEqual(c_rr2, 403)
        self.assertEqual(b_rr2["error"], "device_revoked")

        # Revocation persists across AuthStore reload
        reloaded = AuthStore(owner_token_hash=self.owner_hash, state_path=self.state_path, clock=self.clock)
        reloaded_app = create_app(reloaded, adapters=[self.lib_adapter], clock=self.clock)
        c_rr3, b_rr3, _, _, _ = self.register_auto("install-after-restart", priv=priv, pem=pem, app=reloaded_app)
        self.assertEqual(c_rr3, 403)
        self.assertEqual(b_rr3["error"], "device_revoked")

    def test_parallel_idempotent_registration_creates_zero_duplicates(self):
        priv, pem = generate_keypair()
        inst_id = "install-parallel-001"

        def do_reg():
            return self.register_auto(inst_id, priv=priv, pem=pem, label="Pixel Parallel")

        with ThreadPoolExecutor(max_workers=6) as pool:
            results = [f.result(10) for f in [pool.submit(do_reg) for _ in range(6)]]

        dev_ids = set()
        for code, reg, _, _, _ in results:
            self.assertEqual(code, 200, reg)
            dev_ids.add(reg["device_id"])
        self.assertEqual(len(dev_ids), 1, "Concurrent idempotent registrations must yield one device_id")
        self.assertEqual(len(self.store.list_devices()), 1)

    def test_owner_auto_register_disable_preserves_paired_devices(self):
        _, paired_tok = self.pair_device("Legacy Paired")

        c_set, b_set, _ = call_wsgi(
            self.app, "POST", "/owner/settings", {"auto_register_enabled": False}, auth=self.owner_auth()
        )
        self.assertEqual(c_set, 200)
        self.assertEqual(b_set["auto_register_enabled"], False)

        # Challenge & register blocked with 503 auto_register_disabled
        c_ch, b_ch, _ = call_wsgi(self.app, "POST", "/v1/install/challenge")
        self.assertEqual(c_ch, 503)
        self.assertEqual(b_ch["error"], "auto_register_disabled")

        priv, pem = generate_keypair()
        c_reg, b_reg, _ = call_wsgi(
            self.app,
            "POST",
            "/v1/install/register",
            {
                "installation_id": "install-blocked-01",
                "public_key_pem": pem,
                "challenge_id": "chg_fake_123456",
                "signature": sign_p256_sha256(priv, b"dummy"),
            },
        )
        self.assertEqual(c_reg, 503)
        self.assertEqual(b_reg["error"], "auto_register_disabled")

        # Paired device continues working untouched
        self.assertEqual(call_wsgi(self.app, "GET", "/v1/status", auth="Bearer " + paired_tok)[0], 200)

        # Persists across reload
        reloaded = AuthStore(owner_token_hash=self.owner_hash, state_path=self.state_path, clock=self.clock)
        self.assertFalse(reloaded.auto_register_enabled)
        self.assertEqual(reloaded.active_device_count(), 1)

    def test_challenge_ttl_and_bounded_cap(self):
        self.store.MAX_PENDING_CHALLENGES = 4
        ids = []
        for _ in range(6):
            c, body, _ = call_wsgi(self.app, "POST", "/v1/install/challenge")
            self.assertEqual(c, 200)
            ids.append((body["challenge_id"], body["nonce"]))
        # First 2 challenges must have been evicted by cap=4
        priv, pem = generate_keypair()
        old_id, old_nonce = ids[0]
        sig = sign_p256_sha256(priv, build_install_sign_payload("register", old_id, old_nonce, "install-cap-01", ""))
        c_ev, b_ev, _ = call_wsgi(
            self.app,
            "POST",
            "/v1/install/register",
            {"installation_id": "install-cap-01", "public_key_pem": pem, "challenge_id": old_id, "signature": sig},
        )
        self.assertEqual(c_ev, 401)
        self.assertEqual(b_ev["error"], "invalid_challenge")

        # Advance past TTL -> newest challenge expires too
        self.clock.advance(125)
        new_id, new_nonce = ids[-1]
        sig2 = sign_p256_sha256(priv, build_install_sign_payload("register", new_id, new_nonce, "install-cap-01", ""))
        c_exp, b_exp, _ = call_wsgi(
            self.app,
            "POST",
            "/v1/install/register",
            {"installation_id": "install-cap-01", "public_key_pem": pem, "challenge_id": new_id, "signature": sig2},
        )
        self.assertEqual(c_exp, 401)
        self.assertEqual(b_exp["error"], "invalid_challenge")


class PublicPrivateCatalogAclTests(AutoInstallAndAclBase):
    def test_public_vs_private_acl_on_resolve_and_grant(self):
        _, paired_tok = self.pair_device("Owner Paired")
        c_auto, auto_reg, _, _, _ = self.register_auto("install-acl-001")
        self.assertEqual(c_auto, 200)
        auto_tok = auto_reg["access_token"]

        # 1) Public device resolving PRIVATE entry (default visibility) -> 404 not_found (zero existence/metadata oracle!)
        # Even with wrong duration/version, must NOT leak version_mismatch or confirm private catalog existence!
        c_priv, b_priv, _ = call_wsgi(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "cat:priv-1", "isrc": "USPRV0000001", "version": "Wrong", "durationMs": 99999, "quality": "hi-res"},
            auth="Bearer " + auto_tok,
        )
        self.assertEqual(c_priv, 404, b_priv)
        self.assertEqual(b_priv["error"], "not_found")
        self.assertNotIn("grant_id", b_priv)
        self.assertNotIn("duration_ms", b_priv)

        # 2) Public device resolving public entry with allow_download=False -> 403 download_forbidden
        c_nodl, b_nodl, _ = call_wsgi(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "cat:pub-nodl", "isrc": "USPUB0000002", "durationMs": 500, "quality": "hi-res"},
            auth="Bearer " + auto_tok,
        )
        self.assertEqual(c_nodl, 403)
        self.assertEqual(b_nodl["error"], "download_forbidden")

        # 3) Public device resolving public entry with allow_download=True -> 200 + FLAC download succeeds
        c_pub, b_pub, _ = call_wsgi(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "cat:pub-1", "isrc": "USPUB0000001", "durationMs": 500, "quality": "hi-res"},
            auth="Bearer " + auto_tok,
        )
        self.assertEqual(c_pub, 200, b_pub)
        c_dl, data, hdrs = call_wsgi(self.app, "GET", b_pub["grant_url"], auth="Bearer " + auto_tok)
        self.assertEqual(c_dl, 200)
        self.assertEqual(data, FLAC_MEDIA)
        self.assertEqual(hdrs["etag"], f'"{FLAC_SHA256}"')

        # 4) Flipping visibility from public -> private AFTER grant issuance blocks /v1/grants/<id> immediately!
        mutated = [dict(e) for e in self.manifest_entries]
        mutated[0]["visibility"] = "private"
        (self.lib_dir / "index.json").write_text(json.dumps(mutated), encoding="utf-8")
        c_after_flip, b_after_flip, _ = call_wsgi(self.app, "GET", b_pub["grant_url"], auth="Bearer " + auto_tok)
        self.assertEqual(c_after_flip, 403, b_after_flip)
        self.assertEqual(b_after_flip["error"], "download_forbidden")

        # 5) Owner paired device (trust_scope="owner_granted") CAN resolve & download private entries
        c_own, b_own, _ = call_wsgi(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "cat:priv-1", "isrc": "USPRV0000001", "durationMs": 500, "quality": "hi-res"},
            auth="Bearer " + paired_tok,
        )
        self.assertEqual(c_own, 200, b_own)
        c_own_dl, own_bytes, _ = call_wsgi(self.app, "GET", b_own["grant_url"], auth="Bearer " + paired_tok)
        self.assertEqual(c_own_dl, 200)
        self.assertEqual(own_bytes, FLAC_MEDIA)

        # Public device trying to fetch owner's private grant directly -> 403 download_forbidden
        c_steal, b_steal, _ = call_wsgi(self.app, "GET", b_own["grant_url"], auth="Bearer " + auto_tok)
        self.assertEqual(c_steal, 403)
        self.assertEqual(b_steal["error"], "download_forbidden")


class RangeEtagIfRangeTests(AutoInstallAndAclBase):
    def test_default_playlist_ranges_do_not_spend_download_quotas(self):
        _, reg, _, _, _ = self.register_auto("install-playlist-001")
        auth = "Bearer " + reg["access_token"]
        query = {"catalogId": "cat:pub-1", "isrc": "USPUB0000001", "durationMs": 500, "quality": "hi-res"}
        # Same device, source, IP and frozen clock. The old limit failed on
        # track 8, part 2. Cross the old global 600 requests/min as well.
        for i in range(151):
            code, res, _ = call_wsgi(self.app, "POST", "/v1/resolve", query, auth=auth)
            self.assertEqual(code, 200, (i, res))
            for j in range(3):
                start, stop = j * len(FLAC_MEDIA) // 3, (j + 1) * len(FLAC_MEDIA) // 3
                code, part, _ = call_wsgi(self.app, "GET", res["grant_url"], auth=auth,
                                          headers={"Range": f"bytes={start}-{stop - 1}"})
                self.assertEqual(code, 206, (i + 1, j + 1, code))
                self.assertEqual(part, FLAC_MEDIA[start:stop])
        # Exercise the old hourly limits without actually transferring gigabytes.
        self.assertEqual(self.store.check_and_record_volume("phone", "203.0.113.1", "library", 10 * 1024**3),
                         (0, None))
        self.assertEqual(self.store.active_requests_for_test(), 0)

    def test_range_etag_if_range_416_and_resume_cap(self):
        c_auto, auto_reg, _, _, _ = self.register_auto("install-range-001")
        self.assertEqual(c_auto, 200)
        tok = auto_reg["access_token"]

        c_res, res, _ = call_wsgi(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "cat:pub-1", "isrc": "USPUB0000001", "durationMs": 500, "quality": "hi-res"},
            auth="Bearer " + tok,
        )
        self.assertEqual(c_res, 200)
        grant_url = res["grant_url"]
        total = len(FLAC_MEDIA)
        expected_etag = f'"{FLAC_SHA256}"'

        # Chunk 1: bytes=0-4095
        c1, p1, h1 = call_wsgi(self.app, "GET", grant_url, auth="Bearer " + tok, headers={"Range": "bytes=0-4095"})
        self.assertEqual(c1, 206)
        self.assertEqual(h1["etag"], expected_etag)
        self.assertEqual(h1["accept-ranges"], "bytes")
        self.assertEqual(h1["content-type"], "audio/flac")
        self.assertEqual(h1["content-range"], f"bytes 0-4095/{total}")
        self.assertEqual(h1["content-length"], "4096")
        self.assertEqual(p1, FLAC_MEDIA[:4096])

        # Chunk 2 with matching If-Range: bytes=4096-
        c2, p2, h2 = call_wsgi(
            self.app,
            "GET",
            grant_url,
            auth="Bearer " + tok,
            headers={"Range": "bytes=4096-", "If-Range": expected_etag},
        )
        self.assertEqual(c2, 206)
        self.assertEqual(h2["content-range"], f"bytes 4096-{total - 1}/{total}")
        self.assertEqual(p1 + p2, FLAC_MEDIA)

        # If-Range mismatch -> returns full 200 OK
        c_mis, p_mis, h_mis = call_wsgi(
            self.app,
            "GET",
            grant_url,
            auth="Bearer " + tok,
            headers={"Range": "bytes=0-100", "If-Range": '"0000000000000000"'},
        )
        self.assertEqual(c_mis, 200)
        self.assertEqual(p_mis, FLAC_MEDIA)
        self.assertEqual(h_mis["etag"], expected_etag)

        # Unsatisfiable range -> 416 Range Not Satisfiable
        c_416, _, h_416 = call_wsgi(
            self.app, "GET", grant_url, auth="Bearer " + tok, headers={"Range": f"bytes={total + 10}-"}
        )
        self.assertEqual(c_416, 416)
        self.assertEqual(h_416["content-range"], f"bytes */{total}")

        # Exhaust remaining grant range_requests (already used 4 of 16)
        for _ in range(12):
            c_ok, _, _ = call_wsgi(self.app, "GET", grant_url, auth="Bearer " + tok, headers={"Range": "bytes=0-15"})
            self.assertEqual(c_ok, 206)
        # 17th request -> grant deleted / exhausted (404 or 410)
        c_done, _, _ = call_wsgi(self.app, "GET", grant_url, auth="Bearer " + tok, headers={"Range": "bytes=0-15"})
        self.assertIn(c_done, (404, 410))


class MultiLayerLimitsAndOwnerApiTests(AutoInstallAndAclBase):
    def test_proxy_header_trust_and_ip_source_global_volume_limits(self):
        self.store.download_quotas_enabled = True
        # Default trust_proxy_header=False ignores spoofed X-Forwarded-For
        self.store.CHALLENGE_RATE_LIMIT_PER_IP = 2
        for i in range(2):
            c, _, _ = call_wsgi(
                self.app,
                "POST",
                "/v1/install/challenge",
                remote_addr="198.51.100.5",
                headers={"X-Forwarded-For": f"10.0.0.{i + 1}"},
            )
            self.assertEqual(c, 200)
        c_lim, b_lim, h_lim = call_wsgi(
            self.app,
            "POST",
            "/v1/install/challenge",
            remote_addr="198.51.100.5",
            headers={"X-Forwarded-For": "10.0.0.99"},
        )
        self.assertEqual(c_lim, 429)
        self.assertEqual(b_lim["error"], "rate_limited")
        self.assertGreater(int(h_lim["retry-after"]), 0)

        # With trust_proxy_header=True, distinct X-Forwarded-For IPs get independent buckets
        trusted_app = create_app(
            self.store,
            adapters=[self.lib_adapter],
            clock=self.clock,
            trust_proxy_header=True,
        )
        c_tr, _, _ = call_wsgi(
            trusted_app,
            "POST",
            "/v1/install/challenge",
            remote_addr="127.0.0.1",
            headers={"X-Forwarded-For": "203.0.113.77"},
        )
        self.assertEqual(c_tr, 200)

        # Volume limit on /v1/grants/<id>
        self.store.CHALLENGE_RATE_LIMIT_PER_IP = 60
        _, reg, _, _, _ = self.register_auto("install-vol-001", remote_addr="203.0.113.88")
        tok = reg["access_token"]
        self.store.VOLUME_LIMIT_PER_DEVICE_BYTES = len(FLAC_MEDIA) + 100
        _, res, _ = call_wsgi(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "cat:pub-1", "isrc": "USPUB0000001", "durationMs": 500, "quality": "hi-res"},
            auth="Bearer " + tok,
            remote_addr="203.0.113.88",
        )
        c_g1, _, _ = call_wsgi(self.app, "GET", res["grant_url"], auth="Bearer " + tok, remote_addr="203.0.113.88")
        self.assertEqual(c_g1, 200)
        c_g2, b_g2, h_g2 = call_wsgi(self.app, "GET", res["grant_url"], auth="Bearer " + tok, remote_addr="203.0.113.88")
        self.assertEqual(c_g2, 429)
        self.assertEqual(b_g2["error"], "rate_limited")
        self.assertEqual(b_g2["reason"], "device_volume_limit")
        self.assertGreater(int(h_g2["retry-after"]), 0)

        # Per-source rate limit
        self.store.RATE_LIMIT_PER_SOURCE = 2
        _, reg2, _, _, _ = self.register_auto("install-src-001", remote_addr="203.0.113.89")
        tok2 = reg2["access_token"]
        req = {"catalogId": "cat:pub-1", "isrc": "USPUB0000001", "durationMs": 500, "quality": "hi-res"}
        # library already served 2 hits above -> next resolve hits source_rate_limit
        c_sr, b_sr, h_sr = call_wsgi(self.app, "POST", "/v1/resolve", req, auth="Bearer " + tok2, remote_addr="203.0.113.89")
        self.assertEqual(c_sr, 429)
        self.assertEqual(b_sr["error"], "rate_limited")
        self.assertEqual(b_sr["reason"], "source_rate_limit")
        self.assertGreater(int(h_sr["retry-after"]), 0)

    def test_owner_status_confirmed_flac_diagnostics_and_outage_counters(self):
        # Trigger an outage event (rate_limited with retry_after) so outage telemetry populates
        _, reg, _, _, _ = self.register_auto("install-owner-001")
        tok = reg["access_token"]
        self.test_adapter.inject_failure("429", count=1, retry_after=45)
        call_wsgi(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "test:track-1", "title": "Orpheus Signal", "artist": "Test Artist", "durationMs": 180000, "quality": "hi-res"},
            auth="Bearer " + tok,
        )

        c, st, _ = call_wsgi(self.app, "GET", "/owner/status", auth=self.owner_auth())
        self.assertEqual(c, 200)
        self.assertEqual(st["version"], VERSION)
        self.assertEqual(st["version"], "0.5.0")
        self.assertTrue(st["auto_register_enabled"])

        # Confirmed FLAC MUST include ONLY real verified `library` — NEVER synthetic `test_source` or unconnected `qobuz_account`!
        self.assertEqual(st["confirmed_flac_sources"]["count"], 1)
        self.assertEqual(st["confirmed_flac_sources"]["ids"], ["library"])
        self.assertEqual(st["confirmed_flac_sources_count"], 1)
        self.assertEqual(st["confirmed_flac_source_ids"], ["library"])

        # Per-source diagnostic flags
        by_id = {row["id"]: row for row in st["sources"]}
        self.assertEqual(
            {k: by_id["library"][k] for k in ("process_ok", "account_connected", "catalog_found", "download_allowed", "flac_verified")},
            {"process_ok": True, "account_connected": True, "catalog_found": True, "download_allowed": True, "flac_verified": True},
        )
        self.assertFalse(by_id["test_source"]["flac_verified"])
        self.assertFalse(by_id["qobuz_account"]["account_connected"])
        self.assertFalse(by_id["qobuz_account"]["flac_verified"])

        # Outage counters populated cleanly
        self.assertGreaterEqual(st["affected_requests_1h"], 1)
        self.assertGreaterEqual(st["affected_requests_24h"], 1)
        self.assertEqual(st["last_outage_reason"], "rate_limited")
        self.assertIsNotNone(st["next_retry_at"])
        self.assertGreater(st["next_retry_at"], self.clock())

    def test_global_concurrency_cgnat_burst_and_listener_isolation(self):
        # Global concurrency cap blocks a second device when cap=1
        self.store.CONCURRENCY_CAP_GLOBAL = 1
        _, reg_a, _, _, _ = self.register_auto("install-conc-a", remote_addr="198.51.100.10")
        _, reg_b, _, _, _ = self.register_auto("install-conc-b", remote_addr="198.51.100.10")
        tok_a, tok_b = reg_a["access_token"], reg_b["access_token"]

        started = threading.Event()
        release = threading.Event()
        self.test_adapter.set_slow_gate(started, release)
        req = {"catalogId": "test:track-1", "title": "Orpheus Signal", "artist": "Test Artist", "durationMs": 180000, "quality": "hi-res"}
        with ThreadPoolExecutor(max_workers=2) as pool:
            f1 = pool.submit(call_wsgi, self.app, "POST", "/v1/resolve", req, "Bearer " + tok_a, None, "198.51.100.10")
            self.assertTrue(started.wait(2))
            c_glob, b_glob, h_glob = call_wsgi(
                self.app, "POST", "/v1/resolve", req, auth="Bearer " + tok_b, remote_addr="198.51.100.10"
            )
            release.set()
            self.assertEqual(c_glob, 429)
            self.assertEqual(b_glob["error"], "rate_limited")
            self.assertEqual(b_glob["reason"], "global_concurrency_limit")
            self.assertGreater(int(h_glob["retry-after"]), 0)
            self.assertEqual(f1.result(5)[0], 200)
        self.test_adapter.set_slow_gate(None, None)

        # CGNAT tolerance: per-IP limit exceeds single-installation limit so two phones behind one IP both work
        self.store.download_quotas_enabled = True
        self.clock.advance(61)
        self.store.CONCURRENCY_CAP_GLOBAL = 24
        self.store.RATE_LIMIT_PER_DEVICE = 3
        self.store.RATE_LIMIT_PER_IP = 8
        cgnat_ip = "198.51.100.55"
        for _ in range(3):
            self.assertEqual(call_wsgi(self.app, "POST", "/v1/resolve", req, auth="Bearer " + tok_a, remote_addr=cgnat_ip)[0], 200)
        # Phone A hits per-device cap on 4th, while Phone B on the SAME CGNAT IP still succeeds!
        c_a4, b_a4, _ = call_wsgi(self.app, "POST", "/v1/resolve", req, auth="Bearer " + tok_a, remote_addr=cgnat_ip)
        self.assertEqual(c_a4, 429)
        self.assertEqual(b_a4["reason"], "device_rate_limit")
        self.assertEqual(call_wsgi(self.app, "POST", "/v1/resolve", req, auth="Bearer " + tok_b, remote_addr=cgnat_ip)[0], 200)

        # Listener split: /owner/settings blocked on public, /v1/install/* blocked on private
        pub = restricted(self.app, public=True)
        priv = restricted(self.app, public=False)
        self.assertEqual(call_wsgi(pub, "POST", "/owner/settings", {"auto_register_enabled": False}, auth=self.owner_auth())[0], 404)
        self.assertEqual(call_wsgi(priv, "POST", "/v1/install/challenge")[0], 404)
        self.assertEqual(call_wsgi(pub, "POST", "/v1/install/challenge")[0], 200)
        self.assertEqual(call_wsgi(priv, "POST", "/owner/settings", {"auto_register_enabled": True}, auth=self.owner_auth())[0], 200)


class Phase2BSecurityRegressionTests(AutoInstallAndAclBase):
    def test_huge_5000_digit_range_and_unstarted_stream_close_never_leak_slots(self):
        _, reg, _, _, _ = self.register_auto("install-p2b-range")
        tok = reg["access_token"]
        c_res, res, _ = call_wsgi(
            self.app,
            "POST",
            "/v1/resolve",
            {"catalogId": "cat:pub-1", "isrc": "USPUB0000001", "durationMs": 500, "quality": "hi-res"},
            auth="Bearer " + tok,
        )
        self.assertEqual(c_res, 200, res)
        grant_url = res["grant_url"]

        # 5000-digit Range header (exceeds Python int_max_str_digits=4300) -> 416, zero slot leak!
        huge_range = f"bytes={'9' * 5000}-"
        c_huge, b_huge, _ = call_wsgi(self.app, "GET", grant_url, auth="Bearer " + tok, headers={"Range": huge_range})
        self.assertEqual(c_huge, 416, b_huge)
        self.assertEqual(self.store.active_requests_for_test(), 0)
        self.assertEqual(self.store._active_global_count, 0)
        self.assertEqual(self.store._active_source_counts, {})

        # Unstarted WSGI _GrantStream closed BEFORE first iter()/next() -> releases fd and slots!
        env = {
            "REQUEST_METHOD": "GET",
            "PATH_INFO": grant_url,
            "SERVER_NAME": "127.0.0.1",
            "SERVER_PORT": "19189",
            "SERVER_PROTOCOL": "HTTP/1.1",
            "REMOTE_ADDR": "127.0.0.1",
            "HTTP_AUTHORIZATION": "Bearer " + tok,
            "wsgi.version": (1, 0),
            "wsgi.url_scheme": "http",
            "wsgi.input": io.BytesIO(b""),
            "wsgi.errors": io.StringIO(),
            "CONTENT_LENGTH": "0",
        }
        status_box = []
        stream = self.app(env, lambda s, h: status_box.append(s))
        self.assertIsInstance(stream, _GrantStream)
        self.assertTrue(status_box[0].startswith("200"))
        self.assertEqual(self.store._active_global_count, 1)
        # Close WITHOUT calling iter() or next()
        stream.close()
        # Idempotent second close must not underflow
        stream.close()
        self.assertEqual(self.store.active_requests_for_test(), 0)
        self.assertEqual(self.store._active_global_count, 0)
        self.assertEqual(self.store._active_source_counts, {})

    def test_shared_public_key_fp_rejected_with_409_and_cascade_revoked(self):
        priv, pem = generate_keypair()
        c1, reg1, _, _, _ = self.register_auto("install-fp-first", priv=priv, pem=pem)
        self.assertEqual(c1, 200, reg1)

        # Registering the SAME public_key_fp under a DIFFERENT installation_id -> 409 key_mismatch
        c2, reg2, _, _, _ = self.register_auto("install-fp-second", priv=priv, pem=pem)
        self.assertEqual(c2, 409, reg2)
        self.assertEqual(reg2["error"], "key_mismatch")

        # Simulate legacy pre-0.3.0 sibling record on disk with same public_key_fp -> cascade revoke
        sib_token = "SiblingLegacyToken_0123456789_ABCDEF"
        sib_hash = hashlib.sha256(sib_token.encode("utf-8")).hexdigest()
        fp = self.store._devices[reg1["device_id"]]["public_key_fp"]
        self.store._devices["dev_sibling01"] = {
            "device_id": "dev_sibling01",
            "label": "Sibling",
            "token_hash": sib_hash,
            "auth_mode": "auto",
            "trust_scope": "public",
            "installation_id": "install-fp-sibling",
            "public_key_pem": pem,
            "public_key_fp": fp,
            "app_version": "0.5.12",
            "created_at": self.clock(),
            "last_seen_at": self.clock(),
            "expires_at": self.clock() + 3600,
            "revoked": False,
            "revoked_at": None,
        }
        self.store._token_index[sib_hash] = "dev_sibling01"
        self.store.issue_grant("dev_sibling01", "library", "cat:pub-1", "flac", "audio/flac", FLAC_MEDIA, visibility="public")

        # Revoking reg1 MUST cascade-revoke dev_sibling01 and purge its grants!
        c_rv, _, _ = call_wsgi(self.app, "POST", f"/owner/devices/{reg1['device_id']}/revoke", {}, auth=self.owner_auth())
        self.assertEqual(c_rv, 200)
        self.assertTrue(self.store._devices["dev_sibling01"]["revoked"])
        self.assertEqual(len(self.store._grants), 0)
        c_sib, b_sib, _ = call_wsgi(self.app, "GET", "/v1/status", auth="Bearer " + sib_token)
        self.assertEqual(c_sib, 403)
        self.assertEqual(b_sib["error"], "device_revoked")

    def test_proxy_header_spoofing_rightmost_hop_and_waitress_options(self):
        # Non-loopback REMOTE_ADDR MUST ignore X-Forwarded-For and X-Real-IP even with trust_proxy_header=True
        spoof_env = {
            "REMOTE_ADDR": "198.51.100.42",
            "HTTP_X_REAL_IP": "203.0.113.1",
            "HTTP_X_FORWARDED_FOR": "203.0.113.2, 203.0.113.3",
        }
        self.assertEqual(_extract_client_ip(spoof_env, trust_proxy_header=True), "198.51.100.42")

        # Loopback REMOTE_ADDR with trust_proxy_header=True uses RIGHTMOST XFF hop (added by trusted proxy)
        loopback_env = {
            "REMOTE_ADDR": "127.0.0.1",
            "HTTP_X_FORWARDED_FOR": "10.0.0.1, 203.0.113.77",
            "HTTP_X_REAL_IP": "203.0.113.99",
        }
        self.assertEqual(_extract_client_ip(loopback_env, trust_proxy_header=True), "203.0.113.77")
        # Invalid XFF falls back to validated X-Real-IP from loopback
        bad_xff_env = {
            "REMOTE_ADDR": "::1",
            "HTTP_X_FORWARDED_FOR": "not-an-ip",
            "HTTP_X_REAL_IP": "203.0.113.88",
        }
        self.assertEqual(_extract_client_ip(bad_xff_env, trust_proxy_header=True), "203.0.113.88")
        # trust_proxy_header=False ignores proxy headers even from loopback
        self.assertEqual(_extract_client_ip(loopback_env, trust_proxy_header=False), "127.0.0.1")

        # Waitress helper sets trusted_proxy only when enabled
        opts_off = build_waitress_options(trust_proxy_header=False)
        self.assertNotIn("trusted_proxy", opts_off)
        self.assertTrue(opts_off["clear_untrusted_proxy_headers"])
        opts_on = build_waitress_options(trust_proxy_header=True)
        self.assertEqual(opts_on["trusted_proxy"], "127.0.0.1")
        self.assertIn("x-forwarded-for", opts_on["trusted_proxy_headers"])

    def test_dos_bounds_session_expired_not_outage_and_test_adapter_zero_oracle(self):
        # Routine session_expired does NOT pollute outage counters; /v1/status & /v1/grants/<bad> are rate-limited
        _, reg, _, _, _ = self.register_auto("install-p2b-dos", remote_addr="203.0.113.60")
        tok = reg["access_token"]
        self.clock.advance(3605)
        c_exp, b_exp, _ = call_wsgi(self.app, "GET", "/v1/status", auth="Bearer " + tok, remote_addr="203.0.113.60")
        self.assertEqual(c_exp, 401)
        self.assertEqual(b_exp["error"], "session_expired")
        _, st, _ = call_wsgi(self.app, "GET", "/owner/status", auth=self.owner_auth())
        self.assertEqual(st["affected_requests_1h"], 0)
        self.assertIsNone(st["last_outage_reason"])

        # Rate limit bad /v1/grants/<nonexistent> BEFORE consume_grant
        self.clock.advance(61)
        _, reg2, _, _, _ = self.register_auto("install-p2b-badgrant", remote_addr="203.0.113.61")
        tok2 = reg2["access_token"]
        self.store.RATE_LIMIT_PER_DEVICE = 2
        self.assertEqual(call_wsgi(self.app, "GET", "/v1/grants/nonexistent_1", auth="Bearer " + tok2, remote_addr="203.0.113.61")[0], 404)
        self.assertEqual(call_wsgi(self.app, "GET", "/v1/grants/nonexistent_2", auth="Bearer " + tok2, remote_addr="203.0.113.61")[0], 404)
        c_rl, b_rl, _ = call_wsgi(self.app, "GET", "/v1/grants/nonexistent_3", auth="Bearer " + tok2, remote_addr="203.0.113.61")
        self.assertEqual(c_rl, 429)
        self.assertEqual(b_rl["error"], "rate_limited")

        # Auto-device cap prunes expired non-revoked auto devices before rejecting
        self.store.RATE_LIMIT_PER_DEVICE = 30
        self.store.MAX_AUTO_DEVICES = 2
        # install-p2b-dos is expired, install-p2b-badgrant is active -> registering 3rd prunes expired one!
        c3, _, _, _, _ = self.register_auto("install-p2b-cap3", remote_addr="203.0.113.62")
        self.assertEqual(c3, 200)
        # Now 2 active auto devices exist -> 4th auto registration gets 503 service_unavailable
        c4, b4, _, _, _ = self.register_auto("install-p2b-cap4", remote_addr="203.0.113.63")
        self.assertEqual(c4, 503)
        self.assertEqual(b4["error"], "service_unavailable")

        # TestSourceAdapter filters private tracks before matching (zero version/ISRC oracle)
        self.test_adapter._catalog.append(
            _SyntheticTrack(
                catalog_id="test:private-secret",
                isrc="USPRIV9999999",
                title="Secret Demo",
                artist="Owner",
                version="Master",
                duration_ms=123000,
                capabilities={"flac": {"bit_depth": 24, "sample_rate": 96000}},
                visibility="private",
            )
        )
        pub_out = self.test_adapter.resolve(
            {"catalog_id": "test:private-secret", "isrc": "USWRONG000000", "version": "Wrong", "duration_ms": 1, "quality": "hi-res"},
            trust_scope="public",
        )
        self.assertFalse(pub_out.ok)
        self.assertEqual(pub_out.http_status, 404)
        self.assertEqual(pub_out.error_code, "not_found")
        own_out = self.test_adapter.resolve(
            {"catalog_id": "test:private-secret", "isrc": "USPRIV9999999", "version": "Master", "duration_ms": 123000, "quality": "hi-res"},
            trust_scope="owner_granted",
        )
        self.assertTrue(own_out.ok)


if __name__ == "__main__":
    unittest.main()
