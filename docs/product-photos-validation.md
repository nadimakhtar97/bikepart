# Product photos

## Current phone workflow

Photos are optional. An Admin can add or edit photos, subject to normal product
permissions. Use sample photos on a test shop when trying these steps.

### Add photos to a product

1. Open **New product**. The **Product photos (optional)** section is at the top.
2. Choose **Take photo**, **Choose from gallery**, or **Add photos**. Android's
   photo picker lets you select specific images, not grant access to the whole
   gallery. Camera capture may need camera permission.
3. Add up to 20 photos, with a maximum of 20 MB per selected photo. Keep a clear
   identifying image first: BikePart uses the first photo in stock search.
4. Complete the other required fields and choose **Save product**. A selection
   shown in the form is not yet a successfully saved product photo.

### View or change the photo list

1. Open **Stock**, choose the product and open its **Product details**. Swipe
   the photo carousel, then tap a photo to see the full-screen gallery.
   The Details gallery is read-only. Use Back to return.
2. With Admin access, open **More product actions → Edit details**. All saved
   photos appear at the top. Use the pencil (**Replace photo**) or close
   (**Remove photo**) control on the intended thumbnail; tap it to view the
   edit gallery, where **Delete photo** removes the currently viewed draft
   image. Add photos using the same camera/gallery controls.
3. Replacing an image keeps its place. Removing the first image promotes the
   next retained image; removing another leaves the other entries alone.
4. Save the edit and reopen the product to verify the result. Back without
   saving leaves the saved photo list unchanged. Photo-only editing does not
   change stock or prices.

See the actual synthetic Android screenshots for
[New product](reviews/new-product-form-mock-parity.md),
[Edit details](reviews/edit-product-form-mock-parity.md) and
[Product details](reviews/product-details-mock-parity.md).

### If a photo does not appear

| What you see | What to do |
| --- | --- |
| **No product photo** / stock placeholder | The product might have no image, or your role may not be allowed to see private photos. Check the same product with an authorized Admin before editing. |
| **Photo unavailable** | If it is an existing saved image, check access/connectivity first. If a newly selected image has become unavailable, select it again or remove it from the unsaved form. |
| **Product photos are syncing** | Wait for the photo sync to finish; a stock or catalog update arriving does not establish image delivery. |
| **Recover camera photo?** | If the app restored your unsaved form after camera interruption, review the image and choose **Use photo**, or **Discard capture** if no useful image was returned. |
| **Photos changed on another device. Reopen the product to edit the latest photos.** | Reopen the current product before editing; do not overwrite the other phone's photo list blindly. |

On Connected Staging, distinguish the two storage paths:

- The existing private, Admin-owned Drive path requires the correct designated
  Admin account and photo consent on each authorized receiving phone. If prompted,
  use **Allow photo access** in setup or the private photo consent in
  **More → Google account → Connect photo sync** if offered. Staff do not see
  these legacy private photos. Do not make the Drive folder public.
  Inspect the Admin **Photo sync** card in **More → Sync status**.
- The managed-photo design permits authorized members to read catalog photos
  without a personal Drive grant; photo editing remains Admin-only. Its
  server/client activation is separate and must not be inferred from the
  primary-checkout rollout. See the
  [managed-photo rollout prerequisites](sync/managed-photos/staging-runtime.md).
