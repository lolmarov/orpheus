"""Tests for the generated FLAC test fixture and the owner-authorized LibraryAdapter."""
import hashlib
import json
import os
import tempfile
import unittest
from pathlib import Path

from adapters import (
    MAX_LIBRARY_ENTRIES,
    LibraryAdapter,
    TEST_FLAC_DURATION_MS,
    TestSourceAdapter,
    make_synthetic_flac,
    make_test_flac,
    validate_flac_bytes,
)

MEDIA = make_test_flac()


def _insert_padding(data, padding_bytes):
    """Insert a PADDING metadata block after STREAMINFO, clearing the old last-block bit."""
    # STREAMINFO spans the 4-byte marker, its 4-byte block header and a 34-byte body.
    frames_start = 4 + 4 + 34
    if data[:4] != b"fLaC" or data[4] & 0x7F != 0 or data[5:8] != (34).to_bytes(3, "big"):
        raise AssertionError("fixture is not a FLAC stream with STREAMINFO first")
    first = bytes([data[4] & 0x7F]) + data[5:frames_start]
    # Last-block flag + PADDING (type 1) + 3-byte big-endian length + zeroed body.
    padding = bytes([0x80 | 1]) + padding_bytes.to_bytes(3, "big") + b"\x00" * padding_bytes
    return data[:4] + first + padding + data[frames_start:]


def _walk_metadata(data):
    """Yield (block_type, last, length, body_offset) for each metadata block in order."""
    pos = 4
    while True:
        header = data[pos]
        last = bool(header & 0x80)
        block_type = header & 0x7F
        length = int.from_bytes(data[pos + 1:pos + 4], "big")
        yield block_type, last, length, pos + 4
        pos += 4 + length
        if last:
            return


def _corrupt_last_frame_crc16(data):
    corrupt = bytearray(data)
    corrupt[-1] ^= 0xFF
    return bytes(corrupt)


def _break_first_frame_sync(data):
    """Break the first audio frame sync right after the metadata chain, keeping the file size."""
    frames_start = next(position + length for _, last, length, position in _walk_metadata(data) if last)
    assert data[frames_start] == 0xFF and data[frames_start + 1] & 0xFE == 0xF8
    broken = bytearray(data)
    broken[frames_start:frames_start + 2] = b"\x00\x00"
    return bytes(broken)


# Large FLAC: the fixture (>10 KiB) followed by 300 KiB of zero PADDING, so the file
# exceeds the 256 KiB adapter limit and drives the streaming SHA-256 path.
LARGE_MEDIA = _insert_padding(MEDIA, 300 * 1024)
LARGE_MEDIA_SHA256 = hashlib.sha256(LARGE_MEDIA).hexdigest()


def _entry(
    file="track.flac",
    isrc="US-ABC-12-34567",
    catalog_id="lib:1",
    title="Local Track",
    artist="Owner Artist",
    version="",
    duration_ms=500,
    allow_download=True,
    sha256=None,
):
    entry = {
        "file": file,
        "isrc": isrc,
        "catalog_id": catalog_id,
        "title": title,
        "artist": artist,
        "version": version,
        "duration_ms": duration_ms,
        "allow_download": allow_download,
    }
    if sha256 is not None:
        entry["sha256"] = sha256
    return entry


def _query(
    catalog_id="lib:1",
    isrc="",
    title="",
    artist="",
    version="",
    duration_ms=500,
    quality="hi-res",
):
    return {
        "catalog_id": catalog_id,
        "isrc": isrc,
        "title": title,
        "artist": artist,
        "version": version,
        "duration_ms": duration_ms,
        "quality": quality,
    }


class MediaTestCase(unittest.TestCase):
    def setUp(self):
        self._tempdir = tempfile.TemporaryDirectory(prefix="orpheus_media_test_")
        self.addCleanup(self._tempdir.cleanup)
        self.tmpdir = Path(self._tempdir.name)
        self.root = self.tmpdir / "library"
        self.root.mkdir()

    def write_file(self, relative, data):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        return path

    def write_manifest(self, entries):
        (self.root / "index.json").write_text(json.dumps(entries), encoding="utf-8")

    def make_adapter(self, source_id="library", label="Local Library", state_path=None):
        return LibraryAdapter(source_id, label, self.root, state_path=state_path)


