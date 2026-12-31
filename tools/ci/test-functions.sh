#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.."

# Keep the CI reference runtime reproducible across managed Node updates.
node --input-type=module <<'JS'
import { readFileSync } from 'node:fs';
const expected = JSON.parse(readFileSync('functions/src/unicode16-fold.json', 'utf8'));
if (process.versions.icu !== expected.icu || process.versions.unicode !== expected.unicode) {
  console.error('Use Node ' + readFileSync('functions/.node-version', 'utf8').trim() +
    ' for ICU ' + expected.icu + ' / Unicode ' + expected.unicode + ' parity.');
  process.exit(1);
}

// Compare with the original lookup implementation only on its pinned runtime.
import assert from 'node:assert/strict';
import { nfkc } from './functions/src/nfkc.mjs';
import tables from './functions/src/unicode16-nfkc.json' with {type:'json'};
const compare = value => assert.equal(nfkc(value), value.normalize('NFKC'));
for (let cp = 0; cp <= 0x10ffff; cp++) {
  if (cp < 0xd800 || cp > 0xdfff) compare(String.fromCodePoint(cp));
}
for (const pair of Object.keys(tables.compose)) {
  compare(String.fromCodePoint(...pair.split(',').map(Number)));
}
for (const mark of Object.keys(tables.ccc)) {
  compare('A\u0315' + String.fromCodePoint(Number(mark)) + '\u0300\u0327');
}
JS

scratch="$(mktemp -d)"
trap 'rm -f -- "$scratch/icu4j-76.1.jar"; rmdir -- "$scratch"' EXIT
jar="$scratch/icu4j-76.1.jar"
artifact='com/ibm/icu/icu4j/76.1/icu4j-76.1.jar'
# Maven Central rate-limits some shared runners. Use its Google-hosted mirror,
# with Central as a fallback, then verify the same pinned bytes either way.
download_icu4j() {
  curl --fail --silent --show-error --location --retry 2 \
    --connect-timeout 10 --max-time 45 --retry-max-time 90 "$1/$artifact" --output "$jar"
}
if ! download_icu4j 'https://maven-central.storage-download.googleapis.com/maven2'; then
  echo 'ICU4J mirror unavailable; trying Maven Central.' >&2
  download_icu4j 'https://repo.maven.apache.org/maven2'
fi
printf '%s  %s\n' '732cdf18121b1642899da1f5e37e52cc7f48e3ec07fa737105d4603976781b33' "$jar" | sha256sum --check

export ICU4J76_JAR="$jar"
npm --prefix functions ci
npm --prefix functions run test:unit

# Verify source-only package isolation and provenance from the checked-out commit.
node tools/ci/test-primary-checkout-production-source.mjs
node tools/ci/test-approval-hub-staging-source.mjs
