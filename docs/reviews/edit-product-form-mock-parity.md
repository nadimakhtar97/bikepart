# Edit details: same modern form as New product

[Approved visual mockup](edit-product-form/approved-mockup.png).

## What changed

The previous Edit screen put photos and Save at the bottom of one long form.
Now the existing photos come first, followed by basic details, prices,
category fields, fitment and storage locations. Save stays within reach while
the fields scroll; it moves above the keyboard. The existing New product
layout is reused rather than creating another form system.

- Existing photos can be viewed, replaced or removed with accessible touch
  targets. Add photos, Take photo and Choose from gallery use the original
  picker and camera recovery paths. Photo draft changes still apply on Save.
- Buying and selling price share a row with enough space and stack on
  narrow screens or large text. Buying prices and photo editing remain
  Admin-only. Selling price changes retain the existing draft-price warning.
- Searchable category/fitment/location fields use compact outlined selectors;
  existing deleted categories remain readable, and compatible category-value
  mapping and product-only option creation remain available.
- **No stock editing** is introduced. Receive stock and Correct stock stay
  separate. Save still sends the same Edit input and permission checks.
  The change does not touch stock, Firebase, Room schema or checkout authority.

## Try it with sample data

1. Open a product with two photos, a selling price, a selected fitment and a
   storage location. Open **More product actions → Edit details**.
2. Confirm photos and Save are visible without scrolling. Scroll and check
   basic details, prices, category fields and selected fitment/location.
3. Change the selling price, replace one photo, remove another and save.
   Reopen the product and confirm the intended changes, with unchanged stock.
   Repeat with Back instead of Save to confirm unsaved photo changes are discarded.
4. Test a narrow device or 200% text. The controls must remain readable and
   Save reachable while scrolling. Check Owner/Staff access separately.

## Actual Android screenshots

- [Top and existing photos](edit-product-form/actual-412-light-top.png)
- [Prices and warning](edit-product-form/actual-412-light-prices.png)
- [Fitment and locations](edit-product-form/actual-412-light-lower.png)
- [320dp, dark theme, 200% text](edit-product-form/actual-320-dark-large.png)

These are native screenshots with synthetic product images, not generated
mockups. The mockup is a guide to hierarchy; native Material controls keep
their existing theme, labels and accessible touch targets.

## Verification

- The unchanged baseline failed the native regression because Save was not
  displayed when Edit opened. The revised native Edit and New product layout
  tests passed (3 tests, including 8 width/theme/font combinations, retained
  categories, product-specific options, mapping and role-based visibility).
- 165 JVM tests passed; Debug APK, test APK and lint passed.
- 10 actual Android tests passed with isolated local Auth/Firestore, covering
  add/replace/remove, cancel and reopen photos, missing/decode fallback at
  normal and double text, camera recovery, primary catalog and staff access.
- 2 focused Android/Room tests passed for draft repricing and keeping saved
  receipts unchanged. In total, 15 Android tests passed.
- Physical-device and hosted Staging testing have not been performed.
