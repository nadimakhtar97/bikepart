# Show only the current product photo

## Why

A product row or photo editor can stay visible while a different photo becomes its source. The old thumbnail used to remain on screen until the new file finished loading. A slow or missing local image could therefore briefly show the wrong part.

## What changed

The shared thumbnail resets its displayed image to the existing placeholder when its photo reference or selected file changes. The new photo appears only after its own decode finishes. The existing managed-photo cache behavior remains unchanged: a cache revision does not discard an already loaded photo with the same identity. No layout redesign, photo-data changes, Firestore reads, permissions or sync changes.

This follows [Android's Compose side-effect guidance](https://developer.android.com/develop/ui/compose/side-effects#producestate): a producer can restart while its remembered result survives. Keying the entire state to the source avoids that stale result.

## How to review

Open a product photo with sample data, then replace the photo with a different image. The previous image should not remain while the replacement is loading. A missing replacement shows the normal placeholder; removal shows the normal no-photo state. An unchanged, already loaded photo should not reload on every managed-cache update.

The focused instrumentation test intentionally pauses a replacement, observes the previous image on the unmodified code, then checks the placeholder and successful replacement. It also checks that an unchanged cached thumbnail is not decoded again.

## Verification

- New API 37 test failed on current develop while the replacement load was paused: the old image was still present. The same test passed after the fix, including replacement completion, removal and cache-revision stability.
- 46 local Android checks passed (preview source and product metadata), as did 4 full photo workflows after starting local synthetic Auth and Firestore. The first attempt at those 4 workflows failed at setup because loopback Auth was not running; the rerun with the correct demo-only emulator environment passed.
- 201 JVM tests, Debug/test APK builds, lint with 0 errors (289 warnings, 1 hint), 121 core documentation links and diff check passed.
- Physical phone and hosted-photo behavior remain untested. No hosted services or actual photos were used.
