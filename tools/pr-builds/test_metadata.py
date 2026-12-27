import hashlib
import pathlib
import tempfile
import unittest

from metadata import make_metadata

REPO = "nadimakhtar97/bikepart"
HEAD = "a" * 40
BASE = "b" * 40
MERGE = "c" * 40
CERT = "d" * 64
BADGING = "package: name='com.nadim.bikepart.debug' versionCode='1' versionName='1.0-pr-251-cccccccccccc'\nsdkVersion:'33'\n"


def event():
    return {"number": 251, "pull_request": {
        "number": 251, "head": {"sha": HEAD, "repo": {"full_name": REPO}},
        "base": {"sha": BASE, "ref": "develop", "repo": {"full_name": REPO}}
    }}


class PrBuildMetadataTest(unittest.TestCase):
    def test_labels_the_tested_merge_not_just_the_pr_head(self):
        with tempfile.TemporaryDirectory() as d:
            apk = pathlib.Path(d) / "app-debug.apk"
            apk.write_bytes(b"fixture")
            result = make_metadata(event(), MERGE, MERGE, 123, 2, apk, BADGING, CERT)
            self.assertEqual(result["pullRequest"], 251)
            self.assertEqual(result["headSha"], HEAD)
            self.assertEqual(result["baseSha"], BASE)
            self.assertEqual(result["testedMergeSha"], MERGE)
            self.assertEqual(result["runId"], 123)
            self.assertEqual(result["runAttempt"], 2)
            self.assertEqual(result["apkFileName"], apk.name)
            self.assertEqual(result["packageId"], "com.nadim.bikepart.debug")
            self.assertEqual(result["versionCode"], 1)
            self.assertEqual(result["versionName"], "1.0-pr-251-cccccccccccc")
            self.assertEqual(result["sizeBytes"], 7)
            self.assertEqual(result["sha256"], hashlib.sha256(b"fixture").hexdigest())
            self.assertEqual(result["signerSha256"], CERT)

    def test_fails_closed_for_fork_wrong_target_wrong_binary_and_wrong_checkout(self):
        with tempfile.TemporaryDirectory() as d:
            apk = pathlib.Path(d) / "app-debug.apk"
            apk.write_bytes(b"fixture")
            fork = event()
            fork["pull_request"]["head"]["repo"]["full_name"] = "contributor/bikepart"
            target = event()
            target["pull_request"]["base"]["ref"] = "main"
            cases = [
                (fork, MERGE, MERGE, BADGING, CERT),
                (target, MERGE, MERGE, BADGING, CERT),
                (event(), MERGE, HEAD, BADGING, CERT),
                (event(), MERGE, MERGE, BADGING.replace(".debug", ""), CERT),
                (event(), MERGE, MERGE, BADGING, "not-a-certificate"),
                (event(), MERGE, MERGE, BADGING.replace("cccccccccccc", "aaaaaaaaaaaa"), CERT),
            ]
            for e, expected, checked_out, badging, signer in cases:
                with self.subTest(event=e, checked_out=checked_out, badging=badging):
                    with self.assertRaises(ValueError):
                        make_metadata(e, expected, checked_out, 123, 2, apk, badging, signer)


if __name__ == "__main__":
    unittest.main()
