import unittest

from app import create_app
from test_app import Clock, FakeUpstream, call, popularity_responder, mbid


class SessionTest(unittest.TestCase):
    def setUp(self):
        self.clock = Clock()
        self.gateway = FakeUpstream(popularity_responder)
        self.app = create_app(set(), "", self.gateway, self.clock, auto_enroll=True)

    def enroll(self):
        status, data, headers = call(self.app, "POST", "/v1/session")
        self.assertTrue(status.startswith("200"))
        self.assertEqual(data["expires_in"], 3600)
        self.assertEqual(dict(headers)["Cache-Control"], "no-store")
        return "Bearer " + data["access_token"]

    def popularity(self, auth, i=1):
        return call(self.app, "POST", "/v1/popularity", {"recording_mbids":[mbid(i)]},auth=auth)[0][:3]

    def test_expiry(self):
        auth = self.enroll()
        self.assertEqual(self.popularity(auth), "200")
        self.clock.value += 3600
        self.assertEqual(self.popularity(auth), "401")
        self.assertEqual(len(self.gateway.calls), 1)

    def test_global_budget_and_cache(self):
        first, second = self.enroll(), self.enroll()
        self.assertNotEqual(first, second)
        for i in range(30):
            self.assertEqual(self.popularity(first, i), "200")
        self.assertEqual(self.popularity(first), "429")
        self.assertEqual(self.popularity(second), "200")
        self.assertEqual(self.popularity(second, 100), "429")
        self.assertEqual(len(self.gateway.calls), 30)
        self.clock.value += 61
        self.assertEqual(self.popularity(second, 100), "200")

    def test_rate(self):
        for _ in range(12):
            self.enroll()
        self.assertTrue(call(self.app,"POST","/v1/session")[0].startswith("429"))
        self.clock.value += 60
        self.enroll()

    def test_registration_closed(self):
        app=create_app(set())
        self.assertTrue(call(app,"POST","/v1/session")[0].startswith("401"))

    def test_no_client_supplied_secrets_or_url(self):
        auth=self.enroll()
        body={"recording_mbids":[mbid(1)],"token":"ignored"}
        self.assertTrue(call(self.app,"POST","/v1/popularity",body,auth=auth)[0].startswith("400"))
        self.assertEqual(self.gateway.calls,[])
