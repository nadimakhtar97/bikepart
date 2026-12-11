# Category, attribute and option replication

This slice extends the existing Room-first public live stream; it does not enable
production enrollment or replace the stock/receipt engine. Refer to
[implementation status](implementation-status.md) for verified gates and remaining rollout work.

## Record contract

| Key | Editable fields / groups |
| --- | --- |
| `categories-{uuid}` | `name`, `position` (canonical decimal string), independently stamped deletion state |
| `attributes-{uuid}` | coherent `owner: {categoryId, productId}` (`productId` nullable), `name`, immutable `type`, `required`, `unit`, `retired` |
| `options-{uuid}` | immutable `definitionId`, `name`, `retired` |
| `products-{uuid}.categoryAttributes` | one stamped group: `categoryId`, complete active `attributes`, complete `historicalAttributes` |

Attribute values are tagged single-key objects: `{text: string}`, `{decimal: string}`
or `{choices: [optionUuid]}`. Decimal text preserves the domain's exact ASCII
representation (up to 18 integral and 12 fractional digits); it is never converted
to JavaScript floating point. Single-choice groups have at most one option.
Historical entries retain their original `{id, definitionId, value}` identities.
An empty map/list explicitly clears values; omitted patch fields mean unchanged.

The user explicitly confirmed **whole-group LWW for historical attribute values**.
A newer explicit empty/truncated history list replaces the accepted list, even
when sent by a device with stale knowledge. Do not silently union accepted history
or require a separate clear-history action. An older-stamped group loses and must
not resurrect cleared entries. This does not weaken existing category-move checks
or make stock movements/completed receipts editable.

## Safety boundaries

- Commit the business mutation and immutable outgoing intent in the existing
  `Shop.writeCatalog` Room transaction. Publication/checkpoint absence must not
  suppress capture. Retain actor, dataset, operation/body/digest and edit time.
- Normalize display/lookup names consistently with the pinned client ICU. Enforce
  uniqueness in the category, attribute-owner or option-definition namespace;
  retired/deleted SQL parents still retain their unique identities.
- Category deletion is independent of product deletion. Preserve child products,
  stock, carts, field definitions, values and receipts. Block new category selection
  and schema mutations while retaining readable details and authorized explicit restoration.
- Product-owned definitions apply only to their product. Category-owned definitions
  apply to the matching active category; historical values may refer to the retained
  former category. Options must belong to the selected definition.
- Replace a definition's type with a distinct stable definition ID; never mutate a
  used type in place. Product scope promotion is a coherent owner change with
  uniqueness validation. Retired definitions/options may retain old values but must
  not admit new incompatible selections.
- Treat a product's category, current values and historical values as one LWW group.
  Do not merge a new category with old category-dependent values. Preserve newer
  pending groups while accepting unrelated newer remote fields.
- Stage missing dependencies in the durable inbox. Validate the whole resulting
  graph before executing writes, since the caller catches dependency waits inside
  its transaction. Apply parents/products/definitions/options/value sets in FK-safe
  order without `REPLACE`; checkpoint and visible revision commit atomically.
- Never reissue stock operations, recreate opening stock, rewrite receipt snapshots,
  publish private costs/photos in these records, or emit outgoing intents for remote apply.
- Reject explicit transport/transaction budget overflow; never silently truncate
  fields/options/values/history or falsely acknowledge missing parents.

## Verification requirements

Verify normal Shop mutation → durable intent → real exported backend trigger →
accepted head/complete commit → a second Room, and console edits in the reverse
source direction. Cover standalone categories, rename and position ordering,
normalized-name collisions, delete/restore, definition/option creation and retirement,
required flags, type replacement, custom ownership/promotion, exact values, clears,
category swaps/history, reverse dependency delivery, pending-field LWW, retry/reopen,
permissions and rollback. Run actual app UI callbacks separately from direct domain
and wire tests; a saved schema or passing build alone is not end-to-end coverage.
