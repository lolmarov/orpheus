"""Tests for the streaming proxy URL guard and header hygiene."""
import unittest

import upstream


def fake_resolve(ip="93.184.216.34"):
    def resolve(host, port):
        return [(2, 1, 6, "", (ip, port))]
    return resolve


class UrlGuardTests(unittest.TestCase):
    def test_allowed_host_suffix_matches_subdomains_only(self):
        self.assertTrue(upstream.host_allowed("cdn-1.qobuz.com", ("qobuz.com",)))
        self.assertTrue(upstream.host_allowed("qobuz.com", (".qobuz.com",)))
        self.assertFalse(upstream.host_allowed("evilqobuz.com", ("qobuz.com",)))
        self.assertFalse(upstream.host_allowed("qobuz.com.evil.net", ("qobuz.com",)))
        self.assertFalse(upstream.host_allowed("qobuz.com", ()))

    def test_https_and_allowlisted_host_are_required(self):
        url = upstream.validate_url("https://cdn.qobuz.com/a.flac", ("qobuz.com",), resolve=fake_resolve())
        self.assertEqual(url, "https://cdn.qobuz.com/a.flac")
        with self.assertRaises(upstream.UpstreamError):
            upstream.validate_url("http://cdn.qobuz.com/a.flac", ("qobuz.com",), resolve=fake_resolve())
        with self.assertRaises(upstream.UpstreamError):
            upstream.validate_url("https://cdn.tidal.com/a.flac", ("qobuz.com",), resolve=fake_resolve())

    def test_private_and_loopback_addresses_are_rejected(self):
        for ip in ("127.0.0.1", "10.0.0.5", "169.254.1.1", "192.168.1.7", "0.0.0.0", "::1"):
            with self.assertRaises(upstream.UpstreamError):
                upstream.validate_url("https://cdn.qobuz.com/a.flac", ("qobuz.com",),
                                      resolve=fake_resolve(ip))

    def test_userinfo_in_url_is_rejected(self):
        with self.assertRaises(upstream.UpstreamError):
            upstream.validate_url("https://user:pass@cdn.qobuz.com/a.flac", ("qobuz.com",),
                                  resolve=fake_resolve())

    def test_only_single_byte_range_is_forwarded(self):
        self.assertEqual(upstream.normalize_range("bytes=0-1023"), "bytes=0-1023")
        self.assertEqual(upstream.normalize_range("bytes=100-"), "bytes=100-")
        self.assertEqual(upstream.normalize_range("bytes=0-1,4-5"), "")
        self.assertEqual(upstream.normalize_range("bytes=0-10\r\nX: y"), "")
        self.assertEqual(upstream.normalize_range("items=0-10"), "")
        self.assertEqual(upstream.normalize_range(None), "")

    def test_client_headers_cannot_reach_the_upstream(self):
        cleaned = upstream.clean_upstream_headers({
            "Cookie": "secret=1",
            "Authorization": "Bearer x",
            "Host": "evil",
            "Accept-Encoding": "gzip",
            "User-Agent": "Orpheus/1.0",
            "X-Provider-Token": "abc",
        })
        self.assertEqual(cleaned, {"User-Agent": "Orpheus/1.0", "X-Provider-Token": "abc"})

    def test_header_injection_is_dropped(self):
        cleaned = upstream.clean_upstream_headers({
            "X-Bad": "value\r\nInjected: 1",
            "X-Also-Bad": "v",
            "X-Bad:Name": "v",
        })
        self.assertEqual(cleaned, {"X-Also-Bad": "v"})


if __name__ == "__main__":
    unittest.main()