class TestSourceFixtureTests(MediaTestCase):
    def test_generated_flac_is_real_sized_stereo_16bit_44khz_with_honest_duration(self):
        data = make_test_flac()
        self.assertGreater(len(data), 10 * 1024)
        self.assertGreater(len(data), len(make_synthetic_flac()))
        self.assertTrue(data.startswith(b"fLaC"))
        info = validate_flac_bytes(data)
        self.assertEqual(info["channels"], 2)
        self.assertEqual(info["bits_per_sample"], 16)
        self.assertEqual(info["sample_rate"], 44100)
        self.assertEqual(info["total_samples"], 22050)
        self.assertAlmostEqual(info["duration_ms"], 500.0, places=6)
        self.assertEqual(info["duration_ms"], TEST_FLAC_DURATION_MS)
        self.assertGreater(info["frames"], 0)

    def test_frame_crc_and_synthetic_header_are_validated(self):
        data = bytearray(make_test_flac())
        # Flip a sample bit inside the first frame; CRC16 must reject it.
        data[200] ^= 0x01
        with self.assertRaises(ValueError):
            validate_flac_bytes(bytes(data))
        with self.assertRaises(ValueError):
            validate_flac_bytes(make_synthetic_flac())

    def test_test_source_marks_itself_as_test_and_serves_real_fixture(self):
        adapter = TestSourceAdapter()
        self.assertTrue(adapter.status()["is_test"])
        self.assertEqual(adapter.status()["label"], "Test Source")
        outcome = adapter.resolve(
            _query(
                catalog_id="test:track-1",
                isrc="USTEST0000001",
                title="Orpheus Signal",
                artist="Test Artist",
                version="",
                duration_ms=180000,
            )
        )
        self.assertTrue(outcome.ok, outcome)
        self.assertIsNone(outcome.media_path)
        self.assertGreater(len(outcome.media_bytes), 10 * 1024)
        info = validate_flac_bytes(outcome.media_bytes)
        self.assertEqual((info["channels"], info["bits_per_sample"], info["sample_rate"]), (2, 16, 44100))
        self.assertAlmostEqual(info["duration_ms"], 500.0, places=6)
        # Existing synthetic metadata contract is intentionally preserved.
        self.assertEqual((outcome.bit_depth, outcome.sample_rate, outcome.duration_ms), (24, 96000, 180000))


class LargeMediaFixtureTests(MediaTestCase):
    def test_large_fixture_exceeds_small_limit_and_has_valid_flac_metadata_with_padding(self):
        self.assertGreater(len(LARGE_MEDIA), 256 * 1024)
        self.assertEqual(LARGE_MEDIA_SHA256, hashlib.sha256(LARGE_MEDIA).hexdigest())
        blocks = list(_walk_metadata(LARGE_MEDIA))
        self.assertEqual([b[0] for b in blocks], [0, 1])
        self.assertFalse(blocks[0][1])
        self.assertTrue(blocks[1][1])
        # The 300 KiB PADDING block sits between STREAMINFO and the original frames.
        self.assertEqual(blocks[1][2], 300 * 1024)
        frames_start = blocks[1][3] + blocks[1][2]
        self.assertEqual(LARGE_MEDIA[frames_start:], MEDIA[blocks[0][3] + 34:])
        info = validate_flac_bytes(LARGE_MEDIA)
        self.assertEqual((info["channels"], info["bits_per_sample"], info["sample_rate"]), (2, 16, 44100))
        self.assertEqual(info["duration_ms"], TEST_FLAC_DURATION_MS)


