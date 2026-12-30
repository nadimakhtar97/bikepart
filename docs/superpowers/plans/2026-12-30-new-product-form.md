# New product form implementation plan

> Use test-first native implementation and actual emulator verification.

**Goal:** Match Nadim’s approved [mockup](../../reviews/new-product-form/approved-mockup.png) without changing any product, stock, camera recovery, or authority rules.

**Architecture:** One CreateProductRoute scaffold and one saveable ProductForm state. The create-only layout places photo tools first and scrolls grouped fields independently of a fixed save bar. Edit/template stay unchanged. Existing searchable lookup fields, photo import/permission/camera recovery, and submit callback remain authoritative.

**Tech stack:** Kotlin, Compose Material 3, synthetic API 37 emulator.

## Tasks
- [x] Add a real Compose route test: photo control above title, Save product visible before/after scroll, buying/selling side-by-side at normal wide font and stacked for narrow/large font, existing form values and validation, role-specific fields. Run on unmodified code and observe failure.
- [x] Create-only scroll area and persistent save footer in ProductForm; maintain route lifecycle and IME/insets. Reuse shared ShopGroup and ShopPrimaryButton. Move optional photo section above basic fields; compact preview plus add/source choices using existing launch handlers. Group category fields and present prices side by side only when labels fit. Preserve exact field keys and callbacks.
- [x] Run UI tests, photo workflow and create-product acceptance on disposable emulator; inspect actual first and lower scroll screenshots light/dark/large type against approved reference. Run JVM, lint, Debug and test APK builds. Document deviations and unverified physical behavior.
- [x] Review focused develop PR content and prepare publication; no merge or deployment.
