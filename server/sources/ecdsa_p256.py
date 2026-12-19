"""Pure-stdlib ECDSA P-256 (secp256r1 / prime256v1) SHA-256 verifier and ASN.1 DER parser.

Zero external dependencies — uses only Python 3.12 stdlib (`base64`, `hashlib`).
Validates X.509 SubjectPublicKeyInfo (SPKI) PEM keys for NIST P-256 (OID 1.2.840.10045.3.1.7)
and ASN.1 DER `(r, s)` signatures (`SHA256withECDSA`).
"""
from __future__ import annotations

import base64
import hashlib
import secrets

# NIST P-256 (secp256r1 / prime256v1) domain parameters (FIPS 186-4 / SEC 2)
P = 0xFFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF
A = P - 3
B = 0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B
N = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551
GX = 0x6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296
GY = 0x4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5
G = (GX, GY)

# DER-encoded OID values (without tag/length)
_OID_EC_PUBLIC_KEY = bytes.fromhex("2a8648ce3d0201")  # 1.2.840.10045.2.1
_OID_SECP256R1 = bytes.fromhex("2a8648ce3d030107")  # 1.2.840.10045.3.1.7

_PEM_HEADER = "-----BEGIN PUBLIC KEY-----"
_PEM_FOOTER = "-----END PUBLIC KEY-----"
_MAX_PEM_LEN = 4096
_MAX_SIG_DER_LEN = 128
_MAX_SIG_B64_LEN = 256


class EcdsaFormatError(ValueError):
    """Raised when a PEM key or ASN.1 DER signature is malformed or uses an unsupported curve."""


# ── Strict ASN.1 DER decoding / encoding ────────────────────────────────────

def _read_der_tlv(data: bytes, offset: int, expected_tag: int) -> tuple[bytes, int]:
    if offset >= len(data):
        raise EcdsaFormatError("unexpected end of DER input")
    tag = data[offset]
    if tag != expected_tag:
        raise EcdsaFormatError(f"unexpected DER tag 0x{tag:02x}, expected 0x{expected_tag:02x}")
    offset += 1
    if offset >= len(data):
        raise EcdsaFormatError("truncated DER length")
    first_len = data[offset]
    offset += 1
    if first_len < 0x80:
        length = first_len
    elif first_len == 0x80:
        raise EcdsaFormatError("indefinite DER length is forbidden")
    else:
        num_bytes = first_len & 0x7F
        if num_bytes > 4 or offset + num_bytes > len(data):
            raise EcdsaFormatError("invalid DER length octets")
        len_bytes = data[offset:offset + num_bytes]
        if len_bytes[0] == 0:
            raise EcdsaFormatError("non-minimal DER length encoding")
        length = int.from_bytes(len_bytes, "big")
        if length < 0x80:
            raise EcdsaFormatError("non-minimal long-form DER length")
        offset += num_bytes
    end = offset + length
    if end > len(data):
        raise EcdsaFormatError("truncated DER value")
    return data[offset:end], end


def _decode_positive_der_int(raw: bytes) -> int:
    if not raw:
        raise EcdsaFormatError("empty DER integer")
    if raw[0] & 0x80:
        raise EcdsaFormatError("negative DER integer")
    if len(raw) > 1 and raw[0] == 0x00 and (raw[1] & 0x80) == 0:
        raise EcdsaFormatError("non-minimal DER integer leading zero")
    return int.from_bytes(raw, "big")