class LibraryAdapterPositiveTests(MediaTestCase):
    def setUp(self):
        super().setUp()
        self.data = make_test_flac()
        self.track = self.write_file("track.flac", self.data)
        self.write_manifest([_entry()])
        self.state = self.tmpdir / "state" / "library.json"

    def test_status_connected_only_with_usable_catalog_and_no_path_leak(self):
        adapter = self.make_adapter(state_path=self.state)
        status = adapter.status()
        self.assertEqual(status["state"], "connected")
        self.assertEqual(status["capabilities"], ["flac"])
        dumped = json.dumps(status)
        self.assertNotIn(str(self.root), dumped)
        self.assertNotIn("track.flac", dumped)
        self.assertNotIn(str(self.tmpdir), dumped)
        check = adapter.check()
        self.assertTrue(check["ok"])
        self.assertTrue(check["catalog_ok"])
        self.assertTrue(check["file_check_ok"])

    def test_positive_catalog_id_and_normalized_isrc_matches_return_verified_path(self):
        adapter = self.make_adapter()
        by_id = adapter.resolve(_query(catalog_id="lib:1"))
        self.assertTrue(by_id.ok, by_id)
        self.assertEqual(by_id.fmt, "flac")
        self.assertEqual(by_id.bit_depth, 16)
        self.assertEqual(by_id.sample_rate, 44100)
        self.assertEqual(by_id.duration_ms, 500)
        self.assertEqual(by_id.media_bytes, b"")
        self.assertIsInstance(by_id.media_path, Path)
        self.assertEqual(by_id.media_path.read_bytes(), self.data)
        self.assertFalse(by_id.isrc_matched)

        by_isrc = adapter.resolve(_query(catalog_id="", isrc="us-abc-12-34567"))
        self.assertTrue(by_isrc.ok, by_isrc)
        self.assertTrue(by_isrc.isrc_matched)
        self.assertEqual(by_isrc.track_key, "lib:1")
        self.assertTrue(by_isrc.media_path.samefile(self.track))

    def test_negative_matches_are_rejected_and_never_title_only(self):
        adapter = self.make_adapter()
        nonexistent = adapter.resolve(_query(catalog_id="lib:missing"))
        self.assertFalse(nonexistent.ok)
        self.assertEqual(nonexistent.error_code, "not_found")
        self.assertEqual(nonexistent.media_path, None)

        title_only = adapter.resolve(
            _query(catalog_id="", isrc="", title="Local Track", artist="Owner Artist")
        )
        self.assertFalse(title_only.ok)
        self.assertEqual(title_only.error_code, "not_found")

        wrong_isrc = adapter.resolve(_query(catalog_id="", isrc="US-ABC-12-99999"))
        self.assertFalse(wrong_isrc.ok)
        self.assertEqual(wrong_isrc.error_code, "not_found")

        empty_isrc = adapter.resolve(_query(catalog_id="", isrc="---"))
        self.assertFalse(empty_isrc.ok)
        self.assertEqual(empty_isrc.error_code, "not_found")

        wrong_version = adapter.resolve(_query(catalog_id="lib:1", version="Live"))
        self.assertFalse(wrong_version.ok)
        self.assertEqual(wrong_version.error_code, "version_mismatch")

        wrong_duration = adapter.resolve(_query(catalog_id="lib:1", duration_ms=200000))
        self.assertFalse(wrong_duration.ok)
        self.assertEqual(wrong_duration.error_code, "version_mismatch")

        lossy = adapter.resolve(_query(catalog_id="lib:1", quality="small"))
        self.assertFalse(lossy.ok)
        self.assertEqual(lossy.error_code, "quality_unavailable")

    def test_explicit_mismatched_isrc_is_never_overridden_by_catalog_id(self):
        # lib:1 carries US-ABC-12-34567; the query names a different, existing track.
        self.write_file("live.flac", self.data)
        self.write_manifest([
            _entry(),
            _entry(file="live.flac", catalog_id="lib:2", isrc="US-ABC-12-34568"),
        ])
        adapter = self.make_adapter()
        for extra_isrc in ("US-ABC-12-34568", "us-abc-12-34568", "US-ABC-12-99999"):
            outcome = adapter.resolve(_query(catalog_id="lib:1", isrc=extra_isrc))
            self.assertFalse(outcome.ok, extra_isrc)
            self.assertEqual(outcome.error_code, "isrc_mismatch", extra_isrc)
            self.assertEqual(outcome.http_status, 422)
            self.assertIsNone(outcome.media_path)
        # The matching explicit pairing still resolves, including via the other id.
        matched = adapter.resolve(_query(catalog_id="lib:2", isrc="US-ABC-12-34568"))
        self.assertTrue(matched.ok, matched)
        self.assertTrue(matched.isrc_matched)
        self.assertEqual(matched.track_key, "lib:2")
        matched_again = adapter.resolve(_query(catalog_id="lib:1", isrc="us-abc-12-34567"))
        self.assertTrue(matched_again.ok, matched_again)
        self.assertTrue(matched_again.isrc_matched)
        self.assertEqual(matched_again.track_key, "lib:1")

    def test_version_and_duration_remain_strict_with_and_without_catalog_id(self):
        self.write_file("live.flac", self.data)
        self.write_manifest([
            _entry(version="Remastered", duration_ms=498),
            _entry(file="live.flac", catalog_id="lib:2", isrc="US-ABC-12-34568", version="", duration_ms=650),
        ])
        adapter = self.make_adapter()
        exact = adapter.resolve(_query(catalog_id="lib:1", version="Remastered", duration_ms=498))
        self.assertTrue(exact.ok, exact)
        self.assertEqual((exact.version, exact.duration_ms), ("Remastered", 498))

        for query in (
            _query(catalog_id="", isrc="US-ABC-12-34567", version="Remastered", duration_ms=650),
            _query(catalog_id="", isrc="US-ABC-12-34567", version="", duration_ms=498),
            _query(catalog_id="lib:1", version="remastered", duration_ms=498),
            _query(catalog_id="lib:2", version="Remastered", duration_ms=498),
        ):
            outcome = adapter.resolve(query)
            self.assertFalse(outcome.ok, query)
            self.assertEqual(outcome.error_code, "version_mismatch", query)
            self.assertEqual(outcome.http_status, 422)
            self.assertIsNone(outcome.media_path)

        empty_duration = adapter.resolve(_query(catalog_id="lib:2", version="", duration_ms=0))
        self.assertFalse(empty_duration.ok)
        self.assertEqual(empty_duration.error_code, "version_mismatch")

    def test_allow_download_false_is_denied_by_default(self):
        self.write_file("forbidden.flac", self.data)
        self.write_manifest([
            _entry(),
            _entry(file="forbidden.flac", catalog_id="lib:forbidden", isrc="US-ABC-12-34568", allow_download=False),
        ])
        adapter = self.make_adapter()
        self.assertEqual(adapter.status()["state"], "connected")
        denied = adapter.resolve(_query(catalog_id="lib:forbidden", duration_ms=500))
        self.assertFalse(denied.ok)
        self.assertEqual(denied.error_code, "download_forbidden")
        self.assertIsNone(denied.media_path)

        self.write_manifest([
            _entry(catalog_id="lib:only-denied", isrc="US-ABC-12-34568", allow_download=False)
        ])
        only_denied = self.make_adapter()
        status = only_denied.status()
        self.assertNotEqual(status["state"], "connected")
        self.assertEqual(status["capabilities"], [])


