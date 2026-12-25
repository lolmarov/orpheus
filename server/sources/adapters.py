"""Source adapter contract, synthetic test source, and owner-authorized local FLAC library."""
import functools
import hashlib
import json
import math
import os
import re
import secrets
import stat
import struct
import threading
import time
from collections import OrderedDict
from dataclasses import dataclass, field
from pathlib import Path


def _norm(value: str) -> str:
    return re.sub(r"\s+", " ", re.sub(r"[^a-z0-9\s]", " ", (value or "").lower())).strip()


def make_synthetic_flac(duration_s: int = 180, sample_rate: int = 96000, bit_depth: int = 24) -> bytes:
    """Build a minimal valid fLaC STREAMINFO header for synthetic tests (no real audio)."""
    total_samples = max(1, duration_s * sample_rate)
    channels_minus_1 = 1  # stereo
    bps_minus_1 = max(3, min(31, bit_depth - 1))
    # 8 bytes: sample_rate (20b) | channels-1 (3b) | bps-1 (5b) | total_samples (36b)
    packed = (
        ((sample_rate & 0xFFFFF) << 44)
        | ((channels_minus_1 & 0x7) << 41)
        | ((bps_minus_1 & 0x1F) << 36)
        | (total_samples & 0xFFFFFFFFF)
    )
    streaminfo = (
        (4096).to_bytes(2, "big")
        + (4096).to_bytes(2, "big")
        + (0).to_bytes(3, "big")
        + (0).to_bytes(3, "big")
        + packed.to_bytes(8, "big")
        + (b"\x00" * 16)
    )
    # Metadata block header: 0x80 (last-metadata-block + STREAMINFO=0) + 24-bit length (34)
    return b"fLaC" + bytes([0x80, 0x00, 0x00, 34]) + streaminfo


class _FlacFormatError(ValueError):
    pass


def _make_crc_table(poly: int, width: int) -> tuple[int, ...]:
    top = 1 << (width - 1)
    mask = (1 << width) - 1
    table = []
    for i in range(256):
        c = i << (width - 8)
        for _ in range(8):
            c = (((c << 1) ^ poly) & mask) if (c & top) else ((c << 1) & mask)
        table.append(c)
    return tuple(table)


_CRC8_TABLE = _make_crc_table(0x07, 8)
_CRC16_TABLE = _make_crc_table(0x8005, 16)


def _flac_crc8(data: bytes | bytearray | memoryview) -> int:
    c = 0
    for b in data:
        c = _CRC8_TABLE[c ^ b]
    return c


def _flac_crc16(data: bytes | bytearray | memoryview) -> int:
    c = 0
    for b in data:
        c = ((c << 8) & 0xFFFF) ^ _CRC16_TABLE[((c >> 8) ^ b) & 0xFF]
    return c


def _encode_utf8_uint(value: int) -> bytes:
    if value < 0:
        raise ValueError("negative UTF-8 integer")
    if value < 0x80:
        return bytes([value])
    if value < 0x800:
        return bytes([0xC0 | (value >> 6), 0x80 | (value & 0x3F)])
    if value < 0x10000:
        return bytes([0xE0 | (value >> 12), 0x80 | ((value >> 6) & 0x3F), 0x80 | (value & 0x3F)])
    if value < 0x200000:
        return bytes([0xF0 | (value >> 18), 0x80 | ((value >> 12) & 0x3F), 0x80 | ((value >> 6) & 0x3F), 0x80 | (value & 0x3F)])
    if value < 0x4000000:
        return bytes([0xF8 | (value >> 24), 0x80 | ((value >> 18) & 0x3F), 0x80 | ((value >> 12) & 0x3F), 0x80 | ((value >> 6) & 0x3F), 0x80 | (value & 0x3F)])
    if value < 0x80000000:
        return bytes([0xFC | (value >> 30), 0x80 | ((value >> 24) & 0x3F), 0x80 | ((value >> 18) & 0x3F), 0x80 | ((value >> 12) & 0x3F), 0x80 | ((value >> 6) & 0x3F), 0x80 | (value & 0x3F)])
    if value < 0x1000000000:
        return bytes([0xFE, 0x80 | ((value >> 30) & 0x3F), 0x80 | ((value >> 24) & 0x3F), 0x80 | ((value >> 18) & 0x3F), 0x80 | ((value >> 12) & 0x3F), 0x80 | ((value >> 6) & 0x3F), 0x80 | (value & 0x3F)])
    raise ValueError("UTF-8 integer too large")


def _read_utf8_uint(data: bytes, pos: int) -> tuple[int, int]:
    if pos >= len(data):
        raise _FlacFormatError("truncated frame number")
    first = data[pos]
    if first < 0x80:
        return first, pos + 1
    if first & 0xE0 == 0xC0:
        n, value = 2, first & 0x1F
    elif first & 0xF0 == 0xE0:
        n, value = 3, first & 0x0F
    elif first & 0xF8 == 0xF0:
        n, value = 4, first & 0x07
    elif first & 0xFC == 0xF8:
        n, value = 5, first & 0x03
    elif first & 0xFE == 0xFC:
        n, value = 6, first & 0x01
    elif first == 0xFE:
        n, value = 7, 0
    else:
        raise _FlacFormatError("invalid frame number")
    if pos + n > len(data):
        raise _FlacFormatError("truncated frame number")
    for i in range(1, n):
        b = data[pos + i]
        if b & 0xC0 != 0x80:
            raise _FlacFormatError("invalid frame number continuation")
        value = (value << 6) | (b & 0x3F)
    return value, pos + n


class _BitReader:
    __slots__ = ("data", "bitpos", "nbits")

    def __init__(self, data: bytes, bitpos: int):
        self.data = data
        self.bitpos = bitpos
        self.nbits = len(data) * 8

    def read(self, n: int) -> int:
        if n < 0 or self.bitpos + n > self.nbits:
            raise _FlacFormatError("truncated frame")
        value = 0
        pos = self.bitpos
        remaining = n
        while remaining > 0:
            byte_index = pos >> 3
            bit_offset = pos & 7
            take = min(remaining, 8 - bit_offset)
            shift = 8 - bit_offset - take
            chunk = (self.data[byte_index] >> shift) & ((1 << take) - 1)
            value = (value << take) | chunk
            pos += take
            remaining -= take
        self.bitpos = pos
        return value

    def read_signed(self, n: int) -> int:
        value = self.read(n)
        if n and (value & (1 << (n - 1))):
            value -= 1 << n
        return value

    def skip(self, n: int) -> None:
        if n < 0 or self.bitpos + n > self.nbits:
            raise _FlacFormatError("truncated frame")
        self.bitpos += n

    def read_unary(self, max_zeros: int = 1_000_000) -> int:
        zeros = 0
        while True:
            if self.bitpos >= self.nbits:
                raise _FlacFormatError("truncated unary value")
            if self.read(1):
                return zeros
            zeros += 1
            if zeros > max_zeros:
                raise _FlacFormatError("unary value too long")


def _parse_streaminfo(body: bytes) -> dict:
    if len(body) != 34:
        raise _FlacFormatError("bad STREAMINFO length")
    min_block = int.from_bytes(body[0:2], "big")
    max_block = int.from_bytes(body[2:4], "big")
    if min_block < 16 or max_block < 16 or min_block > max_block or max_block > 65535:
        raise _FlacFormatError("bad STREAMINFO block sizes")
    min_frame = int.from_bytes(body[4:7], "big")
    max_frame = int.from_bytes(body[7:10], "big")
    if min_frame and max_frame and min_frame > max_frame:
        raise _FlacFormatError("bad STREAMINFO frame sizes")
    packed = int.from_bytes(body[10:18], "big")
    sample_rate = (packed >> 44) & 0xFFFFF
    channels = ((packed >> 41) & 0x7) + 1
    bits_per_sample = ((packed >> 36) & 0x1F) + 1
    total_samples = packed & 0xFFFFFFFFF
    if sample_rate <= 0 or sample_rate > 655350:
        raise _FlacFormatError("bad STREAMINFO sample rate")
    if channels < 1 or channels > 8:
        raise _FlacFormatError("bad STREAMINFO channel count")
    if bits_per_sample < 4 or bits_per_sample > 32:
        raise _FlacFormatError("bad STREAMINFO bit depth")
    if total_samples <= 0:
        raise _FlacFormatError("unknown STREAMINFO total samples")
    return {
        "min_block_size": min_block,
        "max_block_size": max_block,
        "min_frame_size": min_frame,
        "max_frame_size": max_frame,
        "sample_rate": sample_rate,
        "channels": channels,
        "bits_per_sample": bits_per_sample,
        "total_samples": total_samples,
        "md5": bytes(body[18:34]),
    }


