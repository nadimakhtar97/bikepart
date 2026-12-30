# Primary checkout authority — phase 1

> Historical evidence only. This predates the current strict primary checkout authority and is not an active rollout or stock-write guide. See [ADR 0012](../adr/0012-primary-checkout-authority.md).

The approved design replaces manual offline per-product allocation. This first PR records the design and current safety boundary; no new runtime or hosted activation. Manual quota remains only pending the complete replacement.

| Existing path | Responsibility | Required new boundary |
|---|---|---|
| ShopRepository.checkoutCompletion, Shop.prepareOnlineCheckout, Shop.checkoutOffline | Checkout routing and receipt | Primary transaction; secondary authenticated request |
| StockSync.assignOfflineAllocation, StagedStockCheckout, StockOutboxDrain | Manual reservation; remote hold, commit and retry | Replace quota; ordered epoch-fenced publish |
| Shop.receiveStock, Shop.correctStock | Stock arrivals and adjustments | Primary local or mediated request |
| Shop.createProduct, applyLiveStockInitializations, functions/src/process-request.mjs | Create stock balance and opening operation | Same authority, including lifecycle |
| Shop.deleteProduct, restoreProduct, archiveProduct | Changes to sellable products | Serialize lifecycle writes |
| Shop.applyConfirmedStockUpdates, applyConfirmedSale, applyConfirmedStockOperation | Projection | Never overwrite primary's pending local mutations with older cloud state |
| ShopViewModel.activateSelectedRestore, RestoreActivation.kt, ManagedRestoreStaging.kt | Restore | No cloning credentials or epoch; verified recovery |
| firestore.rules stockBalances, stockCheckoutAttempts, stockOperations, sales, stockCheckoutProofs, offlineCheckout/current, offlineSaleReviews | Direct stock writes and proof | Deny legacy writers in new protocol; trusted verification |
| functions/src/process-console.mjs, tools/firestore/live-sync-migrate.mjs, Admin console | Maintenance and direct data operations | Fence inventory changes; authorized repair only; no hosted migration in this plan |
| OfflineCheckoutControls.kt, SyncStatusRoute.kt | Allocation settings | Replace with primary identity, request state, and recovery |
| ShopViewModel access and Room generation | Account, permissions, current DB | Preserve fences separately from primary authority |

Regression coverage: CheckoutTest (allocation, rollback and concurrent carts), SharedCartCheckoutTest (origin and proof), CheckoutRepositoryTest (lost response), StockSyncOutboxTest (reconnect and durable retry), tools/firestore/live-sync.test.mjs (rules). New PrimaryAuthorityBaselineTest pins the full-allocation limitation and pending consumption when a newer allocation arrives.

Read [ADR 0012](../adr/0012-primary-checkout-authority.md) and the [implementation plan](../superpowers/plans/BikePart-Primary-Checkout-Implementation-Plan.md).

## Verified results (29 Dec 2026)

- 153/153 JVM tests passed; Debug APK, test APK and lint succeeded.
- Functions 177/177 unit tests passed under pinned Node 22.15.1.
- New characterization tests and shared-cart tests: 5/5 on disposable API37 emulator. Full initial focused checkout run was 19/23; all four failures reproduced on the exact untouched develop APK (3c9bd02).
- Two shared-cart failures were stale expected wording ("cart" instead of "draft"). Updated only the test expectation; rerun passed. Two earlier restore recovery-copy failures in CheckoutRepositoryTest (backgroundConfirmationRecoversOnlyTheLocallyAttemptedReceiptForItsCashier and restoreReopensTheActiveGenerationEvenForTheSameDataset) are still unresolved; they must be addressed or retired with verified replacement coverage before recovery activation. No claim of a fully green instrumentation suite.
- No runtime, Room schema, Firebase rules, hosted data or deployment was changed. The current allocation architecture is not removed until the replacement is verified.
