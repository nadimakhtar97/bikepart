#!/usr/bin/env bash
# Local disposable synthetic project only. Requires Firebase CLI and Node 22.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
config=$(mktemp "$PWD/.portable-backup-emulator-XXXXXX.json")
trap 'rm -f -- "$config"' EXIT
cat > "$config" <<'JSON'
{"firestore":{"rules":"firestore.rules","indexes":"firestore.indexes.json"},"functions":[{"source":"functions/test/portable-backup-callable-harness","codebase":"portable-backup-test","runtime":"nodejs22"}],"emulators":{"functions":{"host":"127.0.0.1","port":8381},"auth":{"host":"127.0.0.1","port":9099},"firestore":{"host":"127.0.0.1","port":8080},"ui":{"enabled":false}}}
JSON
"${FIREBASE_CLI:-firebase}" --config "$config" emulators:exec --only auth,firestore,functions --project demo-bikepart-permissions 'PORTABLE_CALLABLE_EMULATOR=127.0.0.1:8381 node --test functions/test/portable-backup-callable-emulator.test.mjs'
