# Make photo editing controls easier to tap and restore regression coverage

## What was wrong

The **Remove photo** thumbnail button's measured Compose bounds were only 40dp,
while BikePart targets at least 48dp. Compose can expand touch handling beyond
visual bounds, but these buttons overlay another clickable photo, so allocating
a full 48dp control explicitly is clearer. **Replace photo** used the same
default size. The old four activity tests also stopped before opening any
product photo, because they no longer used the verified test-phone setup.

## What changed

Both standard Material 3 filled thumbnail buttons now use the existing 48dp
shop touch-target size. Their positions, labels, enabled conditions and existing
photo actions are unchanged. They still fit within the 104dp thumbnail.

The existing four device tests now sign into an isolated local Firebase fixture
and wait for the real app to become ready. They select the actual category row,
scroll the outer edit form before interacting with its nested photo strip,
check the new gallery's position count, and use valid synthetic camera/image
fixtures. The undecodable-image test continues to use deliberately bad image
bytes. It checks that both button heights are at least 48dp without relaxing
any save, cancellation, or photo-preservation assertions.

No stock, Room schema, checkout, access rules or photo storage/sync contract
changed. The camera test uses a stub camera result, not real camera hardware.

## Actual synthetic screenshots

- [Light, normal text](photo-editor-controls/light.png)
- [Dark, 200% text](photo-editor-controls/dark-large-text.png)

These are screenshots of the deliberately undecodable sample photo, not real
shop content. Both controls fit on opposite corners of the thumbnail.

## How to try it

1. With a sample product containing two or three images, open **Product details**.
   Swipe to the next photo and open its full-screen viewer. It must not offer
   deletion in read-only details.
2. Choose **Edit details** from the overflow menu and scroll to photos. The edit
   and remove controls should be easy to tap even at 200% system font size.
3. Replace or remove a sample image; go back without saving to verify the
   original stays. Repeat and save to verify only intended changes persist.
4. Try a product with an unavailable image: stock and price are still readable;
   remove the failing image and save.

See [Android accessibility guidance](https://developer.android.com/develop/ui/compose/accessibility/api-defaults)
for touch targets, [Compose test synchronization](https://developer.android.com/develop/ui/compose/testing/synchronization)
for waiting on asynchronous UI, and [Local Firebase emulators](https://firebase.google.com/docs/emulator-suite)
for the safe integration-test setup. Use the repository's [Debug emulator instructions](../../SETUP.md#debug-firebase-emulator-mode)
and run `com.nadim.bikepart.ProductPhotoWorkflowTest` with local synthetic Auth
and Firestore. This class now requires the same verified test-phone fixture as
other real MainActivity workflows.

## Verification

- Before: the four activity tests failed at launch on the unchanged #388 build.
  Using the verified fixture on current develop reproduced the real 40dp Remove
  assertion failure and revealed stale category/count/gesture fixtures. The
  exact final run used the standard app on API37 with isolated Auth and Firestore.
- After: all four original activity workflows passed in 75.067 seconds, including
  light/dark at 100%/200% font size, 48dp control assertions, read-only/full-screen
  swipe, replace/remove/cancel/save/reopen, bad-image fallback, and stub camera
  capture surviving recreation. The final photos and persisted snapshot checks
  remain in place.
- Debug APK, instrumented test APK, 165 JVM tests (0 failures/errors), and lint
  passed. No hosted backend, production data, Google Drive transfer or physical
  camera testing was performed.
