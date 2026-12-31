# Check privacy controls in the actual APK

BikePart already disables Android platform backup and excludes raw database,
installation and authority files. Debug permits unencrypted HTTP only to the
local Firebase emulator. Offline Staging cannot connect to a network. The
source files establish these rules, but a dependency or manifest merge can
change the final APK independently of the source.

CI now reads the packaged manifest and follows the actual resource IDs to the
backup, transfer and Debug network XML inside the APK (including qualified
resource alternatives). A build fails if raw backup is enabled, a whole
domain is missing from either transfer path, the private FileProvider becomes
public, Debug cleartext is expanded beyond loopback or escapes its variant,
Offline Staging gains network/install permission, or Release is debuggable
or exports BikePart's notification service. The existing Firebase and
permission checks remain. CI checks Debug and Offline Staging; the signed
Release workflow checks its actual APK before any artifact is published.

This changes no application behavior, stock, receipts, backup format, Firebase
configuration or permission policy. It checks the packaging result. It does
not exercise an OEM device transfer, a physical phone, real notification
delivery, or a signed Release/AAB's installation.

To reproduce using synthetic Debug and Offline Staging configurations from
[SETUP.md](../../SETUP.md), build those variants and run:

```sh
python3 -m unittest discover -s tools/ci -p test_apk_manifest_boundaries.py -v
python3 tools/ci/check_apk_manifest_boundaries.py debug \
  app/build/outputs/apk/debug/app-debug.apk \
  "$ANDROID_HOME/build-tools/37.0.0/aapt" "$(command -v apkanalyzer)"
python3 tools/ci/check_apk_manifest_boundaries.py offline-staging \
  app/build/outputs/apk/staging/app-staging.apk \
  "$ANDROID_HOME/build-tools/37.0.0/aapt" "$(command -v apkanalyzer)"
```

The six regression tests exercise valid variants and reject altered backup,
missing references, public providers, unsafe Release/network flags, missing
whole-domain exclusions, extra cleartext destinations and missing/invalid
resource IDs. The guard also passed against freshly built, local Debug and Offline Staging
APKs from the current develop base. All 198 Debug JVM tests passed, and both
APK assemblies and Debug lint passed. The signed Release workflow is not
triggered by this change.
