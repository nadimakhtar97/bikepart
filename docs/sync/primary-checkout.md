# Checkout: one shop, one stock authority

**Current design:** strict primary phone. Manual per-product allocation is retired. The source must be reviewed and tested as one ordered stack before Connected Staging is enabled. This document is not authorization to publish Functions, rules, or an app.

## How a sale works

Think of the primary device as the shop's cash counter and stock notebook. If there are ten brake pads, it knows all ten. There is no duplicate set of ten reserved for another phone.

| Phone | Connection | What can happen |
|---|---|---|
| Designated primary, authorized cashier | Verified online | Commit locally, publish the exact same sale to Firebase. |
| Designated primary, authorized cashier | Actually offline with a verified local grant | Commit locally against the full verified stock and queue the same sale. |
| Secondary, authorized cashier | Online, primary reachable | Send a signed checkout request; primary validates and commits; secondary receives the original confirmed receipt. |
| Secondary | Offline or primary unreachable | Keep the draft/request. Never fabricate a receipt or deduct stock. |
| Any phone | Access check pending, revoked, or uncertain | Do not treat that state as offline permission. |

An Admin selects the installation. The shop Owner can sign in there with their own Google account and Checkout permission. No manual popup approval is required for each secondary sale. A cashier's role and device authority are separate checks. See [Using Sync status day to day](live-sync-explainer.md#using-sync-status-day-to-day) for the exact setup and request labels.

```mermaid
flowchart TD
  S[Secondary online] -->|same request ID| Q[Firebase signed queue]
  Q --> P[Primary verifies permissions and stock]
  A[Primary own checkout] --> P
  P --> R[(Room: receipt + deduction + ordered journal)]
  R -->|when reachable| F[Firebase signed publication]
  F -->|verified result| S
  F --> H[Bounded stock and history projection to followers]
```

Two cashiers requesting the last item cannot each consume it: the primary Room transaction permits only one. Firebase verifies installation key, authority epoch and ordered sequence; retries with the same ID return the same receipt instead of another deduction. An ambiguous response requires recovery, not a new sale. A secondary cashier remains the original receipt owner.

## Inventory and metadata

All stock changes, product opening, archive/delete/restore, and sales use the same authority. An offline secondary can still browse or draft when its permissions allow, but it cannot reduce stock; an online secondary sends an authorized request. Ordinary descriptive edits and new lookup/attribute metadata may still sync, without any stock mutation. A metadata edit cannot create or restore a stock-bearing product.

Firebase client rules deny direct stock and sale reads/writes even before a primary is selected. The callable service exposes permission-scoped signed evidence, stock snapshots and history. Admin-only buying prices and private customer details are not exposed to other cashiers.

No per-SKU quotas or 450-product reservation limit. The primary ledger and followers use paged evidence, stable product IDs and durable cursors. The 50,000-item local emulator materialization and restart tests demonstrate bounded setup; actual hosted network transfer speed is a separate measurement.

## Phone replacement and loss

**Normal replacement:** Admin requests drain. The old phone stops new work, settles admitted activity, proves the last confirmed sequence and seals its local grant. A newly enrolled device prepares verified stock/history, activates under a new authority epoch, and continues the global sequence. The old installation cannot sell again by replaying old credentials.

**Lost or wiped phone:** Admin explicitly retires the lost installation, acknowledges unsynced receipts may be missing, resolves outstanding requests and physically counts stock. Auditable corrections reconcile actual quantities; no invented receipts. Replacement only activates from verified evidence. A receipt that never left the lost phone cannot be recreated automatically. No zero-data-loss promise. Cloud/D2D backup excludes the local database authority material and portable backup cannot clone authority.

## What to verify before Staging activation

- Last unit contention with two secondary requests; offline primary checkout, reconnect and same-ID retries.
- Background request wake, locked/idle physical Samsung, weak connection, response loss, process restart, permission recheck and revocation.
- 50k items: fresh primary/follower, interruption and exact resume, ordered incremental changes.
- Normal drain/seal and lost device with unsynced sale, real count reconciliation; old phone late upload denied.
- Admin selection and Owner checkout, private cost audiences and no manual allocation controls.
- Matching reviewed Functions source, rules, Android build, dedicated Staging account, and explicit approval. Production remains untouched. No hosted data is erased automatically.

See [ADR 0012](../adr/0012-primary-checkout-authority.md), the [interactive explainer](../superpowers/plans/BikePart-Checkout-Architecture.html), and the [implementation plan](../superpowers/plans/BikePart-Primary-Checkout-Implementation-Plan.md).
