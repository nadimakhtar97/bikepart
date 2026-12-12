# Console editing for automatic live sync

**Planned v2 operator contract; not an instruction to edit production today.**
[ADR 0009](../adr/0009-automatic-live-sync.md) and the
[protocol](live-protocol.md) define the design. Use only an isolated synthetic
shop until the [rollout gates](live-rollout.md) have been met and production
operations are explicitly authorized. A console save is not backend acceptance.

## Supported paths and authority

First verify the exact project, shop, dataset and active epoch against
`shops/{shopId}/sync/live`. The backend manages this marker: `schemaVersion: 2`,
`minimumClientProtocol: 2`, matching `datasetId` and `epoch`, `state: active`.
Do not activate a shop or change these fields by hand to enable an edit.

Within `shops/{shopId}/liveGenerations/{epoch}`:

| Editable collection | Permitted business content | Audience |
| --- | --- | --- |
| `publicRecords/{recordKey}` | Validated public catalog/lookups/templates/barcode target assignments; the implemented operator subset is categories, typed attributes/options and products | Authorized public catalog readers; no customer, cost or private photo data |
| `privateRecords/{recordKey}` | Buying-cost records are implemented; verified private Drive photo manifests are not implemented | Admin only |
| `cartRecords/{cartId}` | Target/planned unfinished-cart surface; not an implemented console API | Checkout-authorized users; never public |

The implemented operator subset is categories, typed attributes/options and
products. Other families in the target path table are **not implemented operator
APIs**. IAM operators bypass Firestore Security Rules. Their IAM access is not a
grant to bypass domain validation or expose private data in public documents.
Backend validation applies to console payloads as well as Android requests.

Treat all other paths as read-only for business editing: accepted heads, commits,
revision heads, requests/results, activation markers, cursors, console errors,
stock balances/operations, sales, checkout attempts/holds, offline designations,
allocation proofs and review receipts. In particular, do not rewrite quantity,
receipt totals, sale lines, actor identity, permissions or checkout origin through
the generic editable surface. Use approved in-app stock correction, receiving,
checkout and reconciliation operations for financial changes. The pre-v2 catalog
collections (`catalog`, `roomCatalogGenerations`, `roomCatalogEdits`) were
removed from the client and are not console edit APIs
([ADR 0010](../adr/0010-remove-legacy-sync-protocol.md)); the retained read-only
seed rows are evidence, not a surface.

## Formats and validation

- Use stable keys of the shape `<type>-<uuid>`, where `<type>` is one of
  `products`, `categories`, `attributes`, `options`, `makes`, `models`,
  `locations`, `templates`, `aliases`, `productCosts` or `carts`. IDs must be
  stable UUIDs; names are not keys. Entity references must be valid UUIDs and
  resolve within the same dataset/epoch.
- Compound alias keys are the SHA-256-derived UUID v5 of the canonical JSON tuple
  (`namespace`, `code`) and must equal `liveAliasId(namespace, code)`. Never
  invent delimiter-concatenated identifiers or hash display names.
- Console documents are **raw business bodies**, not app request envelopes. The
  bridge constructs `schemaVersion: 2`, `datasetId`, `epoch`, `operationId`,
  `actorUid: 'console'`, `deviceId: 'firestore-console'`, `kind`,
  `editedAtMillis`, `counter` and `changes`. Do not add `schemaVersion`, `kind`,
  `operationId`, `editedAtMillis`, `counter`, stamps, `_mirror` or revision
  fields; they are rejected as unknown fields or interpreted as edits.
- Console create/update sends only business fields whose canonical before/after
  values differ. A no-op body save is ignored. Removing a business field becomes
  an explicit JSON `null` change (an explicit clear), never a silently omitted
  patch. A hard-document deletion sends no business fields.
- Use canonical decimal **strings** for signed-64-bit business quantities/money:
  `0` or `[1-9][0-9]*`, at most `9223372036854775807`; no floating-point values,
  exponent notation, leading plus, leading zeros or out-of-range values. Apply
  domain-specific sign restrictions. Milliseconds/counters are nonnegative
  decimal strings. Firestore revision counters and per-field stamps are
  backend-managed values, never console input.
- Unknown fields, wrong types, dataset/ownership mismatch, invalid references,
  normalized lookup-name collisions and invalid immutable IDs are rejected.
  Equal titles do not mean two stable product IDs should be merged.
