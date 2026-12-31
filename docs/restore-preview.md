# Restore preview and validation

This page describes the **classic Drive** preview. For current build/mode
availability, managed portable backup and primary-phone recovery, start with
[choosing a backup or recovery path](backup-and-recovery.md). Never use the
classic local replacement as a substitute for strict-primary recovery.

## Preview a backup without replacing the shop

1. Open **More → Shop backups → Restore preview**, then tap **Find restore
   points**. If the button is disabled, check the saved Google account and
   backup folder. The list shows the capture date and counts for products,
   sales, unfinished carts and photos.
2. Select the capture you expect and tap **Validate selected restore point**.
   BikePart checks the downloaded files and prepares a separate copy. Stock,
   receipts and carts on this phone are unchanged at this point.
3. If the review looks right and you intend to replace the local shop, follow
   [safe restore activation](safe-restore.md). If this is a replacement phone,
   [making it the active backup phone](active-phone-replacement.md) is a
   separate step. Preview and validation do not start a new Drive backup.

If an expected backup is missing, do not delete it or clear the old phone.
Confirm the account, folder and capture date and keep any original backup
copies. A missing entry does not prove the backup was deleted: points with
files that cannot be read or verified are left out.

On a new or reset phone, fresh-phone setup starts automatically after an
approved Google sign-in once the connected app verifies shop access. It loads
the verified live shop but does not bring over unfinished carts or make this
the active backup phone. If the download fails, follow the
[fresh-phone setup and retry guide](sync/fresh-phone-setup.md).

Use **Restore preview** when the shop owner needs to review a saved Drive
backup. Unlike fresh-phone setup, this shows what the backup contains,
including any unfinished carts captured in it. Nothing is replaced until you
validate the backup and choose to activate it.

## Which backup to test

The current backup file format is version 3. The Room schema version is
independently reset to 1 for the fresh pre-release baseline. Formats 1 and 2
and archives with a mismatched Room schema identity are unsupported, including
older test archives labelled Room version 1. See the
[baseline schema notes](../app/schemas/README.md).

Before release, create a fresh backup with the current build and validate it
on a spare phone using sample data. Include a stock change received through
sync, then check that the restored quantities, receipts, carts and photos match
the capture. A database upgrade test on its own does not check the backup path.

## Isolated preparation

`Shop.validateLocalRestore` and `Shop.driveBackup.validateRestore` return a
disposable `ValidatedRestore`. Its snapshot and photos represent the prepared
copy. Neither API replaces active state, replays checkout, advances a business
revision, acknowledges backup coverage or uploads to Drive.

Staging lives in a random child of the database's no-backup Drive directory under
`restore/`. It holds an input copy, a separate database and a separate blob root.
Failure or cancellation removes that attempt; closing the result removes it too.
The ViewModel retains successful staging across activity recreation and closes
it on selection/connection changes and ViewModel disposal. Process death can
leave an unused staging directory; it is never automatically opened or activated.

The importer checks the backup against the matching bundled schema: table and
column names, types, keys, and Room identity. It builds a separate database
using the app's trusted SQL, never SQL supplied by the backup. Only the staged
copy goes through Room schema validation; no historical migrations run.

Business validation checks all implemented tables, including normalized scoped
names, stable IDs, booleans/settings, field ownership and value types, exact
decimals, choice domains, historical fields, template payloads, fitment/locations,
photo dependencies, cart numbering/quotes, archived-product constraints and
barcode assignment chains. Retired meanings and incomplete fields already allowed
by normal shop operations remain readable. Stock validation starts from opening
stock and walks arrivals, corrections and sale deductions in committed revision
order, using the balances recorded in those events and checking the final saved balance. Receipts retain
their historical text and quotes; checked arithmetic verifies quantities, line
totals, sale totals, cash and change without deducting stock again.

Successful validation reports a prepared copy and explicitly says the current
shop is unchanged. The owner can then use the separately confirmed
[safe activation workflow](safe-restore.md), including a verified recovery copy
and recoverable journal.

## Verification

The approved seams are real-persistence Shop operations and the actual app UI,
substituting only the external Drive transport after authorization.

- `RestoreValidationTest` covers exact Unicode/decimal/null/photo/receipt round
  trips, malformed quantities/money/types/IDs/relationships, stock/sale mismatches,
  corrupt/missing dependencies and isolated current-schema validation.
- `RestoreWorkflowTest` covers replacement-dataset discovery, incomplete/corrupt
  point exclusion, changed/missing selected dependencies and app preview/validation
  across light/dark at normal and 200% system font scale, including recreation.

Real Google authorization, previously ungranted folder/descendant access, physical
device and TalkBack acceptance require owner/device access and are not established
by the deterministic transport tests. The existing Google acceptance checklist in
[manual-drive-backup.md](manual-drive-backup.md) still applies.

## Historical implementation review (ticket 20)

Independent standards and specification reviews compared the restore changes
with starting commit `63efc9a`. Concurrent automatic-backup changes were excluded.

### Standards

Two findings were addressed: supported legacy category normalization keys remain
accepted, and ordinary catalog writes and restore share the complete custom
definition/option identity uniqueness invariant. The reviewer rechecked the fixes
and found no remaining actionable issue.

### Spec

Two findings were addressed: historical custom values still require the owning
product, and template option IDs cannot collide with definitions or other fields'
options. Checksummed hostile fixtures cover both cases. The reviewer rechecked
the fixes and found no remaining issue.

Review accounting: Standards 2 addressed, 0 remaining; Spec 2 addressed, 0 remaining.
The template-identity finding appeared on both axes.

## Historical test results (ticket 20)

- Final Kotlin compilation, app/test APK builds and all 7 unit tests passed.
  Android lint completed with 0 errors and 17 warnings.
- The full instrumentation run completed **130/131**. The barcode workflow
  `staffLinkExactExternalBarcodeThenCancelAndConfirmReassignment` could not find
  its target field during text replacement. That unchanged case passed two
  isolated follow-ups; the full result remains 130/131.
- Final focused run: **7/7**, comprising all 6 restore persistence/UI cases and
  that barcode workflow. Supported staged migration, malformed singleton IDs,
  integer-width overflow, fractional metadata, canonical QR identities and
  interrupted downloads are included. Regression fixtures failed against the
  earlier app before their guards were applied.
- Twelve actual app screenshots were inspected: complete-point summaries,
  validation success and empty states in light/dark at normal and 200% system
  text. Multi-line summaries use shared 16dp corners to avoid clipping. The
  task-owned emulator rendered at reduced physical resolution with its logical
  viewport preserved. Theme validation passed all 94 checks, with minimum
  normal-text contrast 4.55:1.
- The ticket-only source snapshot also compiled independently of concurrent
  automatic-backup work. The final merged checkout compiled and passed its unit,
  lint and focused instrumentation checks after that work committed separately.

Physical-device, real Google authorization/folder access and TalkBack checks
were not part of this run. It predates [safe restore activation](safe-restore.md)
and does not establish restore behavior for the current schema.
