import json
from pathlib import Path
import sys
import tempfile
import types
import unittest
from unittest.mock import patch

from accounts import Accounts, IMPORT_TOOLS
from adapters import make_test_flac
import import_music


class ImportTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.library = self.root / "library"
        self.audio = make_test_flac()
        self.row = dict(track_id="12345", title="Generated", artist="Test", version="",
                        allow_download=True, isrc="USAAA1234567", duration_ms=500)

    def run_job(self, provider, client):
        key = provider + "_account"
        job = dict(provider=provider, account=key, tracks=[self.row], client=client)
        self.assertEqual(import_music.import_catalog(job, self.library), 1)
        config = self.root / "providers.json"
        config.write_text(json.dumps({"imports": {key: IMPORT_TOOLS[provider]}}))
        accounts = Accounts(self.root, config, self.library)
        source = accounts.items[key]
        summary = accounts.describe(source)
        self.assertEqual(summary["import_tool"], IMPORT_TOOLS[provider])
        self.assertTrue(summary["can_connect"])
        request = dict(isrc=self.row["isrc"], duration_ms=500)
        result = source.resolve(request)
        self.assertTrue(result.ok, result)
        self.assertEqual(Path(result.media_path).read_bytes(), self.audio)
        self.assertEqual(source.resolve(request, "public").http_status, 404)
        source.disconnect()
        self.assertFalse(source.resolve(request).ok)

    def test_tidekeeper_single_track(self):
        def run(args, **kw):
            self.assertEqual(args[0], "tidekeeper")
            self.assertEqual(args[-1], "https://tidal.com/browse/track/12345")
            self.assertEqual(args[args.index("-c") + 1], str(self.root))
            (Path(args[args.index("-o") + 1]) / "song.flac").write_bytes(self.audio)
        with patch("import_music.subprocess.run", side_effect=run):
            self.run_job("tidal", {"profile": str(self.root)})

    def test_qobuz_configured_client(self):
        cfg = dict(email="test", password="fixture", app_id="test", secrets=["fixture"])
        test = self

        class Client:
            def __init__(self, **kw):
                self.out = Path(kw["directory"])

            def initialize_client(self, *args):
                test.assertEqual(args, tuple(cfg.values()))

            def download_from_id(self, track, album):
                test.assertFalse(album)
                test.assertEqual(track, "12345")
                (self.out / "song.flac").write_bytes(test.audio)
        with patch.dict(sys.modules, {"qobuz_dl.core": types.SimpleNamespace(QobuzDL=Client)}):
            self.run_job("qobuz", cfg)

    def test_deezer_matches_task_and_file(self):
        (self.root / "song.flac").write_bytes(self.audio)
        queue = [{"id": 0, "state": "failed"},
                 {"id": 9, "state": "mission accomplished", "result": "[&#39;song.flac&#39;]"}]
        with patch("import_music._deezer_api", side_effect=[{"task_id": 9}, queue]) as api:
            self.run_job("deezer", dict(music_root=str(self.root), port=8787))
            self.assertEqual(api.call_args_list[0].args[2]["music_id"], 12345)
            self.assertEqual(api.call_args_list[1].args[1], "/queue")

    def test_reject_foreign_output_and_bad_input(self):
        queue = [dict(id=1, state="mission accomplished", result="['../bad.flac']")]
        with patch("import_music._deezer_api", side_effect=[{"task_id": 1}, queue]):
            with self.assertRaises(ValueError):
                import_music._deezer("12345", dict(music_root=str(self.root), port=8787))
        for changes in [dict(track_id="https://example.org"), dict(visibility="public"), dict(allow_download=False)]:
            with self.assertRaises(ValueError):
                import_music._entry(self.row | changes)

    def test_reject_mismatched_tool(self):
        path = self.root / "providers.json"
        path.write_text(json.dumps({"imports": {"tidal_account": "qobuz-dl"}}))
        with self.assertRaises(ValueError):
            Accounts(self.root, path, self.library)

    def test_corrupt_and_wrong_duration_keep_previous_manifest(self):
        source = self.root / "track.flac"
        job = dict(provider="qobuz", account="qobuz_account", tracks=[self.row], client={})
        with patch("import_music._fetch", return_value=source):
            source.write_bytes(self.audio)
            import_music.import_catalog(job, self.library)
            index = self.library / "imports/qobuz/qobuz_account/index.json"
            previous = index.read_bytes()
            for audio, duration in [(b"not audio", 500), (self.audio, 1600)]:
                self.row["duration_ms"] = duration
                source.write_bytes(audio)
                with self.assertRaises(ValueError):
                    import_music.import_catalog(job, self.library)
                self.assertEqual(previous, index.read_bytes())
