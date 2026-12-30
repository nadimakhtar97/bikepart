# BikePart Primary Checkout Authority — Implementation Plan

**Current status:** strict primary source implemented; prior allocation architecture is retired. See [current guide](../../sync/primary-checkout.md), [implementation checkpoint](../../sync/implementation-status.md) and [rollout gates](../../sync/live-rollout.md). Historical baseline and phase plan below explain why the decision was made; they are not active rollout instructions.

> **Status:** Approved by Nadim on 29 Dec 2026. Implementation underway. Pre-release clean replacement: Room stays v1, no legacy allocation migration, no permanent dual protocol. No hosted deployment or data reset authorized.
>
> **For implementation:** Follow the repository AGENTS.md; execute sequentially, test-first, with a review and a separate PR per independently verifiable phase. Native execution or subagent-driven execution only as Nadim chooses.

**Goal:** One designated primary installation can sell its entire verified stock online or offline. Secondary phones may sell online only through automatic processing by the reachable primary. Eliminate manual per-product reservations and the 450-SKU limit, without independently selling the same stock twice.

**Architecture:** The primary installation is the sole stock-commit authority for the shop, including when connected. Its durable Room transaction ledger serializes every inventory-changing operation; the cloud receives an epoch-fenced, idempotent projection and relays immutable requests from authorized secondary devices. Reachability is only a UI signal, never a transfer of ownership.

**Stack:** Kotlin, Compose Material 3, Room, WorkManager, Firebase Auth, Firestore, trusted Firebase Functions. Reuse the existing sale identity, receipt history, outbox, stock movement and access/session checks, rather than creating a parallel receipt engine.

**Design basis:** Nadim's agreed strict single-counter design plus mediated secondary checkout and lost-phone reconciliation. Current develop inspected at 3c9bd024e72d0ac8ea92bd51cabc0fdfc7fb849e. The earlier background access recheck design is a separate concern, not authorization to weaken permission checks.

## 1. The decisions in plain language

| Situation | Primary phone | Secondary phones |
|---|---|---|
| Primary connected, healthy and caught up | Can complete checkout and stock changes | Can send online checkout or stock-change requests; primary automatically processes valid requests |
| Internet lost on primary | Can sell verified local stock, offline | Browse and save drafts within existing permissions; no independently completed sale or stock change |
| Secondary offline | Primary continues as usual | Draft only, no checkout/stock change |
| Primary unreachable, process killed, or access under unresolved denial | No remote processing; offline local checkout only if already legitimately authorized and local evidence is valid | Request waiting/unknown; never complete locally |
| Primary reconnecting | Reconcile its durable local outbox, then resume accepting secondary requests | Wait until primary is ready |
| Lost phone or replacement | Freeze authority and reconcile | No replacement activation until reconciliation is confirmed |

Example: ten brake pads. Both counters see a projected ten; only primary can consume them. Secondary requests two while connected; primary commits two, leaving eight. Primary loses internet, sells five offline, leaving three. Secondary cannot sell independently. After reconnect, the server projects three. No manual per-SKU quota.

**Critical distinction:** "Ten available" on a secondary is a snapshot for browsing, not an offline grant. There is no double grant: sole ownership is the whole verified local stock ledger. When primary is online, secondary requests go through it; the server must not perform an independent direct checkout. A heartbeat cannot prove that a phone has not just disconnected, so it must never unlock a second stock writer.

## 2. Baseline and exact change boundaries

Historically, the retired system reserved manual quantities in Firestore `offlineCheckout/current` and `stockBalances/{productId}`, then projects allocation into Room.

- `app/src/main/java/com/nadim/bikepart/sync/StockSync.kt`: `assignOfflineAllocation`, active designation listener, stock projection, outbox.
- `app/src/main/java/com/nadim/bikepart/sync/StagedStockCheckout.kt`: staged online and offline submission; currently checks unreserved or allocated quantity.
- `app/src/main/java/com/nadim/bikepart/ShopRepository.kt`: `checkoutCompletion`, cart-origin check, online/offline selection and lost-response behavior.
- `app/src/main/java/com/nadim/bikepart/shop/Shop.kt`: preparation, receipt atomic transaction, offline allocation and pending projection.
- `app/src/main/java/com/nadim/bikepart/ShopViewModel.kt`: permission/session fences, admin controls and checkout.
- `app/src/main/java/com/nadim/bikepart/ui/settings/OfflineCheckoutControls.kt`, `SyncStatusRoute.kt`: existing manual allocation UI.
- `app/src/main/java/com/nadim/bikepart/ui/carts/CartEditorScreen.kt`, `ui/products/ProductDetails.kt`, `ui/checkout/CheckoutRoute.kt`: availability and receipt UI.
- `firestore.rules`, Functions runtime, current live mutation endpoints, backup/restore and setup: all stock-affecting paths must be audited; no old client, catalog mutation, raw SDK or administrative shortcut may bypass the authority contract.

