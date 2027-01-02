# Check 16 KiB native libraries before a Play release

New Android devices can use 16 KiB memory pages. BikePart uses native libraries
through dependencies such as barcode scanning and graphics. A single library
built for 4 KiB pages can prevent the app from running on those devices.

The new read-only checker runs against the **actual APK**. Android's tool checks
uncompressed native files' position in the APK. The checker separately reads
every 64-bit native library's loadable segments, and fails if their alignment is
below 16 KiB, their address and offset disagree, or the ELF header is invalid.
It does not execute libraries, install anything, change Firebase, or modify app
behavior. The normal PR checks now run it on Debug and Offline Staging.

## Try it

From a clean checkout with the existing synthetic fixtures and SDK installed:

```sh
python3 -m unittest discover -s tools/ci -p test_apk_page_sizes.py -v
bash ./gradlew :app:assembleDebug :app:assembleStaging
python3 tools/ci/check_apk_page_sizes.py app/build/outputs/apk/debug/app-debug.apk "$ANDROID_HOME/build-tools/37.0.0/zipalign"
python3 tools/ci/check_apk_page_sizes.py app/build/outputs/apk/staging/app-staging.apk "$ANDROID_HOME/build-tools/37.0.0/zipalign"
```

A passing check means the inspected APK's packaged 64-bit libraries meet the
alignment checks. Before Play publication, repeat on the exact signed release
and Play-generated APKs and run on a real/emulated 16 KiB device. This checker
cannot prove app runtime compatibility, signing, AAB acceptance or Play policy
compliance. It does not authorize signing or release changes. See the separate
[Play release checklist](https://github.com/nadimakhtar97/bikepart/issues/495)
and [Android's official 16 KiB instructions](https://developer.android.com/guide/practices/page-sizes).

## Verification

Tests first failed against an empty implementation, then passed with the guard.
Fixtures cover actual ELF64 load-header alignment, corrupt/truncated or wrong
architecture, file/virtual-address congruence and a missing 64-bit library set.
On develop `be833569ddaaabe4b299e2464d8d54f1dddc878e`, both Debug and
Offline Staging APKs built and passed ZIP alignment plus 10 native ELF library
checks each, across arm64-v8a and x86_64. All 11 APK guard unit tests and 121 core
documentation links passed. No signed or Play-generated artifact or 16 KiB
runtime was tested.