def _skip_flac_residual(reader: _BitReader, block_size: int, order: int) -> None:
    method = reader.read(2)
    if method == 0:
        param_bits = 4
    elif method == 1:
        param_bits = 5
    else:
        raise _FlacFormatError("reserved residual method")
    partition_order = reader.read(4)
    partitions = 1 << partition_order
    if block_size % partitions != 0 or order > block_size:
        raise _FlacFormatError("bad residual partition")
    escape = (1 << param_bits) - 1
    for i in range(partitions):
        count = block_size >> partition_order
        if i == 0:
            count -= order
            if count < 0:
                raise _FlacFormatError("bad residual sample count")
        param = reader.read(param_bits)
        if param == escape:
            raw_bits = reader.read(5)
            reader.skip(count * raw_bits)
        else:
            for _ in range(count):
                reader.read_unary()
                reader.skip(param)


def _parse_flac_frame(data: bytes, frame_start: int, streaminfo: dict, expected_frame: int, expected_sample: int) -> dict:
    n = len(data)
    if frame_start + 6 > n:
        raise _FlacFormatError("truncated frame header")
    b0, b1, b2, b3 = data[frame_start:frame_start + 4]
    if b0 != 0xFF or (b1 & 0xFE) != 0xF8:
        raise _FlacFormatError("bad frame sync")
    blocking_strategy = b1 & 1
    block_size_code = b2 >> 4
    sample_rate_code = b2 & 0x0F
    channel_code = b3 >> 4
    sample_size_code = (b3 >> 1) & 0x07
    if b3 & 1:
        raise _FlacFormatError("reserved frame header bit set")

    if block_size_code == 0:
        raise _FlacFormatError("reserved block size code")
    if block_size_code == 1:
        block_size = 192
    elif 2 <= block_size_code <= 5:
        block_size = 576 << (block_size_code - 2)
    elif block_size_code in (6, 7):
        block_size = 0
    else:
        block_size = 256 << (block_size_code - 8)

    rates = {
        0: streaminfo["sample_rate"], 1: 88200, 2: 176400, 3: 192000,
        4: 8000, 5: 16000, 6: 22050, 7: 24000, 8: 32000, 9: 44100,
        10: 48000, 11: 96000,
    }
    if sample_rate_code in rates:
        sample_rate = rates[sample_rate_code]
    elif sample_rate_code in (12, 13, 14):
        sample_rate = 0
    else:
        raise _FlacFormatError("reserved sample rate code")

    size_map = {0: streaminfo["bits_per_sample"], 1: 8, 2: 12, 4: 16, 5: 20, 6: 24, 7: 32}
    if sample_size_code not in size_map:
        raise _FlacFormatError("reserved sample size code")
    bits_per_sample = size_map[sample_size_code]

    if channel_code <= 7:
        channels = channel_code + 1
    elif channel_code <= 10:
        channels = 2
    else:
        raise _FlacFormatError("reserved channel assignment")
    if channels != streaminfo["channels"]:
        raise _FlacFormatError("frame channel count differs from STREAMINFO")

    pos = frame_start + 4
    number, pos = _read_utf8_uint(data, pos)
    if block_size_code == 6:
        if pos >= n:
            raise _FlacFormatError("truncated block size")
        block_size = data[pos] + 1
        pos += 1
    elif block_size_code == 7:
        if pos + 2 > n:
            raise _FlacFormatError("truncated block size")
        block_size = int.from_bytes(data[pos:pos + 2], "big") + 1
        pos += 2
    if sample_rate_code == 12:
        if pos >= n:
            raise _FlacFormatError("truncated sample rate")
        sample_rate = data[pos] * 1000
        pos += 1
    elif sample_rate_code in (13, 14):
        if pos + 2 > n:
            raise _FlacFormatError("truncated sample rate")
        sample_rate = int.from_bytes(data[pos:pos + 2], "big")
        if sample_rate_code == 14:
            sample_rate *= 10
        pos += 2
    if pos >= n:
        raise _FlacFormatError("truncated frame header CRC")
    if _flac_crc8(data[frame_start:pos]) != data[pos]:
        raise _FlacFormatError("frame header CRC8 mismatch")
    pos += 1
    if sample_rate != streaminfo["sample_rate"] or bits_per_sample != streaminfo["bits_per_sample"]:
        raise _FlacFormatError("frame format differs from STREAMINFO")
    if block_size < 1 or block_size > streaminfo["max_block_size"]:
        raise _FlacFormatError("frame block size out of range")
    if blocking_strategy == 0:
        if number != expected_frame:
            raise _FlacFormatError("non-sequential frame number")
    elif number != expected_sample:
        raise _FlacFormatError("non-sequential sample number")

    reader = _BitReader(data, pos * 8)
    for channel_index in range(channels):
        subframe_bps = streaminfo["bits_per_sample"]
        if channel_code in (8, 10) and channel_index == 1:
            subframe_bps += 1
        elif channel_code == 9 and channel_index == 0:
            subframe_bps += 1
        if reader.read(1) != 0:
            raise _FlacFormatError("subframe padding bit set")
        subframe_type = reader.read(6)
        wasted_flag = reader.read(1)
        wasted_bits = 0
        if wasted_flag:
            wasted_bits = reader.read_unary(max_zeros=subframe_bps) + 1
        if wasted_bits >= subframe_bps:
            raise _FlacFormatError("invalid wasted bits")
        effective_bps = subframe_bps - wasted_bits
        if subframe_type == 0:  # constant
            reader.skip(effective_bps)
        elif subframe_type == 1:  # verbatim
            reader.skip(block_size * effective_bps)
        elif 8 <= subframe_type <= 12:  # fixed
            order = subframe_type - 8
            if order > block_size:
                raise _FlacFormatError("fixed order exceeds block size")
            reader.skip(order * effective_bps)
            _skip_flac_residual(reader, block_size, order)
        elif 32 <= subframe_type <= 63:  # LPC
            order = (subframe_type & 0x1F) + 1
            if order > block_size:
                raise _FlacFormatError("LPC order exceeds block size")
            reader.skip(order * effective_bps)
            precision = reader.read(4) + 1
            reader.read_signed(5)  # quantization shift
            reader.skip(order * precision)
            _skip_flac_residual(reader, block_size, order)
        else:
            raise _FlacFormatError("reserved subframe type")

    padding = (-reader.bitpos) % 8
    if padding and reader.read(padding) != 0:
        raise _FlacFormatError("non-zero frame padding")
    footer_pos = reader.bitpos // 8
    if footer_pos + 2 > n:
        raise _FlacFormatError("truncated frame CRC16")
    stored_crc = int.from_bytes(data[footer_pos:footer_pos + 2], "big")
    if _flac_crc16(data[frame_start:footer_pos]) != stored_crc:
        raise _FlacFormatError("frame CRC16 mismatch")
    return {"end": footer_pos + 2, "block_size": block_size}


