# Edit product form mockup parity

Approved design: [Edit details](../../reviews/edit-product-form/approved-mockup.png).

1. Pin the real Edit route in an Android UI regression: photos first, one persistent
   Save control, two prices on a wide normal-text form and stacked on narrow or
   large-text layouts, no editable opening stock, existing selected data preserved.
2. Reuse the New product layout and avoid a nested scrolling parent. Keep the
   existing form input and mutation paths, including price changes and validation.
3. Keep replace/remove and add photo behavior on the same draft; preserve secure
   camera recovery and Admin-only photo and buying-price access. Keep the original
   category, retired values, category mappings and product-only option creation.
4. Run the exact native screen tests, photo/camera/primary catalog regressions,
   JVM tests and build/lint. Compare real screenshots to the approved mockup.
   Publish a reviewable PR to develop only; no stock, schema, sync or deployment change.
