# Remove the legacy v1 sync protocol

> Historical decision for the earlier catalog/price migration. The old migration/erase CLI and direct stock paths are now retired under [ADR 0012](0012-primary-checkout-authority.md). Do not run the earlier operator commands.

- Decision date: 2026-12-12
- Status: accepted.
- Supersedes in part [ADR 0009](0009-automatic-live-sync.md).

## Context

BikePart ran two write protocols. The v1 protocol was a Room catalog generation and
checkpoint plus a `roomCatalogEdits` intent queue, `catalog_sync_outbox`,
`catalog_confirmed_prices`/`catalog_confirmed_aliases`/`catalog_mutations`, a
selling-price proposal queue, a manual catalog cutover export, Firestore client
write paths (`catalog`, `roomCatalogEdits` head/records/receipts, `priceEdits`,
`imports/initialCatalog`, `sync/sellingPrices`) and
`tools/firestore/catalog-cutover.mjs`. The v2 live protocol (`sync/live` marker,
`liveGenerations`, `live_sync_outbox`, Cloud Functions commit path) already
supersedes it end to end. Keeping both meant two writers for catalog and price
data, ambiguous stock baselines and duplicate receipt risk.

## Decision

The v1 protocol is removed, not flagged off. Specifically:

- The v1 Room catalog reader/wire/apply stack (`RoomCatalogSync`,
  `RoomCatalogWire`, `ApplyCatalogRecords`, `ConfirmedCatalog`) is deleted.
- The selling-price sync engine (`SellingPriceSync`) is deleted.
- Room schema 24 drops exactly four tables (`catalog_sync_outbox`,
  `catalog_confirmed_prices`, `catalog_confirmed_aliases`, `catalog_mutations`)
  through the additive `SHOP_SCHEMA_23_24` migration using `DROP TABLE IF EXISTS`,
  with no destructive fallback.
- The Firestore client write surface for those collections is gone.
- The cutover tooling and the `--legacy-intents` migration mode are gone.

v2 is the only catalog and price write protocol.

### Kept on purpose

- Room-side `catalog_receive_checkpoint` (now the v2 stock-gate source) and
  `catalog_stock_confirmations` (local stock evidence written by the receipt
  engine) remain; they are not legacy writers.
- Firestore-side read-only seed evidence remains: `roomCatalog/active`,
  `roomCatalog/cutover`, `roomCatalogGenerations/{generation}/pages/{page}`, the
  read-only `roomCatalogEdits/{generation}/records/{key}` sub-collection that the
  stock-head initialiser and rules validators read, and the `photoSync/{datasetId}`
  owner and folder settings.

## Consequences

- A shop phone still on the pre-v2 build loses catalog and photo writes with no
  replacement, so the removal build may not ship to a shop until the v2 marker is
  active and every phone runs the Phase-A build.
- Data rollback is a verified restore, not a flag flip. Legacy Firestore
  generations stay read-only migration evidence and must never be re-enabled as
  writers.
- `LegacySurfaceAllowlistTest` fails if any forbidden symbol, table, rule path or
  tool returns.
- The backend contract and the marketing-free operator docs remain in
  [the live protocol](../sync/live-protocol.md) and
  [the live rollout guide](../sync/live-rollout.md); their presence does not claim
  activation status.

## Erasure addendum 2026-12-12

The items listed under "Kept on purpose" above are removed by this addendum:
they are superseded, not deleted from the record.

- Room schema 25 drops `catalog_receive_checkpoint` and
  `catalog_stock_confirmations` (37 entities remain), and portable-backup
  restore no longer produces or requires them: a remote-reset stock event is
  recorded on the event itself. The last legacy catalog importer is deleted.
- Stock-head initialisation and the Firestore `validInitialStock` rule seed
  from the v2 public head (`openingStock`) instead of legacy seed evidence.
  The `roomCatalog*` rule paths are erased; the checkout dataset and
  lifecycle/origin checks fail closed on `sync/live`, and
  `liveProductAvailable` has no legacy fail-open branch.
- New activation markers carry no `legacyWriters`, `legacyCollections` or
  `convertedDigest` fields; the client tolerates their presence on the
  existing marker until it is rewritten.
- Production `roomCatalog`, `roomCatalogEdits`, `roomCatalogGenerations`,
  `catalog`, `priceEdits`, `imports` and `sync/sellingPrices` documents
  are deleted by the one-shot `tools/firestore/erase-legacy.mjs`, which also
  strips the legacy fields from `sync/live`. As of this addendum that
  production deletion and the rules deploy remain **pending operator
  authorization**; they were not executed with this branch. The Task 5 ruleset
  is verified in the emulator only until then.
- `photoSync/{datasetId}` owner/folder settings are not legacy and remain.