def _encode_der_length(length: int) -> bytes:
    if length < 0x80:
        return bytes([length])
    raw = length.to_bytes((length.bit_length() + 7) // 8, "big")
    return bytes([0x80 | len(raw)]) + raw


def _encode_der_tlv(tag: int, value: bytes) -> bytes:
    return bytes([tag]) + _encode_der_length(len(value)) + value


def _encode_positive_der_int(value: int) -> bytes:
    if value < 0:
        raise ValueError("integer must be non-negative")
    if value == 0:
        raw = b"\x00"
    else:
        raw = value.to_bytes((value.bit_length() + 7) // 8, "big")
        if raw[0] & 0x80:
            raw = b"\x00" + raw
    return _encode_der_tlv(0x02, raw)


# ── Elliptic curve arithmetic on NIST P-256 (Jacobian coordinates) ──────────

def is_on_curve(x: int, y: int) -> bool:
    if not (0 <= x < P and 0 <= y < P):
        return False
    return (y * y - (x * x * x + A * x + B)) % P == 0


def _jac_double(pt: tuple[int, int, int] | None) -> tuple[int, int, int] | None:
    if pt is None:
        return None
    x1, y1, z1 = pt
    if y1 == 0 or z1 == 0:
        return None
    # Specialized doubling for a = -3 mod p
    z1_sq = (z1 * z1) % P
    delta = z1_sq
    gamma = (y1 * y1) % P
    beta = (x1 * gamma) % P
    alpha = (3 * ((x1 - delta) % P) * ((x1 + delta) % P)) % P
    x3 = (alpha * alpha - 8 * beta) % P
    z3 = ((y1 + z1) * (y1 + z1) - gamma - delta) % P
    y3 = (alpha * (4 * beta - x3) - 8 * gamma * gamma) % P
    return (x3, y3, z3)


def _jac_add(
    p1: tuple[int, int, int] | None,
    p2: tuple[int, int, int] | None,
) -> tuple[int, int, int] | None:
    if p1 is None:
        return p2
    if p2 is None:
        return p1
    x1, y1, z1 = p1
    x2, y2, z2 = p2
    if z1 == 0:
        return p2
    if z2 == 0:
        return p1
    z1_sq = (z1 * z1) % P
    z2_sq = (z2 * z2) % P
    u1 = (x1 * z2_sq) % P
    u2 = (x2 * z1_sq) % P
    s1 = (y1 * z2 * z2_sq) % P
    s2 = (y2 * z1 * z1_sq) % P
    if u1 == u2:
        if s1 != s2:
            return None
        return _jac_double(p1)
    h = (u2 - u1) % P
    r = (s2 - s1) % P
    h2 = (h * h) % P
    h3 = (h * h2) % P
    u1h2 = (u1 * h2) % P
    x3 = (r * r - h3 - 2 * u1h2) % P
    y3 = (r * (u1h2 - x3) - s1 * h3) % P
    z3 = (h * z1 * z2) % P
    return (x3, y3, z3)


def _jac_to_affine(pt: tuple[int, int, int] | None) -> tuple[int, int] | None:
    if pt is None:
        return None
    x, y, z = pt
    if z == 0:
        return None
    z_inv = pow(z, -1, P)
    z_inv2 = (z_inv * z_inv) % P
    z_inv3 = (z_inv2 * z_inv) % P
    return ((x * z_inv2) % P, (y * z_inv3) % P)


def scalar_mult(k: int, point: tuple[int, int]) -> tuple[int, int] | None:
    """Compute k * point on P-256."""
    k = k % N
    if k == 0:
        return None
    result: tuple[int, int, int] | None = None
    addend: tuple[int, int, int] | None = (point[0], point[1], 1)
    while k:
        if k & 1:
            result = _jac_add(result, addend)
        addend = _jac_double(addend)
        k >>= 1
    return _jac_to_affine(result)


def _shamir_mult(u1: int, p1: tuple[int, int], u2: int, p2: tuple[int, int]) -> tuple[int, int] | None:
    """Compute u1 * p1 + u2 * p2 using Shamir's trick for fast verification."""
    j1 = (p1[0], p1[1], 1)
    j2 = (p2[0], p2[1], 1)
    j12 = _jac_add(j1, j2)
    bits = max(u1.bit_length(), u2.bit_length())
    acc: tuple[int, int, int] | None = None
    for i in range(bits - 1, -1, -1):
        acc = _jac_double(acc)
        b1 = (u1 >> i) & 1
        b2 = (u2 >> i) & 1
        if b1 and b2:
            acc = _jac_add(acc, j12)
        elif b1:
            acc = _jac_add(acc, j1)
        elif b2:
            acc = _jac_add(acc, j2)
    return _jac_to_affine(acc)


# ── SPKI PEM and ASN.1 DER signature parsing ────────────────────────────────

def parse_spki_der(der: bytes) -> tuple[int, int]:
    """Parse X.509 SubjectPublicKeyInfo DER and return validated P-256 affine point (x, y)."""
    if not isinstance(der, (bytes, bytearray)) or not der or len(der) > 1024:
        raise EcdsaFormatError("invalid SPKI DER buffer")
    spki_body, end = _read_der_tlv(bytes(der), 0, 0x30)
    if end != len(der):
        raise EcdsaFormatError("trailing bytes after SPKI SEQUENCE")

    alg_body, pos = _read_der_tlv(spki_body, 0, 0x30)
    key_bits, pos = _read_der_tlv(spki_body, pos, 0x03)
    if pos != len(spki_body):
        raise EcdsaFormatError("trailing fields in SPKI SEQUENCE")

    # AlgorithmIdentifier: OID id-ecPublicKey + OID secp256r1
    oid_alg, alg_pos = _read_der_tlv(alg_body, 0, 0x06)
    if oid_alg != _OID_EC_PUBLIC_KEY:
        raise EcdsaFormatError("unsupported public key algorithm OID")
    oid_curve, alg_pos = _read_der_tlv(alg_body, alg_pos, 0x06)
    if oid_curve != _OID_SECP256R1:
        raise EcdsaFormatError("unsupported elliptic curve OID (only secp256r1 allowed)")
    if alg_pos != len(alg_body):
        raise EcdsaFormatError("trailing fields in AlgorithmIdentifier")

    # BIT STRING: leading unused-bits octet must be 0x00
    if len(key_bits) < 2 or key_bits[0] != 0x00:
        raise EcdsaFormatError("invalid BIT STRING unused bits")
    point_bytes = key_bits[1:]

    if len(point_bytes) == 65 and point_bytes[0] == 0x04:
        x = int.from_bytes(point_bytes[1:33], "big")
        y = int.from_bytes(point_bytes[33:65], "big")
    elif len(point_bytes) == 33 and point_bytes[0] in (0x02, 0x03):
        x = int.from_bytes(point_bytes[1:33], "big")
        if x >= P:
            raise EcdsaFormatError("compressed point x out of field range")
        rhs = (pow(x, 3, P) + A * x + B) % P
        # P ≡ 3 (mod 4) for P-256, so sqrt(rhs) = rhs^((P+1)//4) mod P
        y = pow(rhs, (P + 1) >> 2, P)
        if (y * y) % P != rhs:
            raise EcdsaFormatError("compressed point not on P-256 curve")
        want_odd = point_bytes[0] == 0x03
        if bool(y & 1) != want_odd:
            y = (P - y) % P
    else:
        raise EcdsaFormatError("invalid EC public key point encoding")

    if not is_on_curve(x, y):
        raise EcdsaFormatError("EC public key point is not on P-256 curve")
    return (x, y)


def parse_spki_pem(pem: str) -> tuple[int, int]:
    """Parse X.509 SPKI PEM public key for P-256 and return affine point (x, y)."""
    if not isinstance(pem, str) or not pem or len(pem) > _MAX_PEM_LEN:
        raise EcdsaFormatError("invalid PEM input")
    text = pem.strip()
    if not text.startswith(_PEM_HEADER) or not text.endswith(_PEM_FOOTER):
        raise EcdsaFormatError("missing PEM PUBLIC KEY boundaries")
    body = text[len(_PEM_HEADER):-len(_PEM_FOOTER)]
    if _PEM_HEADER in body or _PEM_FOOTER in body:
        raise EcdsaFormatError("multiple PEM blocks are not allowed")
    compact = "".join(body.split())
    if not compact:
        raise EcdsaFormatError("empty PEM body")
    try:
        der = base64.b64decode(compact, validate=True)
    except Exception as exc:
        raise EcdsaFormatError("invalid base64 in PEM") from exc
    return parse_spki_der(der)


def encode_spki_pem(point: tuple[int, int]) -> str:
    """Encode a validated P-256 affine point (x, y) into canonical X.509 SPKI PEM."""
    x, y = point
    if not is_on_curve(x, y):
        raise EcdsaFormatError("point not on P-256 curve")
    alg = _encode_der_tlv(
        0x30,
        _encode_der_tlv(0x06, _OID_EC_PUBLIC_KEY) + _encode_der_tlv(0x06, _OID_SECP256R1),
    )
    uncompressed = b"\x04" + x.to_bytes(32, "big") + y.to_bytes(32, "big")
    bit_string = _encode_der_tlv(0x03, b"\x00" + uncompressed)
    der = _encode_der_tlv(0x30, alg + bit_string)
    b64 = base64.b64encode(der).decode("ascii")
    lines = [b64[i:i + 64] for i in range(0, len(b64), 64)]
    return "\n".join([_PEM_HEADER, *lines, _PEM_FOOTER])


def public_key_fingerprint(point: tuple[int, int]) -> str:
    """Canonical SHA-256 hex fingerprint of an uncompressed P-256 public key point."""
    x, y = point
    raw = b"\x04" + x.to_bytes(32, "big") + y.to_bytes(32, "big")
    return hashlib.sha256(raw).hexdigest()


def parse_der_signature(der: bytes) -> tuple[int, int]:
    """Parse strict ASN.1 DER ECDSA signature `SEQUENCE { r INTEGER, s INTEGER }`."""
    if not isinstance(der, (bytes, bytearray)) or not der or len(der) > _MAX_SIG_DER_LEN:
        raise EcdsaFormatError("invalid DER signature length")
    seq_body, end = _read_der_tlv(bytes(der), 0, 0x30)
    if end != len(der):
        raise EcdsaFormatError("trailing bytes after DER signature SEQUENCE")
    r_raw, pos = _read_der_tlv(seq_body, 0, 0x02)
    s_raw, pos = _read_der_tlv(seq_body, pos, 0x02)
    if pos != len(seq_body):
        raise EcdsaFormatError("trailing fields in DER signature SEQUENCE")
    r = _decode_positive_der_int(r_raw)
    s = _decode_positive_der_int(s_raw)
    if not (1 <= r < N and 1 <= s < N):
        raise EcdsaFormatError("signature r or s out of range")
    return (r, s)


def encode_der_signature(r: int, s: int) -> bytes:
    """Encode (r, s) as strict ASN.1 DER ECDSA signature."""
    if not (1 <= r < N and 1 <= s < N):
        raise ValueError("r and s must be in [1, N-1]")
    return _encode_der_tlv(0x30, _encode_positive_der_int(r) + _encode_positive_der_int(s))


def verify_p256_sha256(public_key_pem: str, message: bytes, signature_b64: str) -> bool:
    """Verify Base64-encoded ASN.1 DER SHA256withECDSA signature against X.509 SPKI PEM.

    Returns False on invalid signatures, malformed inputs, wrong curve, or off-curve keys.
    """
    if not isinstance(message, (bytes, bytearray)):
        return False
    if not isinstance(signature_b64, str) or not signature_b64 or len(signature_b64) > _MAX_SIG_B64_LEN:
        return False
    compact = "".join(signature_b64.split())
    if not compact:
        return False
    try:
        sig_der = base64.b64decode(compact, validate=True)
        pub_point = parse_spki_pem(public_key_pem)
        r, s = parse_der_signature(sig_der)
    except Exception:
        return False

    z = int.from_bytes(hashlib.sha256(message).digest(), "big")
    w = pow(s, -1, N)
    u1 = (z * w) % N
    u2 = (r * w) % N
    pt = _shamir_mult(u1, G, u2, pub_point)
    if pt is None:
        return False
    return (pt[0] % N) == r


# ── Pure-stdlib keygen / signing helpers (for self-contained unit tests) ────

def generate_keypair() -> tuple[int, str]:
    """Generate a random P-256 (private_scalar, spki_pem) pair using OS CSPRNG."""
    while True:
        d = secrets.randbelow(N - 1) + 1
        pub = scalar_mult(d, G)
        if pub is not None:
            return d, encode_spki_pem(pub)


def sign_p256_sha256(private_scalar: int, message: bytes) -> str:
    """Sign message with SHA256withECDSA on P-256, returning Base64 ASN.1 DER signature."""
    if not (1 <= private_scalar < N):
        raise ValueError("private scalar out of range")
    z = int.from_bytes(hashlib.sha256(message).digest(), "big")
    while True:
        k = secrets.randbelow(N - 1) + 1
        pt = scalar_mult(k, G)
        if pt is None:
            continue
        r = pt[0] % N
        if r == 0:
            continue
        k_inv = pow(k, -1, N)
        s = (k_inv * (z + r * private_scalar)) % N
        if s == 0:
            continue
        return base64.b64encode(encode_der_signature(r, s)).decode("ascii")