Existing cart origins and original installation IDs are important. Secondary requests must preserve cashier, origin device, cart UUID, reviewed edit version, quoted prices, tender, customer, and receipt daily display semantics. They must not impersonate the primary cashier or invent a second receipt. Existing primary/secondary identity is installation-specific, not just a Google UID; multiple phones can use the same account.

## 3. Proposed protocol and data model

### Authority record (one per shop, not 50,000 grants)
Use a new protocol version and distinct authority record; proposed Firestore path under the existing shop document: `checkoutAuthority/current`.

Fields: datasetId, lifecycleEpoch/fence, authorityEpoch (monotonic), primaryInstallationId, authenticated device credential binding, activation state, verified high-water sequence, projection state. Store membership/permissions remain separate. Server time and presence are diagnostic only. New installation, replacement, dataset change or restore invalidates old authority evidence.

States: UNCONFIGURED → PREPARING → ACTIVE → DRAINING → RETIRED or RECOVERY_REQUIRED. The active epoch never changes just because connectivity changes. Activation requires verified local baseline and explicit admin action. For clean pre-release cutover, retire old stock mutation routes before new activation. No legacy allocation migration is needed.

**Security boundary:** a publicly visible phone code or client-supplied installation ID is not proof of identity; bind a registered installation to a device-bound key and a trusted backend authentication challenge. Validate current Firebase user, role, shop, dataset, epoch, signed canonical request, operation ID and replay protection. Use scoped credential and server-side verification; do not treat App Check alone as installation identity. Use synthetic emulator credentials for tests only. Do not store private keys in Firestore, backups, logs or Git.

### Primary ledger
Room is authoritative for the active epoch. Add a durable authority record, monotonic sequence and mutation journal to the existing schema (pre-release schema policy: v1 until first production release, preserving intended schema constraints; recheck before implementation). Reuse existing outbox and receipt tables where appropriate. Every accepted stock mutation, receipt, cart completion and pending publication is committed in a single Room transaction under the current generation and authority epoch.

No stock-changing writes from other devices directly, including arrivals, opening stock, corrections, archive/delete lifecycle operations that affect stock, restore, imports, and stock adjustments. Secondary requests for these operations may be supported when primary reachable, only after permissions and validation. While primary disconnected or old authority uncertain, they remain uncommitted. Pure non-stock catalog edits and drafts can continue according to existing permissions only if they cannot invalidate a stock transaction; otherwise route through primary or block.

### Secondary request
Proposed `checkoutRequests/{cartId}` (separate transport from legacy direct checkout): immutable operation ID, canonical payload fingerprint, original actor UID and installation, cart revision, dataset/epoch, requested lines/quotes/cash, request creation time and state. Server validates creation, no direct stock mutation by secondary; primary fetches eligible requests and verifies current request authorization and session.

State machine: REQUESTED → CLAIMED → COMMITTED / REJECTED / CANCELLED. An expiry/cancel can prevent an unclaimed request, but timeout after claim is UNCERTAIN and requires recovery. Never allow a second sale or retry using a fresh cart ID. Same request ID and fingerprint returns the same outcome; mismatched payload is rejected. Persist primary's processing state before applying work so restart can recover. One ordered Room ledger for local and remote operations.

**Primary operation flow:** verify claimed remote request while connected, or validate primary local offline evidence; revalidate cart, role, product lifecycle, stock; atomically create immutable receipt and decrement; journal one operation ID and sequence. If network is lost after claim/commit, retain the local result; secondary waits for the original verified server result, not an invented success. After reconnect, replay in strict epoch + sequence order. Cloud atomically publishes receipt marker and corresponding stock projection with matching prior sequence; duplicate operation is a no-op, out-of-order fails/retries, conflicting fingerprint quarantines. For multi-line larger transactions preserve existing staged checkout guarantees and bound processing without exposing partial sales. Secondary applies the confirmed receipt idempotently to its local history; it does not deduct stock independently (apply authoritative projection).

