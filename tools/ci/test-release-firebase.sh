#!/usr/bin/env bash
# Resource generation only: never build, sign, install or connect with these synthetic IDs.
set -euo pipefail
cd "$(dirname "$0")/../.."
config=app/src/release/google-services.json
fallback=app/google-services.json
[[ ! -e "$config" && ! -L "$config" && ! -e "$fallback" && ! -L "$fallback" ]] ||
    { echo "Use an isolated checkout without real Firebase configuration"; exit 1; }
scratch=$(mktemp -d)
trap 'rm -f -- "$config" "$fallback"; rm -rf -- "$scratch"' EXIT
fixture=tools/ci/firebase-debug-fixture.json
python3 - "$fixture" "$scratch" <<'PY'
import copy
import json
import pathlib
import sys
base = json.loads(pathlib.Path(sys.argv[1]).read_text())
out = pathlib.Path(sys.argv[2])
client = base["client"][0]
base["project_info"] = {"project_id": "bikepart-e0528", "project_number": "123456789012"}
client["client_info"] = {
    "mobilesdk_app_id": "1:123456789012:android:0000000000000000000000",
    "android_client_info": {"package_name": "com.nadim.bikepart"},
}
client["oauth_client"][0]["client_id"] = "123456789012-fixture.apps.googleusercontent.com"
def write(name, change):
    data = copy.deepcopy(base)
    change(data)
    (out / (name + ".json")).write_text(json.dumps(data))
write("valid", lambda d: None)
write("wrong-project", lambda d: d["project_info"].update(project_id="demo-bikepart-ci"))
write("wrong-package", lambda d: d["client"][0]["client_info"]["android_client_info"].update(package_name="com.nadim.bikepart.debug"))
write("wrong-app", lambda d: d["client"][0]["client_info"].update(mobilesdk_app_id="1:999999999999:android:0000000000000000000000"))
write("duplicate", lambda d: d["client"].append(copy.deepcopy(d["client"][0])))
write("wrong-oauth", lambda d: d["client"][0]["oauth_client"][0].update(client_id="999999999999-fixture.apps.googleusercontent.com"))
write("no-oauth", lambda d: d["client"][0].update(oauth_client=[]))
write("no-key", lambda d: d["client"][0].update(api_key=[]))
(out / "malformed.json").write_text("{")
PY
run() {
    bash ./gradlew --no-configuration-cache --rerun-tasks "$@" :app:processReleaseGoogleServices > "$scratch/gradle.log" 2>&1
}
reject() {
    local name=$1 message=$2
    shift 2
    if run "$@"; then
        echo "Release unexpectedly accepted $name"
        exit 1
    fi
    # Match only our allowlisted diagnostic, not raw config content.
    grep -F "$message" "$scratch/gradle.log" >/dev/null
    echo "Rejected $name"
}
reject "missing configuration" "Release requires app/src/release/google-services.json" "$@"
cp "$scratch/valid.json" "$fallback"
reject "module-root fallback" "Release requires app/src/release/google-services.json" "$@"
rm "$fallback"
for scenario in wrong-project wrong-package wrong-app duplicate wrong-oauth no-oauth no-key malformed; do
    cp "$scratch/$scenario.json" "$config"
    reject "$scenario" "Invalid Release Firebase configuration" "$@"
done
cp "$scratch/valid.json" "$config"
run "$@"
resources=app/build/generated/res/processReleaseGoogleServices/values/values.xml
grep -F '<string name="project_id" translatable="false">bikepart-e0528</string>' "$resources" >/dev/null
grep -F '123456789012-fixture.apps.googleusercontent.com' "$resources" >/dev/null
echo "Accepted synthetic production-shaped resource generation"