- A complete product create body requires `title`, `description`, `sku`,
  `priceRupees`, `threshold`, `archived` and `categoryAttributes`; optional
  `fitments` and `locations` are complete sets. `sku` must be exactly `BP-` plus
  the uppercase product UUID and is immutable. `categoryAttributes` contains
  `categoryId` and `attributes`, plus `historicalAttributes` only when retaining
  or explicitly clearing history.
- In an app request patch, omitted fields mean unchanged; explicit JSON null
  clears only a nullable field. Console updates are interpreted from changed
  before/after business fields, so deleting a required field is rejected rather
  than treated as "leave unchanged".
- A product `threshold` is either a canonical decimal string or JSON `null`.
  Product `fitments` and `locations` are optional complete sets: each must be
  strictly UUID-sorted, unique and at most 100 entries. Unsorted or duplicate
  sets are rejected; they are never silently repaired.
- Replace coherent groups together: category plus dependent attributes, complete
  fitment/location sets, ordered photo list, complete cart line/quote set.
  Do not splice partial cart snapshots or individual photo positions.
- No bitmap bytes or access tokens in Firestore. Publish photo manifests only
  for private Drive blobs whose digest/size has been verified; a public record
  cannot carry private file IDs. Automatic setup does not share Drive folders
  across different Google accounts.

Console inbox statuses are `pending`, `waiting-dependency`, `applied`,
`superseded` and `rejected`. Confirmed rejection codes are `invalid-shape`,
`incomplete-record`, `delete-with-fields`, `immutable-sku`, `product-deleted`,
`missing-existing-product`, `unsupported-alias-lifecycle`,
`immutable-attribute-type`, `immutable-attribute-owner`,
`immutable-option-definition`, `immutable-model-make`,
`duplicate-normalized-name`, `waiting-dependency`, `byte-budget`, `invalid-text`,
`invalid-decimal` and `invalid-boolean`. `waiting-dependency` is a status that
never writes an error document; `byte-budget` rejects an oversized request before
business writes. Payload and customer text are never copied into error documents.

See [the category/schema contract](category-attributes.md) and
[the backend allowlists and blockers](../../functions/README.md) for the
implemented subset and remaining gates. Do not copy a pre-v2 catalog record into
a v2 path or add manual revision/stamp fields.

### Implemented category/schema bodies (synthetic only)

Under the designated `publicRecords` collection, these are complete create bodies
for a category, its Text definition and a separate choice definition's option:

```json
{"name":"Synthetic hardware","position":"0"}
```

Use a fresh `categories-{uuid}` key. A Text definition at `attributes-{uuid}` is:

```json
{"owner":{"categoryId":"00000000-0000-0000-0000-000000000005","productId":null},"name":"Synthetic marking","type":"Text","required":false,"unit":"","retired":false}
```

The category must exist. A product-owned definition sets `productId` to its
owning product UUID; a new scope must start in that product's current category.
Types are `Text`, `Decimal`, `SingleChoice` or `MultipleChoice`; change type by
creating a distinct definition and retiring the old one, not by editing `type`.
An option at `options-{uuid}` needs an existing choice-type definition:

```json
{"definitionId":"00000000-0000-0000-0000-000000000006","name":"Synthetic silver","retired":false}
```

Product `categoryAttributes` contains `categoryId`, an `attributes` map keyed by
definition UUID, and `historicalAttributes` when retaining or explicitly clearing
history. Values use exactly one of `{"text":"value"}`, `{"decimal":"1.25"}`
or `{"choices":["00000000-0000-0000-0000-000000000007"]}`. Attribute Decimal
text is a distinct exact-value format, not an integer money field. Submit the
whole coherent group when changing category/values. Retained custom definitions
keep their original category metadata after product moves; promotion uses the
product's current category. Normalized names remain reserved by retired/deleted
identities. Hard-deleting an attribute/option retains history and normalizes it
to retirement; it does not authorize a new selection of a retired option.

## Delete and lifecycle normalization

Firestore's console offers two delete actions, and they normalize differently:
**Delete document** is a hard delete that becomes a v2 tombstone, while **Delete
field** is a soft delete that becomes an explicit JSON `null` clear of that one
field. Neither action is a stock or receipt correction.

