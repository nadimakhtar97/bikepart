"""Trusted signing gate: validates checked metadata and inspected binary without executing PR code."""
import argparse
import hashlib
import json
import pathlib
import re
import subprocess

from metadata import REPOSITORY, PACKAGE, sha


def validate(run, pr, metadata, apk, badging):
    number = pr["number"]
    head = sha(pr["head"]["sha"], 40)
    base = sha(pr["base"]["sha"], 40)
    merge = sha(pr["merge_commit_sha"], 40)
    assert pr["state"] == "open" and pr["base"]["ref"] == "develop"
    assert pr["head"]["repo"]["full_name"] == pr["base"]["repo"]["full_name"] == REPOSITORY
    assert run["event"] == "pull_request" and run["status"] == "completed" and run["conclusion"] == "success"
    assert run["path"].split("@")[0] == ".github/workflows/pr-checks.yml"
    assert run.get("display_title") != "Ignored label activity"
    assert run["head_repository"]["full_name"] == REPOSITORY and run["head_sha"] == head
    assert any(x["number"] == number and x["head"]["sha"] == head and
               x["base"]["sha"] == base and x["base"]["ref"] == "develop" for x in run["pull_requests"])
    version = run["run_number"] * 100 + run["run_attempt"]
    assert 1 <= run["run_attempt"] < 100 and 2 <= version <= 2_100_000_000
    assert metadata["channel"] == "pr-test-manual" and metadata["formatVersion"] == 1
    assert metadata["headSha"] == head and metadata["baseSha"] == base and metadata["testedMergeSha"] == merge
    assert metadata["pullRequest"] == number and metadata["runId"] == run["id"] and metadata["runAttempt"] == run["run_attempt"]
    assert metadata["packageId"] == PACKAGE and metadata["apkFileName"] == "app-debug.apk"
    assert metadata["versionCode"] == version and metadata["sizeBytes"] == apk.stat().st_size
    assert 0 < metadata["sizeBytes"] <= 268_435_456
    with apk.open("rb") as f:
        assert metadata["sha256"] == hashlib.file_digest(f, "sha256").hexdigest()
    match = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'", badging, re.M)
    minimum = re.search(r"^sdkVersion:'([0-9]+)'", badging, re.M)
    assert match and minimum and match.group(1) == PACKAGE and int(match.group(2)) == version
    assert match.group(3) == metadata["versionName"] == f"1.0-pr-{number}-{merge[:12]}" and int(minimum.group(1)) == metadata["minSdk"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=pathlib.Path)
    parser.add_argument("pr", type=pathlib.Path)
    parser.add_argument("directory", type=pathlib.Path)
    parser.add_argument("aapt")
    args = parser.parse_args()
    artifact = args.directory
    assert {p.name for p in artifact.iterdir()} == {"app-debug.apk", "pr-build.json"}
    apk = artifact / "app-debug.apk"
    assert apk.is_file() and not apk.is_symlink()
    metadata = artifact / "pr-build.json"
    assert metadata.is_file() and not metadata.is_symlink()
    badging = subprocess.check_output([args.aapt, "dump", "badging", str(apk)], text=True)
    validate(json.loads(args.run.read_text()), json.loads(args.pr.read_text()),
             json.loads(metadata.read_text()), apk, badging)


if __name__ == "__main__":
    main()
