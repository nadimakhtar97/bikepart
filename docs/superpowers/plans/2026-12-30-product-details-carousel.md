# Product Details carousel implementation plan

**Goal:** Deliver the approved photo-first Product Details layout using existing Material 3, Compose and data contracts.
**Spec:** [Approved design](../specs/2026-12-30-product-details-carousel-design.md).

- [x] Extend actual ProductDetailsPresentationTest with hero width/height, vertically ordered grouped detail card and action button layout; run old UI RED.
- [x] Replace compact gallery with Material 3 uncontained carousel; one photo fills the available width, no-photo placeholder is bounded and inaccessible photos never load. Existing fullscreen viewer and count stay. Use source theme spacing and shapes; no autoplay.
- [x] Move fitment, current/historical attributes, opening values and threshold into one shared group. Keep all existing visibility rules and controls. Emphasize selling price and on-hand count; allow long amounts and labels to wrap. Keep identifiers hidden.
- [x] Use standard Material 3 tonal icon/label buttons with adaptive row/column and existing correction dialog. Preserve history routes and callbacks.
- [x] Run Debug, test APK, JVM, lint; actual API37 presentation, gallery, identifier visibility, lifecycle/stock tests. Inspect real synthetic screenshot, review diff, prepare dependency-aware PR. See [actual verification and limitations](../../reviews/modern-product-details.md).
