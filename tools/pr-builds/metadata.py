"""Inspect the exact Debug APK built from a same-repository PR merge ref (not a release)."""
import argparse
import hashlib
import json
import pathlib
import re
import subprocess

REPOSITORY = "nadimakhtar97/bikepart"
PACKAGE = "com.nadim.bikepart.debug"


def sha(value, length):
    if not isinstance(value, str) or not re.fullmatch(r"[0-9a-f]{%d}" % length, value):
        raise ValueError("Invalid build identity")
    return value


def positive_number(value):
    if type(value) is not int or value <= 0:
        raise ValueError("Invalid build number")
    return value


def make_metadata(event, expected_merge, checked_out, run_id, attempt, apk, badging, signer):
    pr = event["pull_request"]
    number = positive_number(event["number"])
    if pr["number"] != number or pr["head"]["repo"]["full_name"] != REPOSITORY or \
            pr["base"]["repo"]["full_name"] != REPOSITORY or pr["base"]["ref"] != "develop":
        raise ValueError("Only same-repository PRs to develop can produce test APKs")
    head = sha(pr["head"]["sha"], 40)
    base = sha(pr["base"]["sha"], 40)
    tested = sha(expected_merge, 40)
    if checked_out != tested or tested in (head, base):
        raise ValueError("Expected the exact checked-out PR merge commit")
    match = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'", badging, re.M)
    minimum = re.search(r"^sdkVersion:'([0-9]+)'", badging, re.M)
    if not match or not minimum or match.group(1) != PACKAGE or match.group(3) != f"1.0-pr-{number}-{tested[:12]}":
        raise ValueError("Unexpected Debug APK identity")
    if apk.name != "app-debug.apk" or apk.stat().st_size <= 0:
        raise ValueError("Expected the Debug APK file")
    with apk.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    return {
        "formatVersion": 1,
        "channel": "pr-test-manual",
        "packageId": PACKAGE,
        "pullRequest": number,
        "headSha": head,
        "baseSha": base,
        "testedMergeSha": tested,
        "runId": positive_number(run_id),
        "runAttempt": positive_number(attempt),
        "apkFileName": apk.name,
        "versionCode": positive_number(int(match.group(2))),
        "versionName": match.group(3),
        "minSdk": positive_number(int(minimum.group(1))),
        "sizeBytes": apk.stat().st_size,
        "sha256": digest,
        "signerSha256": sha(signer, 64),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("event", type=pathlib.Path)
    parser.add_argument("expected_merge")
    parser.add_argument("checked_out")
    parser.add_argument("run_id", type=int)
    parser.add_argument("attempt", type=int)
    parser.add_argument("apk", type=pathlib.Path)
    parser.add_argument("aapt")
    parser.add_argument("apksigner")
    parser.add_argument("output", type=pathlib.Path)
    args = parser.parse_args()
    badging = subprocess.check_output([args.aapt, "dump", "badging", str(args.apk)], text=True)
    # SDK apksig's structured verifier avoids parsing variable CLI certificate labels.
    jar = pathlib.Path(args.apksigner).resolve().parent / "lib" / "apksigner.jar"
    source = pathlib.Path(__file__).with_name("VerifiedSigner.java")
    signer = sha(subprocess.check_output(
        ["java", "--class-path", str(jar), str(source), str(args.apk)], text=True).strip(), 64)
    event = json.loads(args.event.read_text(encoding="utf-8"))
    data = make_metadata(event, args.expected_merge, args.checked_out, args.run_id, args.attempt,
                         args.apk, badging, signer)
    args.output.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