class LibraryAdapterSecurityTests(MediaTestCase):
    def setUp(self):
        super().setUp()
        self.data = make_test_flac()

    def assert_catalog_unusable(self, adapter, query):
        status = adapter.status()
        self.assertNotEqual(status["state"], "connected")
        self.assertEqual(status["capabilities"], [])
        self.assertNotIn(str(self.root), json.dumps(status))
        self.assertFalse(adapter.check()["ok"])
        outcome = adapter.resolve(query)
        self.assertFalse(outcome.ok)
        self.assertIsNone(outcome.media_path)

    def test_missing_or_synthetic_header_manifest_is_unusable(self):
        adapter = self.make_adapter()
        self.assert_catalog_unusable(adapter, _query())

        self.write_file("header.flac", make_synthetic_flac())
        self.write_manifest([_entry(file="header.flac")])
        self.assert_catalog_unusable(self.make_adapter(), _query())

    def test_invalid_flac_framing_and_duration_mismatch_are_rejected(self):
        corrupt = bytearray(self.data)
        corrupt[200] ^= 0x01
        self.write_file("corrupt.flac", bytes(corrupt))
        self.write_manifest([_entry(file="corrupt.flac")])
        self.assert_catalog_unusable(self.make_adapter(), _query())

        self.write_file("track.flac", self.data)
        self.write_manifest([_entry(file="track.flac", duration_ms=9000)])
        self.assert_catalog_unusable(self.make_adapter(), _query(duration_ms=9000))

    def test_traversal_url_and_symlink_entries_are_denied(self):
        outside = self.tmpdir / "outside.flac"
        outside.write_bytes(self.data)

        self.write_manifest([_entry(file="../outside.flac")])
        self.assert_catalog_unusable(self.make_adapter(), _query())

        self.write_manifest([_entry(file="sub/../../outside.flac")])
        self.assert_catalog_unusable(self.make_adapter(), _query())

        url_entry = _entry()
        url_entry["url"] = "https://untrusted.example/audio.flac"
        self.write_manifest([url_entry])
        self.assert_catalog_unusable(self.make_adapter(), _query())

        link = self.root / "link.flac"
        try:
            os.symlink(outside, link)
        except (OSError, NotImplementedError):
            return
        self.write_manifest([_entry(file="link.flac")])
        self.assert_catalog_unusable(self.make_adapter(), _query())

    def test_entry_cap_and_invalid_manifest_fail_closed(self):
        self.write_manifest([_entry() for _ in range(MAX_LIBRARY_ENTRIES + 1)])
        self.assert_catalog_unusable(self.make_adapter(), _query())

        (self.root / "index.json").write_text('{"not": "an array"}', encoding="utf-8")
        self.assert_catalog_unusable(self.make_adapter(), _query())

        (self.root / "index.json").write_bytes(b"{not-json")
        self.assert_catalog_unusable(self.make_adapter(), _query())


