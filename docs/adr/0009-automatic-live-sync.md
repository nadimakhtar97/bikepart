# Automatic Room-first live sync

> Superseded in part by [ADR 0010](0010-remove-legacy-sync-protocol.md) for the removal work; the decision text below is unchanged.

- Decision date: 2026-12-06
- Status: accepted design; implementation and production activation are separately gated.
- Scope: automatic bidirectional shop-business replication, including unfinished carts; not a production deployment approval.

## Context

BikePart already has catalog listeners, durable queues, stock transactions and
private photo synchronization. Catalog publication/readiness gates, manual
connection flows, same-field review semantics and incomplete business-record
coverage prevent the intended automatic workflow. Firestore SDK offline caching
alone cannot implement recorded-edit-time conflict resolution across Room and
Firestore, or retain raw console deletions while every phone is offline.

## Decision

Keep Room as the only UI/domain read source. A permitted local mutation and its
immutable outgoing intent commit in one Room transaction, including before the
first remote publication. Synchronize at the earliest authorized opportunity;
apply validated remote commits and the receive checkpoint atomically to Room.
No network work belongs inside Room transactions or composables.

Approved business decisions:

1. Synchronize all shop business records, including unfinished carts. Keep device
   preferences, credentials, queues and checkpoints local. A full table policy
   is in the [protocol](../sync/live-protocol.md).
2. Resolve mutable descriptive fields and cart draft fields by recorded-edit-time
   LWW. Independent scalar fields merge independently; category/attributes,
   ordered photos, fitment/location sets and complete cart lines/quotes are
   coherent groups. Ordinary overlaps do not require Admin selection.
3. Delete products by durable synchronized tombstone, distinct from zero-stock
   archival. Preserve stable identity, balances, cart references, receipts and
   history. Only an authorized explicit newer restore clears deletion.
4. Keep private Google Drive photos with `drive.file` consent during verified
   Admin account setup, followed by automatic startup/resume. Remove the separate
   photo-connect workflow only when its replacement is verified. Consent denial
   must not block text edits or discard work. Cross-account Drive sharing is not
   implied or authorized.
5. Order edits by `(editedAtMillis, counter, actorId, operationId)`, not upload or
   acknowledgment time. Persist the stamp once at local commit. Detect excessive
   future skew and retain quarantined work; offline clocks cannot establish
   provably correct real-world chronology.

Use a backend-managed v2 dataset/epoch marker, immutable app requests and results,
audience-separated accepted heads and complete immutable commit batches. A
Cloud Functions bridge validates app requests and designated console CRUD,
normalizes hard deletes to durable tombstones, and reconciles missed/duplicate/
out-of-order notifications. Console timestamps come from the source event, not
function execution. Mirror tokens are trusted only with a matching full payload
digest; mirroring cannot overwrite an unprocessed newer console edit.

The [protocol](../sync/live-protocol.md) specifies exact paths, request fields,
types, validation, state transitions, audience boundaries, atomicity and table
coverage. The [console guide](../sync/console-editing.md) limits supported edits.
IAM administrators bypass Firestore Security Rules; arbitrary raw financial or
internal-document corruption is not a supported edit API or a reversible action.

### Historical attribute values: explicit whole-group LWW decision

The user explicitly chose **“Keep whole-group LWW”** after reviewing the risk of
a stale device submitting a newer-stamped empty/truncated history array. A
product's `categoryAttributes` group includes category, active attributes and
historical attribute values. A newer explicit history array replaces the accepted
array, including intentional truncation or clearing; an older group cannot
restore removed entries. Do not union history automatically or introduce a
mandatory separate clear-history command. The wire format does not distinguish
intentional clears from stale newer full-group submissions; that tradeoff is
accepted. Existing category-move validation still retains displaced active
category values in that move. Financial/audit stock and receipt immutability is
unchanged.

### Financial and cart safety

Stock remains transactional under [ADR 0006](0006-allocate-stock-for-offline-checkout.md).
Never LWW a stock balance, completed sale, allocation proof or receipt. Preserve
operation IDs, staged holds, lost-response receipt recovery and permission checks.
Extend authorized immutable history projections without replaying stock effects.

