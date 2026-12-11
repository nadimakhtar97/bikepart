# Product deletion and explicit restoration

## Scope and rollout

This is the bounded product-lifecycle slice of [automatic live sync](live-protocol.md).
It is not authorization to activate protocol v2, deploy rules/functions, or install on
a live shop phone. The production enrollment/transport gate remains disabled; see
[implementation status](implementation-status.md) for remaining adapters and cutover gates.

## Local business behavior

- A permitted delete sets `products.deleted`, not `archived`, and commits an immutable
  `delete` intent in the same Room transaction. An already-deleted product is a no-op.
- Nonzero stock, product/SKU/QR identities, opening and movement history, receipts and
  unfinished cart lines remain. There is no fabricated stock correction or SQL parent deletion.
- Only explicit Admin restoration clears the flag and queues a newer `restore` intent.
  Ordinary descriptive edits, legacy catalog refresh and delayed deliveries cannot restore it.
- Both commands retain their original operation IDs, actor, body, digest and edit stamp
  across reopen/retry. Missing enrollment holds work locally; another sign-in cannot adopt it.
- Active search, QR/barcode resolution, pickers, receiving and product editing exclude
  deleted products. Read-only detail and history remain reachable through More's archived
  and deleted list. Deletion requires confirmation; restoration is Admin-only.
- A cart containing a deleted product cannot check out. Staff can remove unavailable
  lines one at a time while retaining other unavailable lines unchanged; they cannot add
  such lines or change their quantities. A later stock confirmation must not silently
  remove a deleted line. Completed receipt recovery still wins over stale retry inputs.

## Accepted versions and transport

The backend's `$deleted` group has its own recorded-edit-time stamp. The Android
projection merges that group independently from descriptive fields and newer pending
local lifecycle intents. A newer explicit restore can win; an ordinary edit cannot
implicitly clear deletion. Unseen tombstones are retained as version evidence without
inventing a product, stock balance or opening event. Remote apply does not queue echoes.

A rejected stale product edit first catches up accepted commits, then retires its
optimistic overlay. Otherwise a worker could restore an old visible projection even
though the server has already accepted a tombstone. Rejected work remains diagnostic
recovery evidence with its original body/stamp, not an endlessly retried new edit.

## Approved checkout lifecycle fence

The user approved the conservative shop-wide fence: an accepted product deletion
invalidates **all pending online checkout attempts**, including unrelated products.
This deliberately trades some reloads for a bounded final-commit check rather than
an unbounded read of every product head in a large cart.

- `shops/{shop}/sync/live.checkoutFence` is a backend-managed, checked nonnegative
  integer revision (maximum JavaScript safe integer), initially zero when absent.
  It is not money, stock, a timestamp, or a client-editable counter.
- An accepted live-to-deleted product transition increments it once in the same
  transaction as the accepted head, public commit and operation result. A losing,
  superseded or duplicate deletion must not spuriously increment it. Restoration
  does not decrement/reset it or revalidate an older attempt.
- A new v2 `stockCheckoutAttempts/{saleId}` captures `lifecycleEpoch` and
  `lifecycleFence`. Preparation, staging and final sale publication require that
  pair to match the current active marker. Changing the epoch also invalidates
  old attempts even if the numeric counter happens to be equal.
- A stale pending attempt is canceled and its holds released without a stock
  deduction or receipt. Staff must review/reload and explicitly retry; the client
  must not silently renew the fence on the same in-flight attempt.
- A sale committed before deletion remains immutable. Lost acknowledgments,
  receipt reads and materializing a committed hold are not gated by the new fence.
  Designated proof-backed offline sales and Admin reconciliation remain separate
  financial protocols and are not retroactively canceled by deletion.
- Legacy/unactivated datasets retain their deployed behavior. Old clients lacking
  the required capture cannot start/commit online v2 attempts after cutover.

Implementation and acceptance evidence for this fence are recorded in the current
checkpoint; do not infer readiness merely from this contract document.

## Verification boundaries

Use synthetic data and the isolated demo Auth/Firestore/Functions project. Check
local transaction failure/rollback, persisted intents, actual exported console
triggers, two independent Room files and the real application ViewModel/navigation
path. Parameterized component checks cover Light/Dark and normal/double text size;
they do not establish physical camera, printing, or TalkBack hardware behavior.

Preserve the deletion-after-hold-before-commit reproduction until the final fence
regression passes. A normal stock-entry guard is insufficient: a hold can be valid
when staged and become stale before the final immutable receipt is published.