During reconnect, do not process new secondary operations until outstanding primary mutations are reconciled and current authority verified. Request arrival via listener/push/foreground-active counter is a best-effort optimization. Android background scheduling is not a guarantee of immediate delivery; keep a clear "primary unavailable" state and a timeout/lookup action. No secret polling assumption.

**Cashier behavior:** save draft, confirm reviewed cash, send request; show pending and prevent duplicate taps; do not hand over goods / mark completed until confirmed. If result unknown, look up original request and receipt. Allow cancel only when confirmed unclaimed/cancelled, otherwise wait for resolution. For local primary completion, show “Saved on primary · sync pending” for unsynced receipt.

## 4. Failure modes and recovery

- Primary loses connection after secondary sends request: no independent secondary sale. It waits; if primary claimed/saved before disconnect, same receipt syncs later. Never auto-create another sale.
- Local Room commit succeeds but process dies before publication: journal+receipt survive; restore and publish exactly once.
- Server commits but acknowledge fails: lookup same original ID/sequence and reconcile; never rededuct.
- Two secondary requests and one last item: primary serializes; exactly one succeeds.
- Role/account/dataset/epoch/reinstall/restore change: invalidate authority and stale callbacks; explicit denial fails closed. A genuinely offline phone cannot know a new remote revocation until it reconnects. Do not permit a retired phone to publish as current authority.
- Primary lost, unsynced records not replicated: no software can reconstruct exact missing receipts from nothing. Retire old epoch, freeze, reconcile synced receipts, count real stock, record explicit recovery adjustments; activate new epoch only after admin confirmation. Old physically disconnected phone may still display obsolete offline state; operationally remove it from counter use. Reject stale-epoch automatic publication; late recovered receipts go through manual reconciliation, never silently merge into replacement stock.
- Old backups must not restore authority credentials or active epoch. Recovery establishes clean verified authority, not a new device pretending to be the old installation.

## 5. 50,000 SKU scaling strategy

Remove per-SKU manual quota from the active new protocol. Grant authority at shop/installation/epoch scope, not a bulk allocation document or write per item. Initial setup loads verified stock snapshot via bounded, paginated, resumable reads and validates a completion marker; normal sync projects changed SKUs only. No giant transaction that touches every SKU and no fixed 450-product limit. Preserve Firestore per-SKU balance projection plus existing receipt history. Use bounded request pages, indexes on state/epoch, change cursors, retry with backoff and durable idempotency. Measure on a realistic synthetic 30k and 50k catalog; compare initial transfer time, memory, read/write counts, checkout latency and backlog drain. Do not promise performance before measuring.

## 6. Implementation phases (reviewable source and verification history)

**Every phase:** write named RED tests; verify they fail for the expected missing behavior; implement minimal changes; run focused tests + full relevant build/CI; document plain-language review and limitations. Keep new paths inactive until end-to-end cutover. Review exact current develop before branching. No merge, hosted deployment, production data, secrets, or reset without separate approval.

### Phase 1 — Pin existing behavior and authority spec
- [x] Read repository docs/AGENTS, current rules, legacy checkout and stock mutation entry points and usage; enumerate every writer including Functions, backup restore, product creation, deletion and console workflows.
- [x] Add focused synthetic contract tests: designated vs non-designated identity, same Google UID different installs, one remaining item, offline sale/retry, lost response, generation change. Baseline must establish current behavior (manual grant, 450 cap).
- [x] Write design ADR and policy table. Explicitly document request transport, identity model and receipt representation; don't enable new schema paths yet.
- [x] Verify existing JVM/Functions tests and relevant emulator tests on exact develop. Commit docs and characterization tests.


Phase 1 evidence: docs and baseline tests completed; 153 JVM, 177 Functions tests and 5/5 targeted Android tests pass. Two pre-existing restore recovery-copy failures reproduced on exact develop; recovery work remains required. See the [review note](../../reviews/primary-checkout-authority-baseline.md).

