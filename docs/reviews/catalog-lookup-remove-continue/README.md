# Remove the redundant Continue new product action

The Find catalog details screen is a lookup, not a second new-product form. Remove the outlined Continue new product button. Back uses the existing navigation stack (manual lookup entered from Home or Stock through scanner returns to scanner, then the original Home or Stock). The separate Add product action continues to open the form. Current develop no longer exposes a scan action within the new-product form. Search, QR scan, result selection, template selection and role checks remain unchanged. The receiving picker never exposed this button. There are no domain, data or sync changes.

Verification plan: exercise the actual Home → Scan stock → Manual search route, assert the redundant button is absent, return to Home and open the new-product form separately, select a matching product and a template, resume scanner behavior, and confirm no inventory/catalog writes. Run JVM, app/test APK and lint, focused API 37 instrumentation and synthetic visual smoke if supported.

## Verification results

- TDD RED on unchanged `develop` (`2b84f6b`): actual Home scanner/manual route exposed exactly one clickable `Continue new product` node instead of zero.
- GREEN on the patched Debug build: `CatalogLookupWorkflowTest` passed on the isolated API 37 AVD with synthetic loopback Auth/Firestore (1/1). It checks the absent button, normal Back stack, separate Add product action, manual product and template selection, and QR action using the substituted camera transport. Inventory/catalog snapshots stayed identical. The existing permission predicate is unchanged.
- JVM: 148 tests, zero failures/errors/skips. Debug and instrumentation APKs assembled successfully.
- APKSim 1.1.17205650 (1080×2400): the trusted synthetic Debug APK launched and the Admin Demo opened, but the Demo catalog tools do not expose the actual scanner route. The target UI was verified in full Android instrumentation instead. No physical camera, TalkBack, connected Staging or Production test.
- The older `ScanWorkflowTest` was attempted on unchanged develop but could not enter the verified shop after a clean test install (legacy fixture stuck at Checking this phone). It also selects a scanner button no longer present in New Product. Its obsolete Continue button assertion is updated; the dedicated `VerifiedActivityTest` covers the actual current entry. The full legacy scanner suite is not claimed passing.
- Final serial `:app:lintDebug` completed successfully. APK SHA-256 `814876f087ce75dcefba5856d9b4b2c01d28ae802b70b8e0d5b17ff230c6e1fe`.
