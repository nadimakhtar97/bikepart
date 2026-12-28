# Cart stock cap and whole-line removal implementation plan

**Goal:** Draft Sale plus controls stop at the available stock; remove a whole product line from its own three-dot menu.

**Design:** Use the current on-hand product quantity and buffered cart quantity to disable plus in the Compose editor and reject late or repeated increment events in the real ViewModel and isolated Debug demo. A whole-line action sends quantity zero through the existing cart draft autosave. No repository stock, checkout, sale permissions, stale edit/retry, or database behavior changes.

**Constraints:** Keep other draft lines, their quoted prices, customer fields, stock, and receipts unchanged. A last-line removal leaves an empty draft. Archived/deleted lines remain removable; they are not incrementable. No automatic clamp or new mutation from a stock refresh.

- [x] Establish Red: actual MainActivity staff/admin cap tests and UI menu tests fail on the old implementation; run on the coordinated synthetic AVD only.
- [x] Use the same increment predicate in CartEditor, ShopViewModel and DemoShop (valid current positive quantity strictly less than current available product quantity).
- [x] Route the per-line overflow action through a dedicated remove callback into existing zero-quantity edit and autosave; preserve buffering and authorization.
- [x] Verify 360/412dp, light/dark, 100/200% font, disabled plus, enabled minus and popup; verify rapid events, archived/deleted removal, retained lines/quote/customer/stock/no receipt and last line persists as empty.
- [x] Run JVM, lint, Debug assembly, device-test assembly, actual isolated AVD regressions, and review scope. Open one PR to develop; reference #172 as partial overlap without modifying it.

## Verification record

- Red: all 11 new device cases failed on the unchanged app: eight enabled-Plus
  assertions, one 12-tap Staff run (quantity 15 instead of 5), two missing
  per-product menu cases.
- Green: all 11 passed, plus existing stale cart, lifecycle and deleted-line
  repository regressions. In the first wider run 45/46 passed; the unchanged
  legacy test selector used Cart N instead of current Draft N. Correcting that
  test selector gave 1/1 on rerun, so all 46 device regressions passed.
- Full JVM suite: 148 passing; lint 0 errors (223 warnings, one hint); Debug and
  device-test APK assembly passed. Tests used disposable API 37 and synthetic
  local Auth/Firestore; no hosted shop or physical device was used.
- A synthetic cart screenshot confirmed the disabled Plus and visible per-item
  overflow; the existing save diagnostic is unchanged.