### Phase 2 — Authority identity, epoch and server rules
- [ ] New backend module `functions/src/checkoutAuthority` (align real Functions layout after inspection); add authoritative record/read APIs and device enrollment/challenge validation. Add Firebase rules tests that secondary cannot write raw stock/sales or choose epoch, same UID cannot impersonate primary, retired epoch rejected, admin-only activation.
- [ ] Create Kotlin `sync/CheckoutAuthority.kt` model and typed states; retain current server permission and dataset fences. Persist only enrollment proof/epoch metadata in Room; key material outside backup.
- [ ] Test create/activate/retire idempotently, role revoked, lost device, reload and same UID distinct installations. Negative direct Firestore write cases must be rejected by deployed schema rules in local emulator. No runtime activation yet.

Phase 2A implements the offline device key/proofs, trusted enrollment/preparation helpers and legacy-writer fences. It remains inactive: Phase 2B must verify real Auth transport, current authority/readiness state, Android enrollment integration and explicitly gated activation with the ledger. No authority state is created by the shipped entry point yet. See [security review](../../reviews/primary-checkout-authority-security.md).

Phase 2B verified inactive authenticated callable transport, sanitized status and Android enrollment client with real local Auth/Functions and Android Keystore; initial activation and retirement deliberately remain the ledger/recovery phases. Since Nadim explicitly chose a clean pre-release baseline, the first activation must verify a genuinely empty shop and an enrolled primary ready with that exact baseline. Existing stock/receipts are refused, not silently deleted; reset of any hosted test dataset needs separate approval. Lost or replaced primary recovery remains Phase 6. [Transport review](../../reviews/primary-checkout-enrollment-transport.md).

### Phase 3 — Primary durable transaction ledger and outbox
- [ ] Test `primaryAuthorityAllowsFullVerifiedStock`: 50k SKU baseline, product A stock 10, sale 10 accepted once; next sale rejected, no per-SKU allocation row needed.
- [ ] Test simultaneous local operations, competing sale/correction, product archival boundary, Room transaction rollback and process restart.
- [ ] Refactor existing `Shop.kt` checkout and `ShopRepository.kt` routing to single authority transaction, adding an epoch-scoped journal and monotonic sequence; preserve sale/cart UID and immutable receipt. Keep old mode separate while inactive.
- [ ] Implement verified publication with stable sequence + operation identity; repeated publish returns same receipt, wrong epoch/fingerprint/sequence fails safely. Test remote projection and stock exactly once.
- [ ] Verify full Room test suite and local Auth/Firestore/Functions integration.

Phase 3A local Room transaction complete: full-stock signed receipt journal, bounded checkout queries, persistent denial and ordered acknowledgement, device-only backup exclusion; 23 API37 checkout regressions passed. Phase 3B verified empty server and Room activation, atomic signed sale projection, and real Android lost-response recovery (26 API37 tests) complete: [server activation](../../reviews/primary-checkout-empty-activation.md), [server publication](../../reviews/primary-checkout-sale-publication.md), [Android integration](../../reviews/primary-checkout-android-publication.md). Phase 3C core complete: primary-only arrival/correction, product creation and lifecycle through the signed Room journal and atomically ordered server publication. Actual local Auth/Firestore/Functions + API37 test confirms 10-unit opening, a local sale of 3 before publication, delayed opening and lifecycle evidence, and exact retried publication. See [stock movement](../../reviews/primary-checkout-stock-movement-publication.md), [server catalog](../../reviews/primary-checkout-catalog-publication.md), and [Android catalog](../../reviews/primary-checkout-android-catalog.md). The 50k workload, runtime routing and full release acceptance remain later gates. [Ledger review](../../reviews/primary-checkout-room-ledger.md).

### Phase 4 — Mediated online secondary checkout
- [ ] Add request transport and primary request processor in dedicated Kotlin sync modules; typed states and canonical payload validation in trusted backend. Use existing cart ownership, cashier permissions and outbox, adapt foreign-origin receipt application explicitly instead of bypassing guards.
- [ ] Test two secondaries compete for last piece; primary local checkout interleaves; primary disconnects before claim, after claim, after Room commit, after remote commit; secondary reconnect/restart; old request cancel/retry; revoked membership.
- [ ] Implement pending UI, status lookup by original cart ID, and confirmations only after verified result. No manual per-request admin approval. Primary owner sees pending, accepted and rejected requests; no approval popups.
- [ ] Local emulator multi-device test: distinct installs signed into same account and distinct authorized staff accounts; 1 receipt + 1 stock deduction, exactly once.

