#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.."

# The backend rejects category normalization with an incompatible ICU runtime.
node --input-type=module <<'JS'
import { readFileSync } from 'node:fs';
const expected = JSON.parse(readFileSync('functions/src/unicode16-fold.json', 'utf8'));
if (process.versions.icu !== expected.icu || process.versions.unicode !== expected.unicode) {
  console.error('Use Node ' + readFileSync('functions/.node-version', 'utf8').trim() +
    ' for ICU ' + expected.icu + ' / Unicode ' + expected.unicode + ' parity.');
  process.exit(1);
}
JS

scratch="$(mktemp -d)"
trap 'rm -f -- "$scratch/icu4j-76.1.jar"; rmdir -- "$scratch"' EXIT
jar="$scratch/icu4j-76.1.jar"
curl --fail --silent --show-error --location --retry 3 \
  https://repo.maven.apache.org/maven2/com/ibm/icu/icu4j/76.1/icu4j-76.1.jar --output "$jar"
printf '%s  %s\n' '732cdf18121b1642899da1f5e37e52cc7f48e3ec07fa737105d4603976781b33' "$jar" | sha256sum --check

export ICU4J76_JAR="$jar"
npm --prefix functions ci
npm --prefix functions run test:unit
