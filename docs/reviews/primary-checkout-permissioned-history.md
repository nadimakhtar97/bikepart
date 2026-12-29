# Phase 4E.4A: permission-scoped history

The normal shared stock feed never contains private receipts. An authorized
member can load separately verified history without changing current balances.

- [x] Each history page is bounded by sequence count and actual encoded bytes.
  It returns only immutable confirmed sale/movement evidence.
- [x] ReadSales or the original authorized cashier may read a receipt. Other
  sellers receive only a hidden sequence marker, never another receipt.
- [x] Arrival/correction history omits other actor IDs and non-Admin buying
  costs. Admin retains authorized cost evidence.
- [x] The cursor audience is bound to verified account, role and permissions.
  A permission change must start a new audience rather than skipping old data.
- [x] Pinned backend tests and real local Auth/Firestore callable verification.

Android history persistence, worker and UI follow; no hosted deployment.

Verified: 219 pinned Functions tests and one real local callable suite. Own cashier receipt allowed, other receipt hidden until ReadSales grant, old audience cursor denied and revoked member denied. Non-Admin stock movement history omits private buying cost. No Android source change in this PR.
