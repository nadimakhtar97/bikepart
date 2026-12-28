# Product details overflow cleanup

User goal: remove the standalone Edit pencil and bottom Archive/Delete action cards; put all product management actions in one existing three-dot menu. Preserve daily Receive/Correct/Preview labels, threshold, gallery, and independent history disclosures. Compact inactive/deleted states into the summary; show lifecycle actions at the bottom of the menu with explicit confirmation, exact existing archive/delete safety messages, and Admin-only restore where applicable. Confirm before invoking writes. No changes to archive stock/cart predicates, soft deletion, historical receipts, permissions or domain/backend. Preserve block reason at the owning transaction; a failed confirmation must not imply success. Menu/dialog must close or fail safely when role/product changes or busy.

Base exact #308 (6fddeff), which itself depends on #306. Keep template hidden by default, explicit Debug testing override only. Review this diff separately and merge/retarget each prerequisite and verify fresh CI by user approval; never merge or deploy here.

## Real synthetic screenshots

| 320dp, light menu | Archive confirmation | Delete confirmation |
| --- | --- | --- |
| ![One action menu](menu-light-320.png) | ![Archive exact requirements](archive-light-320.png) | ![Delete retains records and warns about drafts](delete-light-320.png) |

The light captures render the production route at a 320dp fixture width. The following captures are from the actual authorized MainActivity with Android's **system** font scale set to 200% and Dark theme (the font was restored to 100% after the isolated test).

| Product details, no edit pencil | Overflow | Archive dialog |
| --- | --- | --- |
| ![Product summary](details-dark-system-200.png) | ![Large text management menu](menu-dark-system-200.png) | ![Large text archive dialog](archive-dark-system-200.png) |

| Delete dialog | Shorter bottom / history | Actual deleted-product detail |
| --- | --- | --- |
| ![Large text delete dialog](delete-dark-system-200.png) | ![History and retained threshold, no lifecycle cards](history-dark-system-200.png) | ![Retained read-only status and history](deleted-detail.png) |

## Results

- RED on exact #308 stacked baseline (`6fddeff`), through verified MainActivity Stock → Product details: expected absent standalone Edit action, baseline exposed exactly one toolbar Edit node.
- GREEN **16 unique API37 tests** across targeted aggregate and revised exact reruns: actual Admin overflow/archive cancel (Room snapshot unchanged) and confirm; actual Staff Edit, archive cancel and access revocation during Delete (no mutation); actual delete cancel/confirm and Admin restore (same live quantities, existing cart lines, receipt, and product identity); actual 200% Android system-font Dark menu/dialog, individual history disclosure and no lower lifecycle cards; actual stock-blocker and archive/reopen with retained history; actual prior cart line removal after soft deletion; three component presentation tests (eight width/theme/font combinations, independent gallery, daily actions, threshold and history pagination/permissions); all five archival domain tests (stock recheck and cart reduction, concurrent writes, rollback, stale mutation denial and receipt/history retention); both #308 Admin/Staff template-disabled/copy/scanner workflows. The normal Debug template feature remains disabled; its explicit test-only override remains unchanged but was not rerun in this PR.
- Two stale tests were independently reproduced on the exact pre-change #308 APK/test APK: old lifecycle workflow timed out waiting for New sale with no verified shop fixture; old archival test expected the word “archived” although unchanged production rejection is “This product is inactive. Choose an active product.” Corrected to a verified fixture/current selector and the actual inactive message, preserving all domain rejection/rollback/identity/stock/receipt assertions. One older cart workflow additionally required the current displayed customer-label row and the already-merged product-row overflow Remove product selectors; after correction, its exact targeted rerun passed.
- **149/149 JVM tests**, Debug and instrumented-test APK build passed. Existing actual route regression selectors are migrated to the new overflow; the complete instrumentation suite was not rerun.
- No real devices, real shop data, deployed Firebase, Drive, sync protocol, schema, domain contract or production/staging deployment. No main/develop merge.
- Final Android lint passed. APKSim startup and Admin Demo → sample Product Details smoke also passed. The offline Demo is a separate simplified UI (no real management menu), so the actual authorized route was exercised in API37 instead.
