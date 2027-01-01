# Update the Guava library used by Firestore

## Problem

Firestore indirectly loads Google Guava 33.6.0-android through gRPC. Google published a [security advisory](https://github.com/google/guava/security/advisories/GHSA-xxph-c9ww-hj94) (CVE-2026-102554) for excessive memory consumption when affected Java objects are deserialized. BikePart source does not directly call ObjectInputStream, so this is a vulnerable library version, not a demonstrated exploitable application path.

## Change

Use a Gradle dependency constraint to select the [patched Android edition, 33.7.2](https://github.com/google/guava/releases/tag/v33.7.2). It updates the existing transitive dependency without adding a new application dependency or changing Firebase versions. The existing jspecify annotation dependency moves from 1.0.0 to 1.0.1; the other 243 resolved coordinates are unchanged. No checkout, permission, sync or database contract changes.

## How to verify

Run `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` and look for the Guava resolution from 33.6.0-android to 33.7.2-android. Run the usual Debug unit, APK/test APK and lint checks and real local Firestore sync/phone setup instrumentation.

On Jan 1, 2027, the exact base `a7834418e0733291916bae142d3e0e3179aa68ca` resolved 245 unique release runtime coordinates, without failures. A local comparison against the downloaded [OSV Maven advisory snapshot](https://google.github.io/osv.dev/data/) found one affected version among the matched package/version ranges. The updated graph also resolves 245 coordinates; none of the matched, non-withdrawn advisory ranges covers those versions after the patch. This limited, point-in-time check does not cover embedded code, native libraries, build tooling or unknown vulnerabilities.

- 199/199 Debug JVM tests, Debug APK and test APK, lint passed.
- API 37 disposable Android emulator, local Auth/Firestore/Functions project: 18/18 actual LiveShopSyncEmulatorTest and PhoneSetupEmulatorTest cases passed in 18.107 seconds, no skips or BikePart process crash. An emulator launcher crash before instrumentation was unrelated to BikePart.
- Release runtime dependency graph checked, not a signed Release APK. No hosted deployment or physical device testing.