class LibraryAdapterLargeMediaTests(MediaTestCase):
    """Files above the 256 KiB small-file limit must carry a manifest SHA-256 and are re-hashed."""

    def setUp(self):
        super().setUp()
        self.data = LARGE_MEDIA
        self.track = self.write_file("large.flac", self.data)

    def assert_unusable(self, adapter):
        status = adapter.status()
        self.assertNotEqual(status["state"], "connected")
        self.assertEqual(status["capabilities"], [])
        self.assertNotIn(str(self.root), json.dumps(status))
        self.assertFalse(adapter.check()["ok"])
        for query, status, code in (
            (_query(), 422, "invalid_media"),
            (_query(catalog_id="lib:missing", duration_ms=0), 503, "catalog_unavailable"),
        ):
            outcome = adapter.resolve(query)
            self.assertFalse(outcome.ok)
            self.assertEqual(outcome.http_status, status)
            self.assertEqual(outcome.error_code, code)
            self.assertIsNone(outcome.media_path)
            self.assertEqual(outcome.media_bytes, b"")

    def test_large_file_with_valid_digest_but_broken_first_frame_sync_is_unusable(self):
        # >256 KiB files are only metadata-inspected on status, so the digest matches while the
        # first frame sync (checked by that bounded inspection) is broken.
        broken = _break_first_frame_sync(self.data)
        self.assertEqual(len(broken), len(self.data))
        digest = hashlib.sha256(broken).hexdigest()
        self.write_file("large.flac", broken)
        self.write_manifest([_entry(file="large.flac", sha256=digest)])
        self.assert_unusable(self.make_adapter())

    def test_large_file_is_rejected_when_checksum_is_missing_or_malformed(self):
        self.assertGreater(self.track.stat().st_size, 256 * 1024)
        for bad in (None, "", "not-a-digest", "z" * 64, LARGE_MEDIA_SHA256[:-1], LARGE_MEDIA_SHA256 + "0"):
            with self.subTest(sha256=bad):
                entry = _entry(file="large.flac")
                if bad is not None:
                    entry["sha256"] = bad
                self.write_manifest([entry])
                self.assert_unusable(self.make_adapter())

    def test_large_file_with_padding_and_matching_checksum_resolves_verified_path(self):
        self.write_manifest([_entry(file="large.flac", sha256=LARGE_MEDIA_SHA256)])
        adapter = self.make_adapter()
        status = adapter.status()
        self.assertEqual(status["state"], "connected")
        self.assertEqual(status["capabilities"], ["flac"])
        self.assertTrue(adapter.check()["ok"])
        outcome = adapter.resolve(_query())
        self.assertTrue(outcome.ok, outcome)
        self.assertEqual(outcome.fmt, "flac")
        self.assertEqual((outcome.bit_depth, outcome.sample_rate), (16, 44100))
        self.assertEqual(outcome.duration_ms, 500)
        self.assertEqual(outcome.media_bytes, b"")
        self.assertIsInstance(outcome.media_path, Path)
        self.assertTrue(outcome.media_path.samefile(self.track))
        self.assertEqual(hashlib.sha256(outcome.media_path.read_bytes()).hexdigest(), LARGE_MEDIA_SHA256)

    def test_manifest_checksum_disagreeing_with_file_contents_fails_resolve(self):
        # Status only metadata-inspects large files; a syntactically valid but wrong digest is
        # accepted there and must be caught by the streaming SHA-256 re-hash at resolve.
        other_digest = hashlib.sha256(self.data[:-1] + b"\x00").hexdigest()
        self.assertNotEqual(other_digest, LARGE_MEDIA_SHA256)
        self.write_manifest([_entry(file="large.flac", sha256=other_digest)])
        adapter = self.make_adapter()
        self.assertEqual(adapter.status()["state"], "connected")
        self.assertTrue(adapter.check()["ok"])
        outcome = adapter.resolve(_query())
        self.assertFalse(outcome.ok)
        self.assertEqual(outcome.http_status, 422)
        self.assertEqual(outcome.error_code, "invalid_media")
        self.assertIsNone(outcome.media_path)
        self.assertEqual(outcome.media_bytes, b"")

        # Different frame content of identical size: the streaming hash must catch it too.
        tampered = _corrupt_last_frame_crc16(self.data)
        self.assertEqual(len(tampered), len(self.data))
        self.write_file("large.flac", tampered)
        outcome = self.make_adapter().resolve(_query())
        self.assertFalse(outcome.ok)
        self.assertEqual(outcome.http_status, 422)
        self.assertEqual(outcome.error_code, "invalid_media")
        self.assertIsNone(outcome.media_path)

        # A different valid export with its own digest is accepted.
        updated = _insert_padding(MEDIA, 301 * 1024)
        self.write_manifest([_entry(file="large.flac", sha256=hashlib.sha256(updated).hexdigest())])
        self.write_file("large.flac", updated)
        self.assertTrue(self.make_adapter().resolve(_query()).ok)

    def test_file_mutation_after_manifest_is_detected_at_resolve(self):
        self.write_manifest([_entry(file="large.flac", sha256=LARGE_MEDIA_SHA256)])
        adapter = self.make_adapter()
        first = adapter.resolve(_query())
        self.assertTrue(first.ok, first)
        self.assertEqual(first.media_path.read_bytes(), self.data)

        # Same-size, same-mtime-ns rewrite: only the SHA-256 re-hash can catch it.
        original = self.track.stat()
        mutated = bytearray(self.data)
        mutated[4096] ^= 0xFF
        self.write_file("large.flac", bytes(mutated))
        os.utime(self.track, ns=(original.st_atime_ns, original.st_mtime_ns))
        self.assertEqual(self.track.stat().st_size, len(self.data))
        self.assertEqual(self.track.stat().st_mtime_ns, original.st_mtime_ns)

        second = adapter.resolve(_query())
        self.assertFalse(second.ok)
        self.assertEqual(second.error_code, "invalid_media")
        self.assertIsNone(second.media_path)
        # A fresh adapter must also refuse the mutated file.
        self.assertFalse(self.make_adapter().resolve(_query()).ok)

        # Truncation to a still-valid prefix is rejected as invalid media.
        self.write_file("large.flac", self.data[: len(self.data) // 2])
        third = adapter.resolve(_query())
        self.assertFalse(third.ok)
        self.assertEqual(third.error_code, "invalid_media")

        # Restoring identical bytes restores resolution.
        self.write_file("large.flac", self.data)
        restored = self.make_adapter().resolve(_query())
        self.assertTrue(restored.ok, restored)
        self.assertEqual(hashlib.sha256(restored.media_path.read_bytes()).hexdigest(), LARGE_MEDIA_SHA256)

    def test_large_file_with_broken_frame_crc_is_unusable(self):
        # The audio payload is small despite padding. A matching digest cannot mask bad CRC.
        corrupted = _corrupt_last_frame_crc16(self.data)
        self.write_file("large.flac", corrupted)
        self.write_manifest([_entry(file="large.flac", sha256=hashlib.sha256(corrupted).hexdigest())])
        outcome = self.make_adapter().resolve(_query())
        self.assertFalse(outcome.ok)
        self.assertEqual(outcome.http_status, 422)
        self.assertEqual(outcome.error_code, "invalid_media")

        broken = _break_first_frame_sync(self.data)
        self.assertEqual(len(broken), len(self.data))
        self.write_file("large.flac", broken)
        self.write_manifest([_entry(file="large.flac", sha256=hashlib.sha256(broken).hexdigest())])
        self.assert_unusable(self.make_adapter())


class LibraryAdapterDisablePersistenceTests(MediaTestCase):
    def setUp(self):
        super().setUp()
        self.data = make_test_flac()
        self.write_file("track.flac", self.data)
        self.write_manifest([_entry()])
        self.state = self.tmpdir / "state" / "library.json"

    def snapshot_library(self):
        result = {}
        for path in sorted(self.root.rglob("*")):
            if path.is_file():
                result[str(path.relative_to(self.root))] = (
                    path.stat().st_size,
                    hashlib.sha256(path.read_bytes()).hexdigest(),
                )
        return result

    def test_owner_disconnect_enable_persists_outside_library_without_modifying_it(self):
        before = self.snapshot_library()
        adapter = self.make_adapter(state_path=self.state)
        self.assertEqual(adapter.status()["state"], "connected")

        disconnected = adapter.disconnect()
        self.assertEqual(disconnected["state"], "not_connected")
        self.assertEqual(disconnected["capabilities"], [])
        self.assertFalse(adapter.check()["ok"])
        blocked = adapter.resolve(_query())
        self.assertFalse(blocked.ok)
        self.assertEqual(blocked.error_code, "not_connected")
        self.assertTrue(self.state.exists())
        self.assertEqual(json.loads(self.state.read_text(encoding="utf-8")), {"disabled": True})

        restarted = self.make_adapter(state_path=self.state)
        self.assertEqual(restarted.status()["state"], "not_connected")
        self.assertEqual(restarted.status()["capabilities"], [])
        self.assertFalse(restarted.check()["ok"])
        self.assertFalse(restarted.resolve(_query()).ok)

        op_body, status_code = restarted.connect_start()
        self.assertEqual(status_code, 200)
        complete_body, complete_status = restarted.connect_complete(op_body["operation"]["op_id"], {})
        self.assertEqual(complete_status, 200)
        self.assertEqual(complete_body["source"]["state"], "connected")
        self.assertEqual(complete_body["source"]["capabilities"], ["flac"])
        self.assertTrue(restarted.resolve(_query()).ok)
        self.assertEqual(json.loads(self.state.read_text(encoding="utf-8")), {"disabled": False})

        restarted_again = self.make_adapter(state_path=self.state)
        self.assertEqual(restarted_again.status()["state"], "connected")
        self.assertEqual(self.snapshot_library(), before)

    def test_state_path_inside_library_is_rejected(self):
        with self.assertRaises(ValueError):
            LibraryAdapter("library", "Local Library", self.root, state_path=self.root / "state.json")


if __name__ == "__main__":
    unittest.main()