def validate_flac_bytes(data: bytes) -> dict:
    """Validate FLAC STREAMINFO, framing, UTF-8 numbers, subframes, and CRC8/CRC16."""
    if len(data) < 4 or data[:4] != b"fLaC":
        raise _FlacFormatError("missing fLaC marker")
    pos = 4
    streaminfo = None
    seen_last = False
    blocks = 0
    while not seen_last:
        blocks += 1
        if blocks > 1024 or pos + 4 > len(data):
            raise _FlacFormatError("invalid metadata block chain")
        hdr = data[pos]
        last = bool(hdr & 0x80)
        block_type = hdr & 0x7F
        length = int.from_bytes(data[pos + 1:pos + 4], "big")
        pos += 4
        if block_type > 6 or pos + length > len(data):
            raise _FlacFormatError("invalid metadata block")
        body = data[pos:pos + length]
        if blocks == 1:
            if block_type != 0 or length != 34:
                raise _FlacFormatError("STREAMINFO must be first")
            streaminfo = _parse_streaminfo(body)
        elif block_type == 0:
            raise _FlacFormatError("duplicate STREAMINFO")
        pos += length
        seen_last = last
    if streaminfo is None:
        raise _FlacFormatError("missing STREAMINFO")

    return _validate_flac_frames(data, pos, streaminfo)


def _validate_flac_frames(data: bytes, pos: int, streaminfo: dict) -> dict:
    frames = 0
    total_samples = 0
    while pos < len(data):
        frame = _parse_flac_frame(data, pos, streaminfo, frames, total_samples)
        frame_len = frame["end"] - pos
        if streaminfo["max_frame_size"] and frame_len > streaminfo["max_frame_size"]:
            raise _FlacFormatError("frame exceeds STREAMINFO maximum size")
        if streaminfo["min_frame_size"] and frame_len < streaminfo["min_frame_size"]:
            raise _FlacFormatError("frame below STREAMINFO minimum size")
        total_samples += frame["block_size"]
        frames += 1
        pos = frame["end"]
    if frames == 0:
        raise _FlacFormatError("no audio frames")
    if total_samples != streaminfo["total_samples"]:
        raise _FlacFormatError("frame sample count differs from STREAMINFO")
    info = dict(streaminfo)
    info["frames"] = frames
    info["duration_ms"] = total_samples * 1000.0 / streaminfo["sample_rate"]
    return info


def _inspect_flac_header(handle, file_size: int) -> dict:
    """Bounded inspection of FLAC metadata blocks and the first frame sync."""
    if file_size <= 0:
        raise _FlacFormatError("empty FLAC file")
    if handle.read(4) != b"fLaC":
        raise _FlacFormatError("missing fLaC marker")
    pos = 4
    streaminfo = None
    seen_last = False
    blocks = 0
    metadata_bytes = 0
    while not seen_last:
        blocks += 1
        if blocks > 1024 or pos + 4 > file_size:
            raise _FlacFormatError("invalid metadata block chain")
        header = handle.read(4)
        if len(header) != 4:
            raise _FlacFormatError("truncated metadata block header")
        last = bool(header[0] & 0x80)
        block_type = header[0] & 0x7F
        length = int.from_bytes(header[1:4], "big")
        pos += 4
        metadata_bytes += 4 + length
        if metadata_bytes > 4 * 1024 * 1024 or block_type > 6 or pos + length > file_size:
            raise _FlacFormatError("invalid metadata block")
        if blocks == 1:
            if block_type != 0 or length != 34:
                raise _FlacFormatError("STREAMINFO must be first")
            body = handle.read(34)
            if len(body) != 34:
                raise _FlacFormatError("truncated STREAMINFO")
            streaminfo = _parse_streaminfo(body)
        else:
            if block_type == 0:
                raise _FlacFormatError("duplicate STREAMINFO")
            handle.seek(length, os.SEEK_CUR)
        pos += length
        seen_last = last
    if streaminfo is None:
        raise _FlacFormatError("missing STREAMINFO")
    if pos + 2 > file_size:
        raise _FlacFormatError("no audio frames")
    sync = handle.read(2)
    if len(sync) != 2 or sync[0] != 0xFF or (sync[1] & 0xFE) != 0xF8:
        raise _FlacFormatError("bad first frame sync")
    info = dict(streaminfo)
    info["duration_ms"] = streaminfo["total_samples"] * 1000.0 / streaminfo["sample_rate"]
    return info


_TEST_FLAC_SAMPLE_RATE = 44100
_TEST_FLAC_BLOCK_SIZE = 4410
_TEST_FLAC_FRAMES = 5
TEST_FLAC_DURATION_MS = 500
TEST_FLAC_SIZE = _TEST_FLAC_BLOCK_SIZE * _TEST_FLAC_FRAMES


@functools.lru_cache(maxsize=1)
def make_test_flac() -> bytes:
    """Generate a short, real, decodable stereo 16-bit 44.1 kHz FLAC fixture (verbatim frames)."""
    total_samples = _TEST_FLAC_BLOCK_SIZE * _TEST_FLAC_FRAMES
    left: list[int] = []
    right: list[int] = []
    pcm = bytearray()
    for i in range(total_samples):
        t = i / _TEST_FLAC_SAMPLE_RATE
        lv = int(round(11000 * math.sin(2 * math.pi * 440 * t) + 2000 * math.sin(2 * math.pi * 880 * t)))
        rv = int(8000 * math.sin(2 * math.pi * 660 * t))
        lv = max(-32768, min(32767, lv))
        rv = max(-32768, min(32767, rv))
        left.append(lv)
        right.append(rv)
        pcm += struct.pack("<hh", lv, rv)
    digest = hashlib.md5(bytes(pcm)).digest()

    frames: list[bytes] = []
    for frame_index in range(_TEST_FLAC_FRAMES):
        start = frame_index * _TEST_FLAC_BLOCK_SIZE
        end = start + _TEST_FLAC_BLOCK_SIZE
        header = bytearray([0xFF, 0xF8, 0x79, 0x18])
        header += _encode_utf8_uint(frame_index)
        header += struct.pack(">H", _TEST_FLAC_BLOCK_SIZE - 1)
        header.append(_flac_crc8(bytes(header)))
        subframes = (
            b"\x02" + struct.pack(f">{_TEST_FLAC_BLOCK_SIZE}h", *left[start:end])
            + b"\x02" + struct.pack(f">{_TEST_FLAC_BLOCK_SIZE}h", *right[start:end])
        )
        frame = bytes(header) + subframes
        frame += struct.pack(">H", _flac_crc16(frame))
        frames.append(frame)

    min_frame = min(len(f) for f in frames)
    max_frame = max(len(f) for f in frames)
    packed = (
        ((_TEST_FLAC_SAMPLE_RATE & 0xFFFFF) << 44)
        | ((2 - 1) << 41)
        | ((16 - 1) << 36)
        | (total_samples & 0xFFFFFFFFF)
    )
    streaminfo = (
        struct.pack(">HH", _TEST_FLAC_BLOCK_SIZE, _TEST_FLAC_BLOCK_SIZE)
        + min_frame.to_bytes(3, "big")
        + max_frame.to_bytes(3, "big")
        + packed.to_bytes(8, "big")
        + digest
    )
    return b"fLaC" + bytes([0x80, 0x00, 0x00, 34]) + streaminfo + b"".join(frames)


@dataclass
class ResolveOutcome:
    ok: bool
    http_status: int = 200
    error_code: str = ""
    detail: str = ""
    retry_after: int = 0
    reason: str = ""
    source_id: str = ""
    provider: str = ""
    fmt: str = ""
    bit_depth: int = 0
    sample_rate: int = 0
    bitrate: int = 0
    duration_ms: int = 0
    version: str = ""
    isrc_matched: bool = False
    track_key: str = ""
    content_type: str = "audio/flac"
    media_bytes: bytes = b""
    media_path: Path | None = None
    media_sha256: str = ""
    visibility: str = "private"
    # Remote streaming sources (Qobuz/TIDAL): the upstream URL stays server-side and is
    # never serialized to clients; the phone only ever receives a /v1/grants/<id> link.
    media_url: str = ""
    # Host suffixes the proxy may contact for this stream (never a client-supplied list).
    upstream_host_suffixes: tuple = ()
    upstream_headers: dict = field(default_factory=dict)
    upstream_expires_at: float | None = None
    size: int = 0
    quality_id: str = ""
    # DASH (segmented) stream description: {"template": str, "segments": [...], "init": str, ...}
    dash: dict | None = None
    # Optional on-the-fly stream decryption descriptor (e.g. Deezer BF_CBC_STRIPE).
    decrypt: dict | None = None


