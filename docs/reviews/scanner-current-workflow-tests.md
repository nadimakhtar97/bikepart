# Verify the current scanner and receiving screens

The older scanner acceptance tests opened a button that no longer exists in
New product, expected stock-arrival history inside product details, and could
get stuck at phone verification after a clean install. These were outdated test
fixtures, not evidence that the current app could not scan or receive stock.

The updated tests sign in to the isolated, real Firebase Auth/Firestore emulator
through the shared verified-phone fixture. They grant an unrelated notification
permission in the test setup so its OS prompt does not obstruct scanner checks.
Camera denial is still exercised explicitly.

The tests now follow the actual app: Home → Scan stock, manual lookup → Back →
scanner → Back → Home; Add product opens independently. Receiving history opens
via Product details → More product actions → Stock arrival history. The test
checks the actual stored arrival and new price and quantity, preserves no-write
assertions for navigation and copies, and checks a stale camera callback cannot
change stock when manual search has opened. Bounded waits follow asynchronous
navigation and search results; missing or wrong screens still fail.

No app runtime, permission policy, stock writer, receipt, schema, Firebase
deployment, or hosted data changes are part of this fix. Debug tests use synthetic
products and the local Firebase emulator only. Physical camera behavior and
Production rollout are separate acceptance gates.

## Verified on latest develop 51094c34

- Debug and test APKs assembled successfully.
- Full scanner and dedicated catalog lookup instrumentation on API 37:
  13 actual tests passed, zero failures; two template-only cases explicitly
  skipped in the normal template-disabled build. This includes camera
  permission denial, manual fallback, current receiving history, catalog
  copy, stale camera frames and light/dark 100% and 200% fonts.
- Template-enabled cases were not rerun for this fixture change; the regular
  build keeps templates disabled. No physical printer/camera or hosted test.