- Debug and Offline Staging are not real Google Drive acceptance environments.
  Use the [Connected Staging two-phone checklist](sync/connected-staging.md#4-verify-private-product-photos-on-both-connected-staging-phones)
  only with authorized test devices. The managed-photo transport has a separate
  [verification guide](sync/managed-photos/README.md).

A product photo is different from a recovery backup. Do not delete the app's
Drive folder, reset the device, or replace the primary just because a photo
is missing. These actions can destroy evidence or unsynced work. The
[sync guide](sync/live-sync-explainer.md) explains the separate status cards.

The first-image convention also appears in
[Shopify's product media guidance](https://help.shopify.com/en/manual/products/product-media/add-media);
[Android Photo Picker](https://developer.android.com/training/data-storage/shared/photo-picker)
documents the narrower media permission model. BikePart's shop permissions
and private storage are different from public Shopify storefront media.

## Historical Ticket 05 validation

The original implementation report follows for traceability. Its single-photo
UI, historical migration tests, and backup/sync implementation status refer
to the November 2026 build, not current develop. The current app uses the
[pre-release Room v1 baseline](../app/schemas/README.md), and recent photo
workflow checks are documented in the review notes linked above and in
[photo control regression coverage](reviews/photo-editor-controls-regression.md).

Ticket 05 adds optional staff-selected photos to product creation and editing, with previews on
forms, details and compact stock rows. The photo field opens the Android image-only photo picker,
without broad media permissions. Tapping an added photo replaces it; its close control removes it.
Removal clears the product association on save, while cancelling a form leaves its saved photo
alone. The selected URI is a draft, while committed photos are private app-owned copies.

The [schema history](../app/schemas/README.md) records version 5, file publication,
hash/size identities and retention. Import finishes before the product transaction;
photo references, descriptive fields and the business revision commit together.
Stock, SKU, price and opening history remain unchanged by photo edits. Completed
unreferenced files remain available for future snapshot pins. Backup/restore and
dependency-aware blob collection are later slices.

The existing Now in Android theme and grouped form/button patterns are retained.
The deliberate shop adaptation uses the bundled stock vector on a neutral Material
surface for absent, corrupt and undecodable photos. Photo colors come from staff content. The form
preview shrinks its frame to the photo's aspect ratio, within the available width and 160dp height,
so no background bar frames the photo and the overlaid close control sits on its corner; detail and
row previews fit the whole photo. Decoding is sampled off the main thread and respects encoded
orientation. No decorative catalog photos or runtime asset URLs are shipped.

Focused real-persistence checks cover known SHA-256/size metadata, source deletion,
replacement/removal, retained old bytes, close/reopen, revision changes, interrupted
streams, empty/oversized input, cancellation, rejected revision commits, and
missing/corrupt files. Photo reads leave the business snapshot unchanged. App tests
exercise real Room storage, activity recreation with a selected draft, replacement,
source deletion and removal through the actual product screens. Only picker
transport is stubbed with synthetic image files; production storage is real.
Historical file-backed schemas 1–4 upgrade through explicit migrations and retain
catalog identity, values, balances, history, settings, dataset and revision, with
SQLite integrity and foreign-key checks.

Inspected all twelve API 37 emulator captures in `.scratch/product-photos-visual/`:
detail fallback, the tappable photo with its remove control and the empty photo field in light/dark
at normal and 200% font size. Long titles and the maximum whole-rupee price wrap; controls remain
labelled, scrollable and at least 48dp. Existing theme validation passes 94 contrast checks with
minimum normal-text contrast 4.55:1.

Manual TalkBack traversal and physical-device checks have not been performed.

## Standards

The independent code-review Standards review against starting commit `f559fcc`
found no documented-rule violations. Its one optional judgment was that the
selected URI and removal flag could become a sealed photo-draft type. Current
selection/removal callbacks keep the pair mutually consistent, and activity
recreation coverage verifies the saved draft. This is a future maintainability
option, with no demonstrated behavior defect.

## Spec

The independent Spec review found no missing requirements, scope creep or
incorrect implementation. Deterministic interruption coverage uses stream failure,
cancellation and rejected database commits; it does not kill the process during
filesystem publication. The reviewed write ordering publishes and syncs complete
bytes before a product can commit their reference.

Review totals: one optional Standards observation, no hard Standards violations,
and zero Spec findings.

## Final verification

On 2026-11-11 the complete command passed on the API 37 emulator:

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:connectedDebugAndroidTest :app:lintDebug
node tools/theme/validate.mjs
```

Results: 2 JVM tests, all 36 instrumentation tests, zero lint errors with the
12 pre-existing warnings, and all 94 theme contrast checks. No UI inspection
helper was active during instrumentation. Afterward, installed the final debug
APK and used the actual Choose photo control to open the native system picker;
cancelling returned to the unchanged optional-photo form.

The first full run passed 35 of 36 instrumentation tests. An existing typed-field
workflow timed out after its final Save tap with the keyboard active, then passed
unchanged in isolation. The test now closes the keyboard and checks Save is
enabled before the same touch click; its durable-result assertions are retained.
The following complete run passed. Both reviewers checked this follow-up and the
URI style cleanup and found no actionable Standards or Spec issues.