class SourceAdapter:
    """Contract for server-side music source adapters."""

    id: str = ""
    label: str = ""
    role: str = "lossless"
    configured: bool = False

    def status(self) -> dict:
        raise NotImplementedError

    def check(self) -> dict:
        raise NotImplementedError

    def connect_start(self) -> tuple[dict, int]:
        raise NotImplementedError

    def connect_complete(self, op_id: str, payload: dict) -> tuple[dict, int]:
        raise NotImplementedError

    def connect_cancel(self, op_id: str) -> tuple[dict, int]:
        raise NotImplementedError

    def disconnect(self) -> dict:
        raise NotImplementedError

    def refresh_session(self) -> bool:
        raise NotImplementedError

    def resolve(self, query: dict, trust_scope: str = "owner_granted") -> ResolveOutcome:
        raise NotImplementedError

    def diagnostics(self) -> dict:
        st = self.status()
        connected = st.get("state") == "connected"
        is_test = bool(st.get("is_test"))
        caps = st.get("capabilities") or []
        has_flac = "flac" in caps
        return {
            "process_ok": True,
            "account_connected": connected,
            "catalog_found": bool(connected and self.configured),
            "download_allowed": bool(connected and self.configured and bool(caps)),
            "flac_verified": bool(not is_test and connected and self.configured and has_flac),
        }


class UnconnectedPlaceholderAdapter(SourceAdapter):
    """Explicit unconnected placeholder until owner configures a real provider & verifies license."""

    def __init__(self, source_id: str, label: str, role: str = "lossless"):
        self.id = source_id
        self.label = label
        self.role = role
        self.configured = False
        self._last_check_at: float | None = None

    def status(self) -> dict:
        return {
            "id": self.id,
            "label": self.label,
            "role": self.role,
            "configured": False,
            "state": "not_connected",
            "state_label": "Аккаунт не подключён",
            "account_mask": None,
            "capabilities": [],
            "session_expires_at": None,
            "last_check_at": self._last_check_at,
            "last_check_ok": False if self._last_check_at else None,
            "last_error_code": "not_connected",
            "last_error_detail": "Аккаунт не подключён",
        }

    def check(self) -> dict:
        self._last_check_at = time.time()
        return {
            "ok": False,
            "catalog_ok": False,
            "file_check_ok": False,
            "state": "not_connected",
            "error_code": "not_connected",
            "detail": "Аккаунт не подключён",
        }

    def connect_start(self) -> tuple[dict, int]:
        return {
            "error": "provider_unconfigured",
            "detail": "Аккаунт не подключён: требуется выбор провайдера и проверка условий лицензии",
        }, 501

    def connect_complete(self, op_id: str, payload: dict) -> tuple[dict, int]:
        return {
            "error": "provider_unconfigured",
            "detail": "Аккаунт не подключён: провайдер не настроен",
        }, 501

    def connect_cancel(self, op_id: str) -> tuple[dict, int]:
        return {"source": self.status(), "cancelled": False}, 200

    def disconnect(self) -> dict:
        return self.status()

    def refresh_session(self) -> bool:
        return False

    def resolve(self, query: dict, trust_scope: str = "owner_granted") -> ResolveOutcome:
        return ResolveOutcome(
            ok=False,
            http_status=503,
            error_code="not_connected",
            detail="Аккаунт не подключён",
            source_id=self.id,
        )


@dataclass
class _SyntheticTrack:
    catalog_id: str
    isrc: str
    title: str
    artist: str
    version: str
    duration_ms: int
    capabilities: dict = field(default_factory=dict)
    download_forbidden: bool = False
    visibility: str = "public"


