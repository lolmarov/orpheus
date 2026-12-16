"""Unit tests for account.configure. All I/O is replaced by fakes."""

import unittest

import account


VALID = "A1_-" + "a" * 36
OLD = "B" * 20


class Fakes:
    """In-memory collaborators that also record call order."""

    def __init__(self, old=None, valid=True, validation_error=None, restart_failures=0):
        self.old = old
        self.valid = valid
        self.validation_error = validation_error
        self.restart_failures = restart_failures
        self.events = []
        self.read_calls = 0
        self.validate_calls = []
        self.writes = []
        self.restarts = 0

    def read(self):
        self.read_calls += 1
        self.events.append(("read",))
        return self.old

    def validate(self, token):
        self.validate_calls.append(token)
        self.events.append(("validate", token))
        if self.validation_error is not None:
            raise self.validation_error
        return self.valid

    def write(self, token):
        self.writes.append(token)
        self.old = token
        self.events.append(("write", token))

    def restart(self):
        self.restarts += 1
        self.events.append(("restart",))
        if self.restarts <= self.restart_failures:
            raise RuntimeError("restart failed")

    def assert_no_mutation(self, case):
        case.assertEqual(self.writes, [])
        case.assertEqual(self.restarts, 0)


class StatusTests(unittest.TestCase):
    def test_empty_status_does_not_mutate(self):
        fakes = Fakes(old=None)
        self.assertEqual(account.configure(None, fakes.validate, fakes.read, fakes.write, fakes.restart), "EMPTY")
        fakes.assert_no_mutation(self)

    def test_ready_status_does_not_mutate(self):
        fakes = Fakes(old=VALID)
        self.assertEqual(account.configure(None, fakes.validate, fakes.read, fakes.write, fakes.restart), "READY")
        fakes.assert_no_mutation(self)

    def test_invalid_status_does_not_mutate(self):
        fakes = Fakes(old=VALID, valid=False)
        self.assertEqual(account.configure(None, fakes.validate, fakes.read, fakes.write, fakes.restart), "INVALID")
        fakes.assert_no_mutation(self)

    def test_malformed_saved_token_is_invalid_without_mutation(self):
        fakes = Fakes(old="x" * 19)
        self.assertEqual(account.configure(None, fakes.validate, fakes.read, fakes.write, fakes.restart), "INVALID")
        fakes.assert_no_mutation(self)

    def test_offline_status_does_not_mutate(self):
        fakes = Fakes(old=VALID, validation_error=OSError("offline"))
        self.assertEqual(account.configure(None, fakes.validate, fakes.read, fakes.write, fakes.restart), "OFFLINE")
        fakes.assert_no_mutation(self)


class ConfigureTests(unittest.TestCase):
    def test_valid_format_boundaries_and_characters_are_accepted(self):
        tokens = [
            "a" * 20,
            "Z" * 128,
            "A0_-" + "b" * 16,
            "_" * 20,
            "-" * 20,
        ]
        for token in tokens:
            with self.subTest(token=token):
                fakes = Fakes(old=None)
                self.assertEqual(
                    account.configure(token, fakes.validate, fakes.read, fakes.write, fakes.restart),
                    "READY",
                )
                self.assertEqual(fakes.writes, [token])
                self.assertEqual(fakes.restarts, 1)

    def test_malformed_tokens_are_invalid_without_mutation(self):
        tokens = [
            "",
            "a" * 19,
            "a" * 129,
            "a" * 19 + "!",
            "a" * 19 + ".",
            "a" * 19 + " ",
            "a" * 19 + "\u00e9",
            "\u0430" * 20,
        ]
        for token in tokens:
            with self.subTest(token=token):
                fakes = Fakes(old=OLD)
                self.assertEqual(
                    account.configure(token, fakes.validate, fakes.read, fakes.write, fakes.restart),
                    "INVALID",
                )
                fakes.assert_no_mutation(self)

    def test_rejected_token_is_invalid_without_mutation(self):
        fakes = Fakes(old=OLD, valid=False)
        self.assertEqual(
            account.configure(VALID, fakes.validate, fakes.read, fakes.write, fakes.restart),
            "INVALID",
        )
        fakes.assert_no_mutation(self)

    def test_validation_failure_is_offline_without_mutation(self):
        fakes = Fakes(old=OLD, validation_error=OSError("offline"))
        self.assertEqual(
            account.configure(VALID, fakes.validate, fakes.read, fakes.write, fakes.restart),
            "OFFLINE",
        )
        fakes.assert_no_mutation(self)

    def test_success_validates_before_saving_then_restarts(self):
        fakes = Fakes(old=OLD)
        self.assertEqual(
            account.configure(VALID, fakes.validate, fakes.read, fakes.write, fakes.restart),
            "READY",
        )
        self.assertEqual(fakes.validate_calls, [VALID])
        self.assertEqual(fakes.writes, [VALID])
        self.assertEqual(fakes.restarts, 1)
        operations = [event[0] for event in fakes.events]
        self.assertLess(operations.index("validate"), operations.index("write"))
        self.assertLess(operations.index("write"), operations.index("restart"))

    def test_second_restart_failure_is_reported_without_exposing_credentials(self):
        fakes = Fakes(old=OLD, restart_failures=2)
        self.assertEqual(
            account.configure(VALID, fakes.validate, fakes.read, fakes.write, fakes.restart),
            "ROLLBACK_RESTART_FAILED",
        )
        self.assertEqual(fakes.writes, [VALID, OLD])
        self.assertEqual(fakes.restarts, 2)

    def test_restart_failure_returns_error_and_restores_previous_token(self):
        for old in (None, OLD):
            with self.subTest(old=old):
                fakes = Fakes(old=old, restart_failures=1)
                self.assertEqual(
                    account.configure(VALID, fakes.validate, fakes.read, fakes.write, fakes.restart),
                    "ERROR",
                )
                self.assertEqual(fakes.writes, [VALID, old])
                self.assertEqual(fakes.restarts, 2)


if __name__ == "__main__":
    unittest.main()