The approved conservative product-lifecycle barrier is shop-wide: an accepted
live-to-deleted product transition atomically advances the trusted checkout fence.
Pending online attempts capture its epoch/revision and must still match at final
receipt publication. Any deletion therefore requires even unrelated pending online
checkouts to review/reload and explicitly retry; do not silently renew an in-flight
attempt. Already-committed receipt recovery and proof-backed completed offline
sales remain valid. See [the lifecycle contract](../sync/product-lifecycle.md).

Share draft carts but retain checkout authority on their origin installation.
Cart IDs remain stable; origin plus cart number distinguishes two phones' Cart 1.
Sharing does not transfer checkout authority. Server checkout verifies the
accepted cart version/line digest and origin. Receipt commit and terminal cart
completion are atomic. Completion/discard dominates later draft edits. Offline
checkout still requires designation, allowance and installation proof. Deleted
products in saved carts remain explainable and removable but cannot be sold.
Carts still reserve no stock under [ADR 0005](0005-cap-unfinished-carts-at-on-hand-stock.md).

### Coordination and recovery

Extend the repository, foreground coordinator and existing WorkManager recovery
boundary from [ADR 0008](0008-coordinate-sync-in-repository-and-workmanager.md),
including the shared drain mutex and active Room generation guards. Do not add a
second independent worker. Recheck current actor, membership, dataset, epoch and
permissions; retain pending work through revocation, process death and restore.
Foreground sync is near-real-time, background catch-up opportunistic, not a
continuous execution guarantee. Non-manual status and necessary offline-stock/
reconciliation controls remain even when manual publication screens retire.

## Supersession boundaries

- ADR 0006: replace phone-local draft visibility, Spark-only infrastructure,
  legacy-publication readiness and ordinary editable-field conflict review for
  activated v2 shops only. Its financial, proof, allocation and reconciliation
  safeguards remain binding.
- [ADR 0007](0007-sync-shop-records-through-room.md): replace phone-local carts,
  ordinary same-field/possible-duplicate review policy with deterministic LWW
  and stable-ID validation, and replace destructive pre-release catalog reset
  with non-destructive v2 preparation/cutover. Equal titles are not identity
  collisions; do not merge distinct products automatically. Its Room-first,
  stable-identity and access boundaries remain binding.
- ADR 0008: retain orchestration/lifecycle architecture; its legacy queue/conflict
  specifics apply before v2 activation, not as a competing v2 write protocol.

These are policy supersessions, not a statement that existing clients or shops
have switched protocols. Legacy data stays read-only for rollback/audit after
activation; do not leave legacy and v2 as indefinite concurrent writers.

## Consequences and gates

Cloud Functions introduces deployment, region, IAM, operational cost and Blaze
billing prerequisites; no billing upgrade or deployment is authorized here.
Client-only sync cannot honestly provide the approved console-deletion guarantee.

Schema 21, additive migrations, table-coverage assertions, portable version and
tombstone evidence, backend/rules tests, two-Room and two-device integration,
photo consent and existing financial/restore regressions are required before
activation. Record actual results, not skipped checks or inferred readiness.

Follow the [rollout and rollback guide](../sync/live-rollout.md). Block independent
nonempty dataset binding and unknown legacy edit times for explicit reconciliation.
Do not replace Room with an empty remote seed, manufacture migration-time edits,
replay historic sales, or clear data to undo a sync bug. After activation prefer a
compatible fix; old writers require explicit reconciled rollback, never blind
re-enablement.

## References

- [Android offline-first data layer](https://developer.android.com/topic/architecture/data-layer/offline-first): lazy writes.
- [Firestore offline persistence](https://firebase.google.com/docs/firestore/manage-data/enable-offline): transport cache limitations.
- [Firestore-triggered functions](https://firebase.google.com/docs/functions/firestore-events): duplicate and unordered event delivery.
- [Functions prerequisites](https://firebase.google.com/docs/functions/get-started): deployment/billing setup.