class TestSourceAdapter(SourceAdapter):
    """Synthetic owned test source with simulated metadata, real generated FLAC media, and failure injection."""

    def __init__(self, clock=time.time, initially_connected: bool = True):
        self.id = "test_source"
        self.label = "Test Source"
        self.role = "test"
        self.configured = True
        self._clock = clock
        self._lock = threading.Lock()
        self._refresh_cond = threading.Condition(self._lock)
        self._refreshing = False
        self.refresh_count = 0

        self._connected = initially_connected
        self._account_mask = "test***@orpheus.local" if initially_connected else None
        self._session_expired = False
        self._session_expires_at = clock() + 3600 if initially_connected else None
        self._pending_ops: dict[str, dict] = {}
        self._last_check_at: float | None = None
        self._last_check_ok: bool | None = None
        self._last_error_code: str | None = None
        self._last_error_detail: str | None = None

        self._injected: list[dict] = []
        self._refresh_fails = False
        self._slow_started: threading.Event | None = None
        self._slow_release: threading.Event | None = None

        self._catalog = [
            _SyntheticTrack(
                catalog_id="test:track-1",
                isrc="USTEST0000001",
                title="Orpheus Signal",
                artist="Test Artist",
                version="",
                duration_ms=180000,
                capabilities={
                    "flac": {"bit_depth": 24, "sample_rate": 96000},
                    "aac": {"bitrate": 256000},
                },
            ),
            _SyntheticTrack(
                catalog_id="test:track-1-live",
                isrc="USTEST0000002",
                title="Orpheus Signal",
                artist="Test Artist",
                version="Live",
                duration_ms=210000,
                capabilities={"flac": {"bit_depth": 16, "sample_rate": 44100}},
            ),
            _SyntheticTrack(
                catalog_id="test:track-2-aac",
                isrc="USTEST0000003",
                title="Orpheus Lossy Only",
                artist="Test Artist",
                version="",
                duration_ms=150000,
                capabilities={"aac": {"bitrate": 256000}},
            ),
            _SyntheticTrack(
                catalog_id="test:track-3-forbidden",
                isrc="USTEST0000004",
                title="Orpheus Restricted",
                artist="Test Artist",
                version="",
                duration_ms=165000,
                capabilities={"flac": {"bit_depth": 16, "sample_rate": 44100}},
                download_forbidden=True,
            ),
        ]

    @staticmethod
    def _mask_account(raw: str) -> str:
        s = (raw or "").strip()
        if "@" in s:
            local, dom = s.split("@", 1)
            return (local[:4] if len(local) > 4 else local[:1]) + "***@" + dom
        return (s[:3] + "***") if len(s) > 3 else "test***"

    def set_session_expired(self, expired: bool = True, refresh_fails: bool = False) -> None:
        with self._lock:
            self._session_expired = expired
            self._refresh_fails = refresh_fails

    def inject_failure(self, mode: str, count: int = 1, retry_after: int | None = None) -> None:
        with self._lock:
            for _ in range(max(1, count)):
                self._injected.append({"mode": mode, "retry_after": retry_after})

    def set_slow_gate(self, started: threading.Event | None, release: threading.Event | None) -> None:
        with self._lock:
            self._slow_started = started
            self._slow_release = release

    def status(self) -> dict:
        with self._lock:
            return self._status_locked()

    def _status_locked(self) -> dict:
        if not self._connected:
            state = "not_connected"
            label = "Аккаунт не подключён"
            caps = []
        elif self._session_expired:
            state = "expired"
            label = "Сессия истекла"
            caps = ["flac", "aac"]
        elif self._last_error_code == "rate_limited":
            state = "rate_limited"
            label = "Ограничение запросов"
            caps = ["flac", "aac"]
        else:
            state = "connected"
            label = "Работает"
            caps = ["flac", "aac"]
        return {
            "id": self.id,
            "label": self.label,
            "role": self.role,
            "configured": True,
            "is_test": True,
            "state": state,
            "state_label": label,
            "account_mask": self._account_mask,
            "capabilities": caps,
            "session_expires_at": self._session_expires_at,
            "last_check_at": self._last_check_at,
            "last_check_ok": self._last_check_ok,
            "last_error_code": self._last_error_code,
            "last_error_detail": self._last_error_detail,
        }

    def check(self) -> dict:
        with self._lock:
            self._last_check_at = self._clock()
            if not self._connected:
                self._last_check_ok = False
                self._last_error_code = "not_connected"
                self._last_error_detail = "Аккаунт не подключён"
                return {
                    "ok": False,
                    "catalog_ok": False,
                    "file_check_ok": False,
                    "state": "not_connected",
                    "error_code": "not_connected",
                    "detail": "Аккаунт не подключён",
                }
            if self._injected:
                inj = self._injected.pop(0)
                code = inj["mode"]
                self._last_check_ok = False
                self._last_error_code = code
                self._last_error_detail = f"test failure: {code}"
                return {
                    "ok": False,
                    "catalog_ok": False,
                    "file_check_ok": False,
                    "state": "error",
                    "error_code": code,
                    "detail": self._last_error_detail,
                }
            self._last_check_ok = True
            self._last_error_code = None
            self._last_error_detail = None
            return {
                "ok": True,
                "catalog_ok": True,
                "file_check_ok": True,
                "state": "connected",
                "error_code": None,
                "detail": "Тестовый источник работает",
            }

    def connect_start(self) -> tuple[dict, int]:
        with self._lock:
            op_id = "op_" + secrets.token_hex(8)
            now = self._clock()
            self._pending_ops[op_id] = {"op_id": op_id, "created_at": now, "expires_at": now + 300}
            return {
                "operation": {
                    "op_id": op_id,
                    "source_id": self.id,
                    "flow_type": "test_device_code",
                    "device_code": "TEST-" + secrets.token_hex(3).upper(),
                    "expires_in": 300,
                }
            }, 200

    def connect_complete(self, op_id: str, payload: dict) -> tuple[dict, int]:
        with self._lock:
            op = self._pending_ops.pop(op_id, None)
            if not op or op["expires_at"] <= self._clock():
                return {"error": "invalid_operation", "detail": "Операция подключения не найдена или истекла"}, 400
            label = str((payload or {}).get("account_label") or "test@orpheus.local")
            self._connected = True
            self._account_mask = self._mask_account(label)
            self._session_expired = False
            self._session_expires_at = self._clock() + 3600
            self._last_error_code = None
            self._last_error_detail = None
            return {"source": self._status_locked()}, 200

    def connect_cancel(self, op_id: str) -> tuple[dict, int]:
        with self._lock:
            existed = self._pending_ops.pop(op_id, None) is not None
            # Prior working binding is preserved untouched.
            return {"source": self._status_locked(), "cancelled": existed}, 200

    def disconnect(self) -> dict:
        with self._lock:
            self._connected = False
            self._account_mask = None
            self._session_expired = False
            self._session_expires_at = None
            self._pending_ops.clear()
            self._last_error_code = None
            self._last_error_detail = None
            return self._status_locked()

    def refresh_session(self) -> bool:
        with self._refresh_cond:
            return self._ensure_session_locked()

    def _ensure_session_locked(self) -> bool:
        while self._refreshing:
            self._refresh_cond.wait(timeout=5)
        if not self._session_expired:
            return True
        self._refreshing = True
        try:
            self.refresh_count += 1
            if self._refresh_fails:
                self._last_error_code = "session_expired"
                self._last_error_detail = "Сессия истекла, требуется повторный вход"
                return False
            self._session_expired = False
            self._session_expires_at = self._clock() + 3600
            self._last_error_code = None
            self._last_error_detail = None
            return True
        finally:
            self._refreshing = False
            self._refresh_cond.notify_all()

    def resolve(self, query: dict, trust_scope: str = "owner_granted") -> ResolveOutcome:
        slow_started = None
        slow_release = None
        with self._lock:
            slow_started = self._slow_started
            slow_release = self._slow_release

        if slow_started is not None and slow_release is not None:
            slow_started.set()
            slow_release.wait(timeout=5)

        with self._lock:
            if not self._connected:
                return ResolveOutcome(
                    ok=False,
                    http_status=503,
                    error_code="not_connected",
                    detail="Аккаунт не подключён",
                    source_id=self.id,
                )

            if self._injected:
                inj = self._injected.pop(0)
                mode = inj["mode"]
                self._last_error_code = mode
                if mode == "401":
                    return ResolveOutcome(ok=False, http_status=401, error_code="unauthorized", detail="Источник отклонил токен (401)", source_id=self.id)
                if mode == "403":
                    return ResolveOutcome(ok=False, http_status=403, error_code="forbidden", detail="Доступ запрещён источником (403)", source_id=self.id)
                if mode == "429":
                    ra = int(inj.get("retry_after") or 60)
                    return ResolveOutcome(ok=False, http_status=429, error_code="rate_limited", detail="Превышен лимит запросов источника", retry_after=ra, source_id=self.id)
                if mode == "timeout":
                    return ResolveOutcome(ok=False, http_status=504, error_code="upstream_timeout", detail="Таймаут ответа источника", source_id=self.id)
                if mode == "503":
                    return ResolveOutcome(ok=False, http_status=503, error_code="upstream_unavailable", detail="Источник временно недоступен", source_id=self.id)
                if mode == "expired_session":
                    self._session_expired = True

            if self._session_expired and not self._ensure_session_locked():
                return ResolveOutcome(
                    ok=False,
                    http_status=401,
                    error_code="session_expired",
                    detail="Войдите снова, чтобы скачивать FLAC",
                    source_id=self.id,
                )

            cat_id = str(query.get("catalog_id") or "").strip()
            isrc = str(query.get("isrc") or "").strip().upper()
            title = str(query.get("title") or "").strip()
            artist = str(query.get("artist") or "").strip()
            version = str(query.get("version") or "").strip()
            duration_ms = int(query.get("duration_ms") or 0)
            quality = str(query.get("quality") or "hi-res").lower()

            # Candidate lookup: filter private tracks before matching for public callers (zero existence/metadata oracle)
            visible_catalog = (
                self._catalog
                if trust_scope == "owner_granted"
                else [t for t in self._catalog if t.visibility == "public"]
            )
            candidates = []
            by_id = [t for t in visible_catalog if cat_id and t.catalog_id == cat_id]
            if by_id:
                if isrc:
                    matched_id = [t for t in by_id if t.isrc.upper() == isrc]
                    if not matched_id:
                        return ResolveOutcome(
                            ok=False, http_status=422, error_code="isrc_mismatch",
                            detail="ISRC не совпадает с записью каталога", source_id=self.id,
                        )
                    candidates = matched_id
                else:
                    candidates = by_id
            elif isrc:
                candidates = [t for t in visible_catalog if t.isrc.upper() == isrc]
            if not candidates and title:
                candidates = [
                    t for t in visible_catalog
                    if _norm(t.title) == _norm(title) and (not artist or _norm(t.artist) == _norm(artist))
                ]

            if not candidates:
                return ResolveOutcome(ok=False, http_status=404, error_code="not_found", detail="Запись не найдена в источнике", source_id=self.id)

            # Exact version & duration match across candidates
            picked = None
            saw_version_mismatch = False
            for t in candidates:
                if t.version.strip() != version:
                    saw_version_mismatch = True
                    continue
                if duration_ms <= 0 or t.duration_ms != duration_ms:
                    saw_version_mismatch = True
                    continue
                picked = t
                break

            if not picked:
                if saw_version_mismatch:
                    return ResolveOutcome(ok=False, http_status=422, error_code="version_mismatch", detail="Версия записи или длительность не совпадает", source_id=self.id)
                return ResolveOutcome(ok=False, http_status=404, error_code="not_found", detail="Запись не найдена", source_id=self.id)

            if picked.download_forbidden:
                return ResolveOutcome(ok=False, http_status=403, error_code="download_forbidden", detail="Скачивание этой записи запрещено условиями источника", source_id=self.id)
            if trust_scope != "owner_granted" and picked.visibility != "public":
                return ResolveOutcome(ok=False, http_status=403, error_code="download_forbidden", detail="Скачивание этой записи запрещено условиями источника", source_id=self.id)

            lossy_wanted = quality in ("small", "lossy", "aac320")
            if lossy_wanted:
                if "aac" in picked.capabilities:
                    cap = picked.capabilities["aac"]
                    return ResolveOutcome(
                        ok=True,
                        source_id=self.id,
                        provider=self.label,
                        fmt="m4a",
                        bit_depth=16,
                        sample_rate=44100,
                        bitrate=cap["bitrate"],
                        duration_ms=picked.duration_ms,
                        version=picked.version,
                        isrc_matched=bool(isrc and picked.isrc.upper() == isrc),
                        track_key=picked.catalog_id,
                        content_type="audio/mp4",
                        media_bytes=b"\x00\x00\x00\x18ftypM4A \x00\x00\x00\x00M4A isom",
                        visibility=picked.visibility,
                    )
            else:
                if "flac" in picked.capabilities:
                    cap = picked.capabilities["flac"]
                    return ResolveOutcome(
                        ok=True,
                        source_id=self.id,
                        provider=self.label,
                        fmt="flac",
                        bit_depth=cap["bit_depth"],
                        sample_rate=cap["sample_rate"],
                        duration_ms=picked.duration_ms,
                        version=picked.version,
                        isrc_matched=bool(isrc and picked.isrc.upper() == isrc),
                        track_key=picked.catalog_id,
                        content_type="audio/flac",
                        media_bytes=make_test_flac(),
                        visibility=picked.visibility,
                    )
                return ResolveOutcome(
                    ok=False,
                    http_status=422,
                    error_code="quality_unavailable",
                    detail="FLAC недоступен для этой записи (только AAC)",
                    source_id=self.id,
                )

            return ResolveOutcome(
                ok=False,
                http_status=422,
                error_code="quality_unavailable",
                detail="Запрошенное качество недоступно",
                source_id=self.id,
            )