| Console action | Normalized v2 operation | Accepted effect | What is retained or rejected |
| --- | --- | --- | --- |
| Delete document on a product or category | `kind: 'delete'`, no business fields; identity from the before snapshot; time from the deletion event (`event.time`) and durable event ID | Accepted `$deleted` tombstone; the editable projection is removed | Stock, receipts, sales, history and cart lines remain; the old edit time and function execution time are never used |
| Delete document on `attributes-`, `options-`, `makes-`, `models-` or `locations-` | `kind: 'delete'`, no business fields | `$deleted` plus `retired: true`; the head/name is retained for references and history; the projection is removed | Existing references/history remain; only an explicit Admin `restore` may reactivate |
| Delete document on `aliases-` | Unsupported lifecycle | Rejected | `unsupported-alias-lifecycle`; use an explicit supported replacement, not console deletion |
| Delete document for a key with no accepted head | `kind: 'delete'`, no business fields | Tombstone reservation for that stable identity | Creates cannot undelete it; do not use delete to "test" a UUID |
| Delete field: nullable (for example product `threshold`) | `kind: 'edit'` with an explicit JSON `null` change | Accepted clear of that nullable field | Other fields, stock, receipts and history are untouched |
| Delete field: product `title`, `description` or `sku` | `kind: 'edit'` with an explicit JSON `null` change | Rejected `invalid-text`; the bridge repairs the last accepted projection | The required field is not removed from the accepted head; correct the payload |
| Delete field: product `priceRupees` | `kind: 'edit'` with an explicit JSON `null` change | Rejected `invalid-decimal`; the bridge repairs the last accepted projection | The required field is not removed from the accepted head; correct the payload |
| Delete field: product `archived` | `kind: 'edit'` with an explicit JSON `null` change | Rejected `invalid-boolean`; the bridge repairs the last accepted projection | The required field is not removed from the accepted head; correct the payload |
| Delete field: product `categoryAttributes` | `kind: 'edit'` with an explicit JSON `null` change | Rejected `invalid-shape`; the bridge repairs the last accepted projection | The required field is not removed from the accepted head; correct the payload |
| Create body that omits a required product field entirely | `kind: 'create'` with a required field missing | Rejected `incomplete-record`; the bridge repairs the last accepted projection, if any | No new accepted head is published; correct the payload |
| Body adds `deleted`, `$deleted`, stamp or revision-counter fields | Not a business edit; these are envelope/backend fields | Rejected `invalid-shape` | The accepted head stays unchanged; correct the payload |
| Body copies `_mirror` | Stripped by the bridge before business validation | A matching issued token is a backend echo no-op; otherwise ignored | A copied `_mirror` never suppresses a real business change or marks deletion |
| Set `archived: true` | Ordinary `edit` of the `archived` field | Business archive only | It is not deletion, not a stock correction and does not bypass tombstone rules |

Required-field removal is rejected and then the projection is repaired; not every
required-field removal returns `incomplete-record` — the table lists the
type-specific code.

Deletion never creates, updates or zeroes stock, opening receipts, sales,
completed receipts or history, and it never removes existing cart lines. A
deleted product is blocked from new selection, sale and receiving; existing
balances and receipts remain, while cart lines remain visible but
non-checkoutable until staff explicitly remove or replace them.

Restore is not an implemented console operation today: the bridge derives only
`create|edit|delete`, so explicit restore remains an app Admin request and a
console command form is not frozen. Ordinary edits, old offline intents and
restored backups never implicitly undelete.

## Product CRUD examples (synthetic rehearsal)

### Add

Create the category dependency first if needed. The following is a complete,
copyable raw body for `publicRecords/products-00000000-0000-0000-0000-000000000004`:

```json
{"title":"Rear brake pad","description":"Workshop replacement","sku":"BP-00000000-0000-0000-0000-000000000004","priceRupees":"450","threshold":null,"archived":false,"categoryAttributes":{"categoryId":"00000000-0000-0000-0000-000000000005","attributes":{}}}
```

The referenced category `00000000-0000-0000-0000-000000000005` must already be
an accepted head. `sku` must be exactly `BP-` plus the uppercase product UUID and
is immutable. Add no envelope, stamp, `_mirror` or revision fields to the raw
body. Optional `fitments` and `locations` arrays may be added; they must
be sorted, unique and at most 100 entries. The console does not bump revisions or
stamps: the bridge derives those from the source event. Generic console create
does not initialize stock; it creates no `stockBalances` row and no opening
`stockOperations` receipt. Opening quantity and receiving are separate in-app
stock-engine actions. A child with a missing dependency waits and resumes when
the parent commits; it must not be silently acknowledged or dropped.

### Change

SKU, product UUID, record key and references are immutable. A scalar
title/description patch is fine on an existing validated mirrored product:

```json
{"title":"Rear brake pad - ceramic","description":"Workshop replacement"}
```

