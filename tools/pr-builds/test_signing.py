import hashlib
import pathlib
import tempfile
import unittest

from check_signing import validate
from metadata import REPOSITORY, PACKAGE


class SigningGateTest(unittest.TestCase):
    def test_revalidates_exact_current_pr_version_and_binary(self):
        with tempfile.TemporaryDirectory() as d:
            apk = pathlib.Path(d) / "app-debug.apk"
            apk.write_bytes(b"synthetic fixture")
            head, base, merge = "a" * 40, "b" * 40, "c" * 40
            branch = {"sha": head, "repo": {"full_name": REPOSITORY}}
            target = {"sha": base, "ref": "develop", "repo": {"full_name": REPOSITORY}}
            pr = {"number": 252, "state": "open", "head": branch, "base": target, "merge_commit_sha": merge}
            run = {"id": 42, "event": "pull_request", "status": "completed", "conclusion": "success",
                   "path": ".github/workflows/pr-checks.yml", "head_sha": head,
                   "head_repository": {"full_name": REPOSITORY}, "run_attempt": 1, "run_number": 3,
                   "pull_requests": [{"number": 252, "head": branch, "base": target}]}
            manifest = {"formatVersion": 1, "channel": "pr-test-manual", "pullRequest": 252,
                        "headSha": head, "baseSha": base, "testedMergeSha": merge,
                        "runId": 42, "runAttempt": 1, "packageId": PACKAGE, "apkFileName": apk.name,
                        "versionCode": 301, "versionName": "1.0-pr-252-cccccccccccc", "minSdk": 33,
                        "sizeBytes": apk.stat().st_size, "sha256": hashlib.sha256(apk.read_bytes()).hexdigest()}
            badging = f"package: name='{PACKAGE}' versionCode='301' versionName='1.0-pr-252-cccccccccccc'\nsdkVersion:'33'"
            validate(run, pr, manifest, apk, badging)
            for bad_run in (dict(run, conclusion="failure"), dict(run, head_sha=base),
                            dict(run, run_number=2), dict(run, run_number=21_000_000), dict(run, run_attempt=100), dict(run, path=".github/workflows/other.yml"),
                            dict(run, display_title="Ignored label activity")):
                with self.assertRaises(AssertionError):
                    validate(bad_run, pr, manifest, apk, badging)
            with self.assertRaises(AssertionError):
                validate(run, dict(pr, merge_commit_sha=base), manifest, apk, badging)
            with self.assertRaises(AssertionError):
                validate(run, pr, dict(manifest, sha256="d" * 64), apk, badging)
            with self.assertRaises(AssertionError):
                validate(run, pr, manifest, apk, badging.replace(PACKAGE, "com.nadim.bikepart"))