MAX_LIBRARY_ENTRIES = 1000
MAX_MANIFEST_BYTES = 2 * 1024 * 1024
MAX_MEDIA_BYTES = 200 * 1024 * 1024
_SMALL_MEDIA_LIMIT_BYTES = 256 * 1024
_MEDIA_HASH_CHUNK_BYTES = 128 * 1024
_MAX_MEDIA_CACHE_ENTRIES = 128
_SHA256_HEX_RE = re.compile(r"^[0-9a-f]{64}$")
_LIBRARY_QUERY_DURATION_TOLERANCE_MS = 12000
_LIBRARY_FILE_DURATION_TOLERANCE_MS = 100.0
_LIBRARY_UNTRUSTED_KEYS = {
    "url", "uri", "href", "download_url", "fetch_url", "media_url",
    "stream_url", "target_url", "source_url",
}


class _CatalogError(ValueError):
    pass


def _normalize_isrc(value: object) -> str:
    if not isinstance(value, str):
        return ""
    return re.sub(r"[^A-Z0-9]", "", value.upper())


def _parse_sha256_hex(value: object) -> str:
    if not isinstance(value, str):
        return ""
    digest = value.strip().lower()
    return digest if _SHA256_HEX_RE.fullmatch(digest) else ""


def _safe_library_path(root: Path, relative: object) -> Path | None:
    if not isinstance(relative, str) or not relative or "\x00" in relative:
        return None
    if "://" in relative:
        return None
    norm = relative.replace("\\", "/")
    if norm.startswith("/") or ":" in norm:
        return None
    parts = norm.split("/")
    if any(part in ("", ".", "..") for part in parts):
        return None
    current = root
    final_stat = None
    for index, part in enumerate(parts):
        current = current / part
        try:
            st = os.lstat(current)
        except OSError:
            return None
        if stat.S_ISLNK(st.st_mode):
            return None
        if index < len(parts) - 1:
            if not stat.S_ISDIR(st.st_mode):
                return None
        else:
            if not stat.S_ISREG(st.st_mode):
                return None
            final_stat = st
    if final_stat is None or final_stat.st_size <= 0 or final_stat.st_size >= MAX_MEDIA_BYTES:
        return None
    try:
        root_norm = os.path.normcase(str(root))
        real_norm = os.path.normcase(os.path.realpath(current))
        if os.path.commonpath([real_norm, root_norm]) != root_norm:
            return None
    except (OSError, ValueError):
        return None
    return current


@dataclass
class _LibraryEntry:
    catalog_id: str
    isrc: str
    title: str
    artist: str
    version: str
    duration_ms: int
    allow_download: bool
    visibility: str = "private"
    path: Path | None = None
    flac_info: dict | None = None
    valid: bool = False
    sha256: str = ""
    large: bool = False