This changes the business `title` from `Rear brake pad` to
`Rear brake pad - ceramic` without altering its key, SKU or references. A
category or attribute change is different: submit the whole coherent
`categoryAttributes` group, including the `historicalAttributes` needed to retain
or clear history, rather than merging a new category with old values.

The bridge derives changed fields and source-event edit time. Do **not** manually
bump revision, counter, head, stamp or operation ID. A retained `_mirror` value
must not conceal a genuine business edit: only a matching issued mirror token
**and full business-payload digest** identify a backend echo. A no-op body save
is not a new business edit. Observe accepted head/result and the phones' Room
state before declaring success; trigger delivery may be delayed or repeated.
An older offline edit uploaded later loses to a newer recorded console edit.

### Delete and restore

A console hard delete of a product or category is normalized to a `$deleted`
tombstone using the before snapshot's identity and the deletion event's
occurrence time and event ID, even with all phones offline. It must not use the
old document edit time or function execution time. The accepted head/commit
retains the deletion; the current bridge removes the editable projection.
Document presence alone is not acceptance evidence.

A lookup/schema hard delete (`attributes-`, `options-`, `makes-`, `models-`,
`locations-`) retains the head/name and sets both `$deleted` and `retired: true`.
Alias deletion is unsupported. A hard delete of a key with no accepted head
records a tombstone reservation, so creates cannot undelete that identity.

New selection, sale and receiving of a deleted product are blocked, but existing
balances, receipts, sales and history remain readable. Saved cart lines are
retained for staff explanation; explicitly remove or replace them before
checkout. Deletion is not a stock correction and never sets stock to zero.

Ordinary edits, old offline work and restored backups never implicitly undelete.
The console bridge does not expose restore; do not recreate a deleted key with an
ordinary create or manually clear an internal head. Explicit restore requires the
app's Admin `restore` request with a newer lifecycle stamp, and a console command
representation must be frozen with the per-record schema before operators use it.

## Cart and financial exceptions

Cart drafts can be edited across authorized phones; customer headers and complete
line sets have separate LWW groups. Origin and terminal state are not free-form
fields. Only the origin installation can checkout, with the existing designation
and allocation proof required offline. Completion/discard is terminal and wins
over delayed draft edits. Editing a cart does not transfer checkout authority or
reserve stock. Never edit a completed receipt as if it were an unfinished cart.

The bridge rejects financial record injection through editable records and logs
an Admin-visible error. This does not promise protection from an IAM operator
corrupting raw internal financial documents: such edits are unsupported and require
incident reconciliation, not an assumption that rules or a listener will undo them.

## Observe and recover

1. Verify the exact source path/event identity, accepted head and appropriate
   audience commit. Public data must not expose private fields even temporarily.
2. Console inbox events move through `pending`, `waiting-dependency`, `applied`,
   `superseded` or `rejected`. A missing dependency stays `waiting-dependency`
   and creates no error document; supply the valid parent and allow
   `retryConsole` reconciliation to retry pending/waiting events in bounded
   batches. Do not force a cursor ahead. App writes that lack preserved console
   deletion evidence use the separate `waiting-console-deletion` result; absence
   of a console document is not acceptance evidence.
3. Inspect Admin-only `consoleErrors/{operationId}`. The deterministic console
   operation ID is the document ID; the document contains exactly `eventId`,
   `recordKey`, `code` and `operationId`, where `eventId` is the source event ID.
   The rules wildcard label is `{eventId}`, but the stored ID is the operation ID.
   Correct the editable payload and observe a new accepted event; do not delete
   error evidence to imply success.
4. Rejections happen before business writes. A rejected event leaves the accepted
   head, commits, cursor and every other record unchanged; the phones continue
   from the last accepted commit. Repair re-mirrors the last accepted valid
   projection only when the current console document still matches the source
   snapshot being processed, so a newer unprocessed console write is preserved.
   Do not hand-edit heads/cursors or delete local Room data to "fix" a payload.
5. Malformed payload is contained. Validation precedes business writes; a
   rejected event leaves accepted heads, commits and every other record intact,
   phones continue from the last accepted commit, and the error document carries
   a stable code but never payload or customer text.
6. Retried, duplicate and out-of-order events converge. The console operation ID
   is deterministic from the source path and source update identity (the durable
   event ID for deletes); re-delivery is idempotent and an older event cannot
   replace a newer accepted value.
7. For unexpected stock/receipt/private-data effects, stop unsupported edits,
   retain source events, queues and receipts, and follow the incident/rollback
   boundary in the [rollout guide](live-rollout.md). Do not restamp old work or
   blindly replay it under a different actor.
