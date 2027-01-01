# Open BikePart's sample shop first

## Why this helps

The README used to jump from building the APK directly to creating a product
and checking out. It did not explain that the default Debug launcher has two
separate sample workspaces. A new tester might try live sign-in or expect the
Staff demo to have the same catalog tools as Admin. The overview also advertised
product templates even though ordinary builds disable them.

## What's different

The [README quickstart](../../README.md#try-the-app-without-a-cloud-account)
now starts with the offline sample shop, the Staff sale and Admin stock
workflows, and the exit/reset behavior. It points readers to the detailed
[setup](../../SETUP.md#open-the-offline-demo-shop) and explains when the isolated
Firebase emulator is needed. The feature overview now matches the regular build
configuration.

This follows the same evaluation principle as Google's
[Now in Android sample README](https://github.com/android/nowinandroid/blob/main/README.md):
make local sample data the easiest way to explore an app without backend
credentials. BikePart keeps its own launcher and build types.

## How to review

Compare the instructions against the [Debug launcher manifest](../../app/src/debug/AndroidManifest.xml),
[demo labels](../../app/src/debug/res/values/demo.xml),
and [template flag](../../app/build.gradle.kts). Follow the sample steps on a
disposable test emulator if desired. All sample changes are discarded on exit;
no real checkout, stock, data or Firebase setup should be attempted.

The change is documentation only. The command, labels and limitations were
checked against current source, and document links were checked. The APK was
not rebuilt or installed for this PR; no new device result is claimed.
