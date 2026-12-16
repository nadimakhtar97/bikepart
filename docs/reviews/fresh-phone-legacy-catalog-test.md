# Review: fresh-phone setup with an older catalog record

BikePart showed `public_heads_invalid_wire` on a real phone. One possible cause is an older catalog record with no source timestamp. The migration code can mark such a record as legacy and leave its edit stamps empty. The same error can have other causes.

This test recreates that record shape by hand, using one sample product. It checks that setup rejects it before staging and leaves the phone's local placeholder unchanged. It then puts back the original valid synthetic record and checks that setup can restore the product, its nine pieces, and its ₹450 receipt. It doesn't run the migration itself, inspect the live shop, or establish which record the real phone rejected.

## How to check

Use only the local Auth and Firestore emulators and a disposable Android emulator. Follow [the emulator setup](../../tools/firestore/README.md), then target the new test:

```sh
./gradlew :app:connectedDebugAndroidTest \
  '-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.PhoneSetupEmulatorTest#legacyUnversionedPublicHeadDoesNotActivatePartialSetup' \
  -Pandroid.testInstrumentationRunnerArguments.liveAuthPort=9099 \
  -Pandroid.testInstrumentationRunnerArguments.liveFirestorePort=8080
```

PR CI compiles the instrumentation APK but does not run this device test. The device run is pending. No production app code, data, rules, or migration behavior changed. [Android's command-line testing guide](https://developer.android.com/studio/test/command-line) describes the difference between local and connected tests.