### Phase 5 — All stock-changing paths and user experience
- [ ] Ensure arrivals, opening stock, corrections, lifecycle/restore/import cannot bypass primary authority; while primary unreachable block requests from independently mutating stock. For secondary online, mediate stock-change requests with stock-specific permissions (or explicitly disable unsupported ones).
- [ ] Replace manual allocation screen with Admin primary device selection (the owner or authorized staff may log in on that installation; no Admin login required), current primary, verified/connected/recovery state, pending-primary mutations and requests. Display current stock projection separately from checkout readiness; explain stale snapshot when primary unreachable.
- [ ] Checkout CTA and stock controls reflect readiness; drafts remain enabled where permitted; no deceptive “online means safe” UI. Add Compose accessibility, 200% text, process recreation, resume tests; exact permissions retained.
- [ ] Keep photo sync/backup unchanged except necessary authority boundaries. Verify current UI and relevant existing regression tests.

### Phase 6 — Replacement, scale and guarded clean cutover
- [ ] Test normal primary transfer: stop accepting new requests, drain journal, freeze, revoke old epoch, verify complete snapshot on replacement, activate new epoch.
- [ ] Test lost phone: quarantine pending/late receipts, physical counting, recovery adjustments, explicit admin confirmation, no old-epoch mutation, reinstalled phone cannot silently reclaim authority.
- [ ] Test 30k/50k stock snapshot/bootstrap, pause/resume, bounded reads, single checkout and 1k queued mutations without whole-catalog rewrites; record actual memory/time/Firestore read-write counts.
- [ ] Remove legacy allocation tables, fields, code paths, obsolete documents and manual Offline checkout stock UI. No data migration or dual mode; keep schema v1. Verify on clean disposable local datasets. Old clients fail closed; no auto migration or hosted reset on launch. Activate hosted environments only with separate approval.
- [ ] Full CI, focused Android API37 local Auth/Firestore/Functions end-to-end, regression suite, synthetic staging two real phones after explicit staging approval. No hosted deployment without separate authorization.

## 7. Acceptance test matrix before release

| Test | Required result |
|---|---|
| 10 verified units, primary offline sells all 10 | Exactly 10 sold; no manual allocation, no negative stock |
| Primary + secondary concurrent requests for 1 remaining | One receipt, one deduction; other rejected |
| Primary unreachable, secondary tries checkout/correction/new opening stock | No committed sale or independent stock change; existing draft retained |
| Primary online, secondary valid checkout request | Automatic primary processing, secondary shows original verified receipt |
| Process death after local commit or lost server response | Original operation recovered; no duplicate receipt/stock |
| Same Google UID on two installations | Only registered primary credential can publish authority mutations |
| Lost phone with unsynced sales | Freeze, recovery count, audited adjustment, explicit new epoch, late old writes rejected |
| Access denial/account/generation change | Old grant and callbacks cannot re-enable operations |
| Large catalog | No 450 cap or per-SKU grant setup; measured bounded operations |
| Legacy direct client attempts write after cutover | Rejected; synthetic receipt invariants remain intact |

## 8. Review before implementation

This is a meaningful architecture change, not merely removing the quantity field. Recommend six sequential PRs (or smaller stacked sub-PRs if needed). Phase 1 first, then protocol and security, then local stock transaction, secondary requests, UX, clean cutover/recovery. Keep new runtime gated off until all strict invariants pass. Primary might be asleep/process-killed even while the internet is available; secondary checkout depends on actual primary response, not online icon. This is the intentional availability trade-off.

**Approval recorded:** All six phases approved, with clean pre-release replacement. No hosted deployment or auto-merge.

### Source references
- [Cash checkout flow](https://github.com/nadimakhtar97/bikepart/blob/develop/docs/agents/flows/cash-checkout.md)
- [Receipt boundary](https://github.com/nadimakhtar97/bikepart/blob/develop/docs/sync/receipt-boundary.md)
- Retired StockSync (removed)
- Retired staged checkout (removed)
- Retired Offline checkout controls (removed)
