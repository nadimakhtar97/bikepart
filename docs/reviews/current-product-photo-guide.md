# Explain the current photo workflow

The November product-photo report still begins with a single-photo picker and
old Room migration details. At the counter today, Admins see the photo-first
New product and Edit details forms and a swipeable Details gallery. A missing
photo on another phone can mean access or sync is pending, not that the
product or stock is missing.

The [current guide](../product-photos-validation.md#current-phone-workflow)
now explains add, view, replace, remove, save/discard, camera recovery, limits,
and private versus managed photo access. The original validation results are
preserved and explicitly marked historical. README links to the current guide.
Existing synthetic screenshot evidence is linked instead of creating a new
mockup. No runtime, photo data, stock, permission or deployment changes.

**Try it:** with three sample images, view the middle one in Details; edit only
that image, leave without saving, and reopen to see the unchanged list. Then
repeat and save. Check a Staff login and consult the appropriate photo sync
checklist if the second phone has no image. This documents the already
implemented behavior related to #254 and #255; it does not close either issue.

**Review:** compare ProductForm, PhotoField, ProductPhotoDraft, ProductDetails,
the Android strings and the Connected Staging/managed-photo activation guides.
See the official Android and Shopify references in the guide for selected-image
access and first-image convention. This is documentation-only; source, link,
label and diff checks passed (26 relative links/anchors, 25 exact UI labels,
both photo limits, and the original historical report preserved). No new APK
build or physical-device sync test was run.
