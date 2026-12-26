# Daily draft numbers — review and rollout

## What the cashier sees

In isolated Debug, **New draft** previews the next number for this phone.
Back on an untouched draft discards that preview. The first successfully saved
customer name, phone or line assigns the number in the same database transaction.
Two empty editors can preview the same number. Save order decides which one
gets it. A later clear, discard or checkout never gives that number back.

The day is the phone clock at opening, converted to India time (Asia/Kolkata).
Midnight starts another series. A draft opened before midnight stays on its
opening day even when saved later. Changing the phone's timezone has no effect.
A wrong clock can select the wrong day. Returning to a previous day resumes
that day's count. No server time or global ordering is assumed.

A repeated number in the draft list gets the opening date where available.
Older drafts and receipts keep their labels. A search such as “Draft 1”
can match multiple dates and phones. Open the right receipt by its sale
details. The app still routes by ID.

## Data and compatibility

- Room 28 adds draft_numbers with a cart UUID primary key, origin, ISO date
  and nullable ordinal. A unique index covers origin, date and ordinal.
  An absent row means legacy. Null means preview. Keep committed rows even
  after deletion so MAX still covers used numbers. The table contains no
  customer fields. The UUID, lifetime sequence, sale number, checkout
  operations, access checks and stock transactions keep their existing roles.
- Format 1 backups include the table. Restore older archives through their
  original Room schemas. Restore validates the date, origin, preview ownership
  and positive ordinals. Existing installation-origin rules still apply.
  A fresh installation has its own series. Missing changes after a stale
  backup cannot be recovered. Older builds reject Room 28 archives.
- In a new checkout's existing payloadJson, draftDisplay is optional.
  Version 1 looks like `{"version":1,"day":"2028-02-29","ordinal":"2"}`.
  The enclosing originDeviceId and cartId identify the draft. The indexed
  receipt, stock lines, cartNumber and Firestore rules are unchanged.
  Old clients ignore the extension and show their lifetime number. New
  readers fall back for missing, unknown or malformed labels. An incoming
  label cannot replace a stored label or assign a local-origin number.
  Duplicate receipt delivery follows the original settlement path.
- No unfinished-cart delivery. A preview has no live cart request or
  terminal marker. The first meaningful save queues a complete create
  when an actor exists. It uses the closed v2 cart shape. No display fields
  or phone are added to cart records. Existing pending operations are never
  rewritten. Fresh setup still excludes unfinished carts.

## Before any rollout

1. Keep Release and Staging on legacy creation. Debug alone selects the
   new creation path in Shop.createSaleDraft. There is no remote switch.
   Ship reader support first only after migration and archive tests pass.
2. On synthetic data run LiveSyncMigrationTest, DailyDraftTest, CartWorkflowTest,
   CheckoutTest, CheckoutRepositoryTest and SharedCartCheckoutTest. Check
   Back twice, customer-only and item-only save, reopen, clear, discard,
   concurrent edits, restart, clock rollback and midnight. Check denied
   checkout and revoked membership. Verify one receipt and one deduction
   after an interrupted online confirmation and offline replay.
3. Run the isolated Firestore permissions and live-sync suites per
   [the emulator guide](../tools/firestore/README.md) and the
   [Functions tests](../functions/README.md). Verify a legacy receipt and
   an extended payload both settle. Keep extra indexed receipt fields and
   unauthorized cart reads denied. Exercise old pending requests and two
   offline phones with the same daily number. Confirm fresh setup imports
   authorized receipts only. Verify backup recovery on a different origin.
4. Require compatible readers on all participating phones and confirmation
   of backend compatibility before a separately reviewed writer change.
   Do not enable cart streams. If issuance must stop, revert only the
   writer selection and keep schema 28, readers and existing daily records.
   Never install an older database version over a migrated shop.

No rollout or deployment is part of this change.
