# Remove redundant Draft editor menu

User intent: save/return should happen automatically through Back; intentional deletion should remain available without losing meaningful drafts. The current Save and return menu item is exactly `pause = ::back`. `ShopApp.back` only discards a newly opened untouched blank draft, checks edit version/name/phone/address/quantities, and otherwise calls `flushCart`; `flushCart` waits for pending autosave, retains typed input on conflicts/failures, and navigates only on success. The Drafts list already has per-row Delete draft with explicit stock-unchanged confirmation and captured version, plus long-press multi-select deletion. Remove the duplicate toolbar menu, dead callbacks, editor dialog/strings; do not alter Back or list behavior. Checkout, cart lines, sales, stock and permission logic remain unchanged. Debug Demo uses existing `demo::back` and list removal, no data behavior changes.

Base exact #304 `adfdb25` because its new CartRoute test directly depends on the signature and changes the adjacent footer. Keep FAB guard and measured placement unchanged. Merge #304 first, retarget and verify fresh develop CI for this separate draft PR.

## Deletion permission parity

The existing editor allowed deletion with Checkout permission, but the list action accidentally used an Admin-only write. Removing the editor menu without fixing that would strand checkout-authorized Staff. The list now calls the same Checkout-authorized write, retaining the existing visibility, actor/version checks, pending-sync safeguards and confirmation. The version is captured when the dialog opens; a stale update or revoked permission cannot discard the draft. No change to stock, checkout, receipt, persistence or remote protocol.

## Verification

- RED on exact #304 baseline: toolbar `Draft actions` exists; checkout-authorized Staff cannot confirm deletion via list. Disposable local debug data was cleared only to remove stale test authentication after restarting local emulators.
- GREEN: 17 unique focused API 37 instrumentation cases passed across the aggregate and final exact rerun. Three final editor cases verify both Back paths for untouched preview, meaningful customer-only/name/phone/address and item quantities, and SQLite flush failure retaining buffered input without navigation until retry. Staff list confirms cancel, delete, stale version refusal and revocation; stock unchanged. FAB, Drafts list, one-tap picker and customer-contact discard regressions covered. An earlier meaningful test tapped Back while busy; waiting for its existing enabled state passed on the final rerun. Full instrumentation suite not run.
- 148 JVM unit tests, Debug APK and instrumentation APK build, lintDebug passed. No hosted Firebase, physical phone, release or live data tested.
- APKSim synthetic Staff Demo smoke: New sale shows no toolbar menu and retains Add items FAB/checkout; Back returns to list. Actual persistent Back/deletion behavior covered by API 37 instead, as Demo uses different in-memory preview behavior.

Actual synthetic API 37 screenshots (fake customer only):

- [Blank draft with no action menu](empty.png)
- [Customer-only draft](customer.png)
- [Existing list deletion confirmation](list-confirmation.png)