class LibraryAdapter(SourceAdapter):
    """Owner-authorized local directory of DRM-free FLAC files with a strict index.json manifest."""

    def __init__(self, source_id: str, label: str, root: Path, state_path: Path | None = None, clock=time.time):
        self.id = source_id
        self.label = label
        self.role = "lossless"
        self.configured = True
        self.root = Path(root).resolve()
        self._clock = clock
        self._lock = threading.RLock()
        self._state_path: Path | None = None
        if state_path is not None:
            candidate = Path(state_path).resolve()
            try:
                same_root = os.path.commonpath([
                    os.path.normcase(str(candidate)),
                    os.path.normcase(str(self.root)),
                ]) == os.path.normcase(str(self.root))
            except ValueError:
                same_root = False
            if same_root:
                raise ValueError("state_path must be outside the library root")
            self._state_path = candidate
        self._disabled = self._load_disabled_state()
        self._pending_ops: dict[str, dict] = {}
        self._last_check_at: float | None = None
        self._last_check_ok: bool | None = None
        self._last_error_code: str | None = None
        self._last_error_detail: str | None = None
        self._cache: OrderedDict[str, tuple[tuple[int, int, int, int], dict]] = OrderedDict()

    def _load_disabled_state(self) -> bool:
        if self._state_path is None:
            return False
        try:
            if not self._state_path.exists():
                return False
            data = json.loads(self._state_path.read_text(encoding="utf-8"))
        except (OSError, ValueError, UnicodeError):
            return True
        if isinstance(data, dict) and isinstance(data.get("disabled"), bool):
            return data["disabled"]
        return True

    def _persist_disabled_state(self) -> None:
        if self._state_path is None:
            return
        tmp_path = None
        try:
            self._state_path.parent.mkdir(parents=True, exist_ok=True)
            tmp_path = self._state_path.with_name(
                f".{self._state_path.name}.{secrets.token_hex(4)}.tmp"
            )
            with open(tmp_path, "w", encoding="utf-8") as handle:
                json.dump({"disabled": bool(self._disabled)}, handle)
            os.replace(tmp_path, self._state_path)
            tmp_path = None
        except OSError:
            pass
        finally:
            if tmp_path is not None:
                try:
                    tmp_path.unlink()
                except OSError:
                    pass

    def _cache_lookup(self, key: str, signature: tuple[int, int, int, int]) -> dict | None:
        with self._lock:
            cached = self._cache.get(key)
            if cached is None or cached[0] != signature:
                return None
            self._cache.move_to_end(key)
            return cached[1]

    def _cache_store(self, key: str, signature: tuple[int, int, int, int], info: dict) -> None:
        with self._lock:
            self._cache[key] = (signature, info)
            self._cache.move_to_end(key)
            while len(self._cache) > _MAX_MEDIA_CACHE_ENTRIES:
                self._cache.popitem(last=False)

    def _validate_media_file(self, path: Path, expected_sha256: object = None, use_cache: bool = True) -> dict | None:
        try:
            st = os.lstat(path)
        except OSError:
            return None
        if not stat.S_ISREG(st.st_mode) or st.st_size <= 0 or st.st_size >= MAX_MEDIA_BYTES:
            return None
        large = st.st_size > _SMALL_MEDIA_LIMIT_BYTES
        if large and not _parse_sha256_hex(expected_sha256):
            return None
        signature = (st.st_dev, st.st_ino, st.st_size, st.st_mtime_ns)
        key = str(path)
        if use_cache:
            cached = self._cache_lookup(key, signature)
            if cached is not None:
                return cached
        try:
            with open(path, "rb") as handle:
                fst = os.fstat(handle.fileno())
                if not stat.S_ISREG(fst.st_mode) or fst.st_size <= 0 or fst.st_size >= MAX_MEDIA_BYTES:
                    return None
                if fst.st_size != st.st_size:
                    return None
                if large:
                    info = _inspect_flac_header(handle, fst.st_size)
                else:
                    raw = handle.read(_SMALL_MEDIA_LIMIT_BYTES + 1)
                    if len(raw) != fst.st_size or len(raw) > _SMALL_MEDIA_LIMIT_BYTES:
                        return None
                    info = validate_flac_bytes(raw)
                    info["media_sha256"] = hashlib.sha256(raw).hexdigest()
        except (_FlacFormatError, OSError, ValueError, MemoryError):
            return None
        self._cache_store(key, signature, info)
        return info

    def _verify_sha256_file(self, path: Path, expected_sha256: object) -> bool:
        expected = _parse_sha256_hex(expected_sha256)
        if not expected:
            return False
        try:
            with open(path, "rb") as handle:
                fst = os.fstat(handle.fileno())
                if (
                    not stat.S_ISREG(fst.st_mode)
                    or fst.st_size <= _SMALL_MEDIA_LIMIT_BYTES
                    or fst.st_size >= MAX_MEDIA_BYTES
                ):
                    return False
                digest = hashlib.sha256()
                total = 0
                while True:
                    chunk = handle.read(_MEDIA_HASH_CHUNK_BYTES)
                    if not chunk:
                        break
                    total += len(chunk)
                    if total > fst.st_size or total >= MAX_MEDIA_BYTES:
                        return False
                    digest.update(chunk)
                if total != fst.st_size or digest.hexdigest() != expected:
                    return False
                # Padding and embedded artwork can dwarf the actual audio. Apply
                # the small-stream frame checks even when metadata is large.
                handle.seek(0)
                metadata = _inspect_flac_header(handle, total)
                audio_start = handle.tell() - 2  # sync bytes consumed by inspection
                if total - audio_start <= _SMALL_MEDIA_LIMIT_BYTES:
                    handle.seek(audio_start)
                    payload = handle.read(total - audio_start)
                    if len(payload) != total - audio_start:
                        return False
                    _validate_flac_frames(payload, 0, metadata)
        except (OSError, _FlacFormatError):
            return False
        return True

    def _read_manifest(self) -> list:
        try:
            rst = os.lstat(self.root)
            if not stat.S_ISDIR(rst.st_mode):
                raise _CatalogError("root is not a directory")
            index_path = self.root / "index.json"
            ist = os.lstat(index_path)
            if not stat.S_ISREG(ist.st_mode) or ist.st_size <= 0 or ist.st_size > MAX_MANIFEST_BYTES:
                raise _CatalogError("manifest is not a regular file of allowed size")
            with open(index_path, "rb") as handle:
                fst = os.fstat(handle.fileno())
                if not stat.S_ISREG(fst.st_mode):
                    raise _CatalogError("manifest is not a regular file")
                raw = handle.read(MAX_MANIFEST_BYTES + 1)
            if len(raw) > MAX_MANIFEST_BYTES:
                raise _CatalogError("manifest too large")
            data = json.loads(raw.decode("utf-8"))
        except (_CatalogError, OSError, ValueError, UnicodeError):
            raise _CatalogError("manifest unavailable")
        if not isinstance(data, list) or len(data) > MAX_LIBRARY_ENTRIES:
            raise _CatalogError("manifest must be an array within entry cap")
        return data

    def _inspect_catalog(self) -> tuple[list[_LibraryEntry], bool, bool]:
        try:
            raw_entries = self._read_manifest()
        except _CatalogError:
            return [], False, False
        records: list[_LibraryEntry] = []
        usable = False
        for raw in raw_entries:
            if not isinstance(raw, dict):
                continue
            if any(str(key).lower() in _LIBRARY_UNTRUSTED_KEYS for key in raw):
                continue
            required_strings = ("file", "isrc", "catalog_id", "title", "artist", "version")
            if any(not isinstance(raw.get(key), str) for key in required_strings):
                continue
            catalog_id = raw["catalog_id"].strip()
            isrc = _normalize_isrc(raw["isrc"])
            if not catalog_id or not isrc:
                continue
            duration_ms = raw.get("duration_ms")
            if isinstance(duration_ms, bool) or not isinstance(duration_ms, int) or duration_ms <= 0:
                continue
            allow_download = raw.get("allow_download")
            if not isinstance(allow_download, bool):
                continue
            raw_visibility = raw.get("visibility", "private")
            if raw_visibility is None:
                raw_visibility = "private"
            if not isinstance(raw_visibility, str):
                continue
            visibility = raw_visibility.strip().lower()
            if visibility not in ("public", "private"):
                continue
            path = _safe_library_path(self.root, raw["file"])
            if path is None:
                continue
            sha256 = _parse_sha256_hex(raw.get("sha256"))
            entry = _LibraryEntry(
                catalog_id=catalog_id,
                isrc=isrc,
                title=raw["title"],
                artist=raw["artist"],
                version=raw["version"].strip(),
                duration_ms=duration_ms,
                allow_download=allow_download,
                visibility=visibility,
                path=path,
                sha256=sha256,
            )
            if allow_download:
                try:
                    file_st = os.lstat(path)
                    entry.large = file_st.st_size > _SMALL_MEDIA_LIMIT_BYTES
                except OSError:
                    entry.large = False
                info = self._validate_media_file(path, expected_sha256=sha256)
                if info is not None and abs(duration_ms - info["duration_ms"]) <= _LIBRARY_FILE_DURATION_TOLERANCE_MS:
                    entry.flac_info = info
                    entry.valid = True
                    usable = True
            records.append(entry)
        return records, usable, True

    def _status_from(self, state: str, state_label: str, capabilities: list[str], error_code: str | None, detail: str | None) -> dict:
        with self._lock:
            last_check_at = self._last_check_at
            last_check_ok = self._last_check_ok
        return {
            "id": self.id,
            "label": self.label,
            "role": self.role,
            "configured": True,
            "state": state,
            "state_label": state_label,
            "account_mask": None,
            "capabilities": capabilities,
            "session_expires_at": None,
            "last_check_at": last_check_at,
            "last_check_ok": last_check_ok,
            "last_error_code": error_code,
            "last_error_detail": detail,
        }

    def status(self) -> dict:
        with self._lock:
            disabled = self._disabled
        if disabled:
            return self._status_from("not_connected", "Источник отключён", [], "not_connected", "Источник отключён")
        _, usable, manifest_ok = self._inspect_catalog()
        if not usable:
            code = "catalog_unavailable" if manifest_ok else "catalog_invalid"
            detail = "Каталог не содержит доступных FLAC" if manifest_ok else "Каталог библиотеки недоступен"
            return self._status_from("not_connected", "Каталог недоступен", [], code, detail)
        return self._status_from("connected", "Работает", ["flac"], None, None)

    def check(self) -> dict:
        with self._lock:
            self._last_check_at = self._clock()
            disabled = self._disabled
        if disabled:
            code, detail = "not_connected", "Источник отключён"
            result = {
                "ok": False, "catalog_ok": False, "file_check_ok": False,
                "state": "not_connected", "error_code": code, "detail": detail,
            }
        else:
            _, usable, manifest_ok = self._inspect_catalog()
            if usable:
                code, detail = None, "Локальная библиотека доступна"
                result = {
                    "ok": True, "catalog_ok": True, "file_check_ok": True,
                    "state": "connected", "error_code": None, "detail": detail,
                }
            else:
                code = "catalog_unavailable" if manifest_ok else "catalog_invalid"
                detail = "Каталог библиотеки недоступен или не содержит валидных FLAC"
                result = {
                    "ok": False, "catalog_ok": False, "file_check_ok": False,
                    "state": "error", "error_code": code, "detail": detail,
                }
        with self._lock:
            self._last_check_ok = bool(result["ok"])
            self._last_error_code = code
            self._last_error_detail = detail
        return result

    def connect_start(self) -> tuple[dict, int]:
        with self._lock:
            now = self._clock()
            self._pending_ops = {
                op_id: op for op_id, op in self._pending_ops.items() if op["expires_at"] > now
            }
            op_id = "op_" + secrets.token_hex(8)
            self._pending_ops[op_id] = {"op_id": op_id, "created_at": now, "expires_at": now + 300}
            return {
                "operation": {
                    "op_id": op_id,
                    "source_id": self.id,
                    "flow_type": "owner_enable",
                    "expires_in": 300,
                }
            }, 200

    def connect_complete(self, op_id: str, payload: dict) -> tuple[dict, int]:
        with self._lock:
            op = self._pending_ops.pop(op_id, None)
            if not op or op["expires_at"] <= self._clock():
                return {"error": "invalid_operation", "detail": "Операция подключения не найдена или истекла"}, 400
            self._disabled = False
            self._pending_ops.clear()
            self._persist_disabled_state()
            return {"source": self.status()}, 200

    def connect_cancel(self, op_id: str) -> tuple[dict, int]:
        with self._lock:
            existed = self._pending_ops.pop(op_id, None) is not None
            return {"source": self.status(), "cancelled": existed}, 200

    def disconnect(self) -> dict:
        with self._lock:
            self._disabled = True
            self._pending_ops.clear()
            self._persist_disabled_state()
            return self.status()

    def refresh_session(self) -> bool:
        with self._lock:
            if self._disabled:
                return False
        _, usable, _ = self._inspect_catalog()
        return usable

    def diagnostics(self) -> dict:
        with self._lock:
            disabled = self._disabled
        if disabled:
            return {
                "process_ok": True,
                "account_connected": False,
                "catalog_found": False,
                "download_allowed": False,
                "flac_verified": False,
            }
        records, usable, manifest_ok = self._inspect_catalog()
        return {
            "process_ok": True,
            "account_connected": bool(usable),
            "catalog_found": bool(manifest_ok and len(records) > 0),
            "download_allowed": any(e.allow_download for e in records),
            "flac_verified": bool(usable),
        }

    def is_grant_authorized(self, track_key: str, media_sha256: str, trust_scope: str) -> bool:
        """Re-check ACL & manifest authorization when serving a /v1/grants/<id> download."""
        with self._lock:
            if self._disabled:
                return False
        records, _, manifest_ok = self._inspect_catalog()
        if not manifest_ok:
            return False
        for entry in records:
            if entry.catalog_id != track_key:
                continue
            if not entry.allow_download or not entry.valid:
                continue
            if trust_scope != "owner_granted" and entry.visibility != "public":
                continue
            expected_sha = entry.sha256 if entry.large else (
                entry.sha256 or (entry.flac_info.get("media_sha256", "") if entry.flac_info else "")
            )
            if expected_sha and expected_sha == media_sha256:
                return True
        return False

    def resolve(self, query: dict, trust_scope: str = "owner_granted") -> ResolveOutcome:
        with self._lock:
            if self._disabled:
                return ResolveOutcome(
                    ok=False, http_status=503, error_code="not_connected",
                    detail="Источник отключён", source_id=self.id,
                )
        records, usable, manifest_ok = self._inspect_catalog()
        if not manifest_ok:
            return ResolveOutcome(
                ok=False, http_status=503, error_code="catalog_unavailable",
                detail="Каталог библиотеки недоступен", source_id=self.id,
            )

        catalog_id = str(query.get("catalog_id") or query.get("catalogId") or "").strip()
        isrc = _normalize_isrc(query.get("isrc"))
        if not catalog_id and not isrc:
            if not usable:
                return ResolveOutcome(
                    ok=False, http_status=503, error_code="catalog_unavailable",
                    detail="Каталог не содержит доступных FLAC", source_id=self.id,
                )
            return ResolveOutcome(
                ok=False, http_status=404, error_code="not_found",
                detail="Запись не найдена в источнике", source_id=self.id,
            )

        if trust_scope == "owner_granted":
            visible_records = records
        else:
            visible_records = [entry for entry in records if entry.visibility == "public"]

        id_matches = [entry for entry in visible_records if catalog_id and entry.catalog_id == catalog_id]
        if id_matches:
            if isrc:
                matched_id = [entry for entry in id_matches if entry.isrc == isrc]
                if not matched_id:
                    return ResolveOutcome(
                        ok=False, http_status=422, error_code="isrc_mismatch",
                        detail="ISRC не совпадает с записью каталога", source_id=self.id,
                    )
                candidates = matched_id
            else:
                candidates = id_matches
        elif isrc:
            candidates = [entry for entry in visible_records if entry.isrc == isrc]
        else:
            candidates = []

        if not candidates:
            if trust_scope != "owner_granted":
                # Zero existence oracle: exclude private entries completely on /v1/resolve.
                return ResolveOutcome(
                    ok=False, http_status=404, error_code="not_found",
                    detail="Запись не найдена в источнике", source_id=self.id,
                )
            if not usable:
                return ResolveOutcome(
                    ok=False, http_status=503, error_code="catalog_unavailable",
                    detail="Каталог не содержит доступных FLAC", source_id=self.id,
                )
            return ResolveOutcome(
                ok=False, http_status=404, error_code="not_found",
                detail="Запись не найдена в источнике", source_id=self.id,
            )

        version = str(query.get("version") or "").strip()
        try:
            duration_ms = int(query.get("duration_ms") or 0)
        except (TypeError, ValueError):
            duration_ms = 0
        if duration_ms < 0:
            duration_ms = 0
        picked = None
        for entry in candidates:
            if entry.version.strip() != version:
                continue
            if entry.duration_ms != duration_ms:
                continue
            picked = entry
            break
        if picked is None:
            return ResolveOutcome(
                ok=False, http_status=422, error_code="version_mismatch",
                detail="Версия записи или длительность не совпадает", source_id=self.id,
            )
        if not picked.allow_download:
            return ResolveOutcome(
                ok=False, http_status=403, error_code="download_forbidden",
                detail="Скачивание этой записи запрещено условиями источника", source_id=self.id,
            )
        if trust_scope != "owner_granted" and picked.visibility != "public":
            return ResolveOutcome(
                ok=False, http_status=403, error_code="download_forbidden",
                detail="Скачивание этой записи запрещено условиями источника", source_id=self.id,
            )
        if picked.path is None or not picked.valid:
            return ResolveOutcome(
                ok=False, http_status=422, error_code="invalid_media",
                detail="FLAC-файл не прошёл проверку", source_id=self.id,
            )
        info = self._validate_media_file(picked.path, expected_sha256=picked.sha256)
        if (
            info is None
            or abs(picked.duration_ms - info["duration_ms"]) > _LIBRARY_FILE_DURATION_TOLERANCE_MS
            or (picked.large and not self._verify_sha256_file(picked.path, picked.sha256))
            or (not picked.large and picked.sha256 and picked.sha256 != info["media_sha256"])
        ):
            return ResolveOutcome(
                ok=False, http_status=422, error_code="invalid_media",
                detail="FLAC-файл не прошёл проверку", source_id=self.id,
            )

        quality = str(query.get("quality") or "hi-res").strip().lower()
        if quality in ("small", "lossy", "aac320"):
            return ResolveOutcome(
                ok=False, http_status=422, error_code="quality_unavailable",
                detail="Источник предоставляет только FLAC", source_id=self.id,
            )
        with self._lock:
            if self._disabled:
                return ResolveOutcome(
                    ok=False, http_status=503, error_code="not_connected",
                    detail="Источник отключён", source_id=self.id,
                )
        return ResolveOutcome(
            ok=True,
            source_id=self.id,
            provider=self.label,
            fmt="flac",
            bit_depth=info["bits_per_sample"],
            sample_rate=info["sample_rate"],
            duration_ms=picked.duration_ms,
            version=picked.version,
            isrc_matched=bool(isrc and picked.isrc == isrc),
            track_key=picked.catalog_id,
            content_type="audio/flac",
            media_bytes=b"",
            media_path=picked.path,
            media_sha256=picked.sha256 if picked.large else info["media_sha256"],
            visibility=picked.visibility,
        )
