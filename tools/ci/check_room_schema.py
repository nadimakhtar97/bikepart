"""Enforce the Room lifecycle independently from backup and wire protocol versions."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from urllib.request import Request, urlopen

SCHEMAS = Path("app/schemas/com.nadim.bikepart.shop.ShopDatabase")
POLICY = Path("app/schemas/room-policy.json")
MAIN_SOURCE = Path("app/src/main")
DATABASE = MAIN_SOURCE / "java/com/nadim/bikepart/shop/ShopDatabase.kt"

class PolicyError(ValueError):
    pass


def require(condition, message):
    if not condition:
        raise PolicyError(message)


def policy(value):
    require(isinstance(value, dict) and set(value) == {"mode", "firstRelease"}, "Invalid Room lifecycle policy")
    mode = value["mode"]
    require(mode in ("pre-release", "released"), "Unknown Room lifecycle mode")
    record = value["firstRelease"]
    if mode == "pre-release":
        require(record is None, "Pre-release policy must not carry a release record")
    else:
        require(isinstance(record, dict) and set(record) == {"tag", "commit", "githubReleaseId", "schemaSha256"},
                "Released policy requires the exact first Production release record")
        require(isinstance(record["tag"], str) and bool(re.fullmatch(r"v[0-9][0-9A-Za-z.-]*", record["tag"])), "Invalid Production release tag")
        require(isinstance(record["commit"], str) and bool(re.fullmatch(r"[0-9a-f]{40}", record["commit"])), "Invalid immutable release commit")
        require(type(record["githubReleaseId"]) is int and record["githubReleaseId"] > 0, "Invalid GitHub release ID")
        require(isinstance(record["schemaSha256"], str) and bool(re.fullmatch(r"[0-9a-f]{64}", record["schemaSha256"])), "Invalid baseline SHA-256")
    return value


def source_code(text):
    # Remove comments and literals so references in documentation or log messages are not registrations.
    return re.sub(r'/\*[\s\S]*?\*/|//[^\n]*|"""[\s\S]*?"""|"(?:\\.|[^"\\])*"', " ", text)


def read_schemas(root):
    declarations = re.findall(r"\bconst\s+val\s+SHOP_SCHEMA_VERSION\s*=\s*(\d+)\b", source_code((root / DATABASE).read_text()))
    require(len(declarations) == 1, "Declare a single explicit SHOP_SCHEMA_VERSION")
    version = int(declarations[0])
    require(1 <= version <= 10000, "Unsupported Room schema version")
    require(re.search(r"@Database\s*\([\s\S]*?\bversion\s*=\s*SHOP_SCHEMA_VERSION\b", source_code((root / DATABASE).read_text())),
            "Room @Database must use SHOP_SCHEMA_VERSION")
    files = {file.name for file in (root / SCHEMAS).iterdir() if file.is_file()}
    require(files == {f"{n}.json" for n in range(1, version + 1)},
            "Room exports must contain exactly each schema from 1 through the declared version")
    exports = {}
    for n in range(1, version + 1):
        path = SCHEMAS / f"{n}.json"
        data = (root / path).read_bytes()
        database = json.loads(data)["database"]
        require(type(database["version"]) is int and database["version"] == n, f"{path.name} declares a different Room version")
        exports[path.as_posix()] = data
    return version, exports


def check(root, *, base_policy=None, base_exports=None, verify_release=None):
    current = policy(json.loads((root / POLICY).read_text()))
    version, exports = read_schemas(root)
    code = "\n".join(source_code(p.read_text()) for p in (root / MAIN_SOURCE).rglob("*") if p.suffix in (".kt", ".java") and p.is_file())
    require(not re.search(r"\bfallbackToDestructiveMigration\w*\s*\(", code),
            "Room destructive fallback is forbidden in every lifecycle mode")
    if base_policy is not None:
        base_policy = policy(base_policy)

    mode = current["mode"]
    previous_released = base_policy is not None and base_policy["mode"] == "released"
    if previous_released:
        require(current == base_policy, "The first Production release record is frozen; cannot revert to pre-release or replace it")
        require(base_exports is not None and base_exports, "Missing base Room exports for post-release immutability check")
        for filename, data in base_exports.items():
            require(exports.get(filename) == data, f"Published schema is immutable: {filename}; bump Room version and add migration")

    if mode == "released":
        record = current["firstRelease"]
        require(hashlib.sha256(exports[(SCHEMAS / "1.json").as_posix()]).hexdigest() == record["schemaSha256"],
                "Room v1 differs from the frozen first Production release")
        if not previous_released:
            require(base_policy is not None and base_policy["mode"] == "pre-release" and verify_release is not None,
                    "First release transition needs the previous pre-release policy and verified published release")
            require(version == 1, "Freeze the first release baseline in a dedicated v1-only PR before schema upgrades")
            verify_release(record, exports[(SCHEMAS / "1.json").as_posix()])
    if mode == "pre-release" or version == 1:
        require(version == 1, "Pre-release Room must remain version 1; edit its export directly")
        require(not re.search(r"\baddMigrations\s*\(|\b(?:AutoMigration|autoMigrations)\b|\bMigration\s*\(|\bimport\s+androidx\.room\.migration\.", code),
                "No Room migrations before the first public Production release")
    else:
        # Explicit adjacent migrations retain every shipped schema. Use named declarations
        # and direct registration so every step is inspectable and can have fixture tests.
        require(not re.search(r"\b(?:AutoMigration|autoMigrations)\b", code),
                "Use explicit, tested Room migrations")
        declarations = re.findall(r"\bval\s+(\w+)\s*=\s*object\s*:\s*(?:androidx\.room\.migration\.)?Migration\s*\(\s*(\d+)\s*,\s*(\d+)\s*\)", code)
        registrations = set(re.findall(r"\b\w+\b", ",".join(re.findall(r"\baddMigrations\s*\(([^)]*)\)", code))))
        adjacent = {(int(start), int(end)) for name, start, end in declarations if name in registrations}
        for n in range(1, version):
            require((n, n + 1) in adjacent, f"Missing explicit named, registered Room migration {n} → {n+1}")
    return version


def git(root, *args):
    return subprocess.run(["git", "-C", str(root), *args], check=True, capture_output=True).stdout


def base_at(root, ref):
    ref = git(root, "rev-parse", "--verify", ref + "^{commit}").decode().strip()
    policy_path = POLICY.as_posix()
    names = git(root, "ls-tree", "-r", "--name-only", ref, "--", policy_path, SCHEMAS.as_posix()).decode().splitlines()
    if policy_path not in names:
        return None, None
    previous = json.loads(git(root, "show", f"{ref}:{policy_path}"))
    exports = {name: git(root, "show", f"{ref}:{name}") for name in names if name.startswith(SCHEMAS.as_posix() + "/")}
    return previous, exports


PRODUCTION_ASSETS = {"bikepart.apk", "bikepart.aab", "SHA256SUMS.txt", "update.json"}


def is_production_release(release):
    return (release.get("draft") is False and release.get("prerelease") is False
            and bool(release.get("published_at"))
            and bool(re.fullmatch(r"v[0-9][0-9A-Za-z.-]*", release.get("tag_name", "")))
            and PRODUCTION_ASSETS <= {asset["name"] for asset in release.get("assets", [])})


def first_production_release(releases):
    candidates = [release for release in releases if is_production_release(release)]
    return min(candidates, key=lambda release: (release["published_at"], release["id"]), default=None)


def require_pre_release_barrier(current, releases):
    if current["mode"] == "pre-release":
        require(first_production_release(releases) is None,
                "A published Production release already exists. Freeze the first-release Room v1 baseline in a dedicated reviewed PR before other changes.")


def github_json(path):
    repo = os.environ.get("GITHUB_REPOSITORY", "")
    token = os.environ.get("GITHUB_TOKEN", "")
    require(bool(re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", repo)) and token,
            "Verifying published Production release records requires authenticated GitHub read access")
    request = Request(f"https://api.github.com/repos/{repo}/{path}",
                      headers={"Accept": "application/vnd.github+json", "Authorization": f"Bearer {token}",
                               "X-GitHub-Api-Version": "2022-11-28"})
    with urlopen(request, timeout=20) as response:
        return json.load(response)


def github_releases():
    releases = []
    for page in range(1, 101):
        batch = github_json(f"releases?per_page=100&page={page}")
        require(isinstance(batch, list), "GitHub release inventory is unavailable")
        releases.extend(batch)
        if len(batch) < 100:
            return releases
    raise PolicyError("GitHub release inventory exceeds verification bound")


def verify_first_release(root, record, baseline):
    """Only invoked for the separately approved policy transition, not future PRs."""
    sha, tag = record["commit"], record["tag"]
    require(git(root, "rev-parse", f"refs/tags/{tag}^{{commit}}").decode().strip() == sha,
            "Production tag does not point to the recorded commit")
    git(root, "merge-base", "--is-ancestor", sha, "refs/remotes/origin/main")
    require(git(root, "show", f"{sha}:{SCHEMAS.as_posix()}/1.json") == baseline,
            "The recorded release commit does not contain the exact exported v1 baseline")
    released_code = json.loads(git(root, "show", f"{sha}:{POLICY.as_posix()}"))
    require(policy(released_code)["mode"] == "pre-release", "First release must contain pre-release Room v1 policy")
    release = first_production_release(github_releases())
    require(release is not None and release.get("id") == record["githubReleaseId"] and release.get("tag_name") == tag,
            "Recorded release must be the first published, non-prerelease Production release with required assets")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", default="HEAD", help="Base commit used for immutable policy and export checks")
    parser.add_argument("--verify-generated", action="store_true", help="Fail if KSP changed or created a schema export")
    parser.add_argument("--check-published", action="store_true", help="Read published release records; fail closed until first release is recorded")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    try:
        previous, exports = base_at(root, args.base)
        # Adoption can only introduce pre-release state; comparison is mandatory once the record exists.
        version = check(root, base_policy=previous, base_exports=exports, verify_release=lambda record, baseline: verify_first_release(root, record, baseline))
        current = policy(json.loads((root / POLICY).read_text()))
        if args.check_published and current["mode"] == "pre-release":
            require_pre_release_barrier(current, github_releases())
        if args.verify_generated:
            require(not git(root, "status", "--porcelain", "--untracked-files=all", "--", SCHEMAS.as_posix()).strip(),
                    "KSP-generated schema changed: review and commit the correct export before merging")
        print(f"Room lifecycle policy verified: schema {version}")
    except (PolicyError, OSError, ValueError, KeyError, subprocess.CalledProcessError) as error:
        print(f"Room schema policy failed: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
