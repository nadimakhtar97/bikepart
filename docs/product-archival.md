# Archive, delete, or find a hidden product

Open the part from **Stock**. If you have permission to edit products, its
details offer two ways to remove it from everyday use:

| Action | When to use it | What stays |
| --- | --- | --- |
| **Archive product**, under **Archive unused product** | The part is discontinued, stock is zero, and no unfinished cart contains it. If stock remains, check the shelf; don't change the count just to get past the warning. | Product details, stock history and completed receipts. |
| **Delete product**, under **Product availability** | The product should no longer be offered for sales or receiving. Read the confirmation before proceeding, especially if the product is still in stock or in a cart. | Its recorded balance, existing cart lines, stock history and completed receipts. |

If a cart contains a deleted part, open that cart and remove the unavailable
line or replace it with the correct active part before checkout. Deleting the
product does not sell, move or write off its remaining stock.

## Find a product that is no longer in Stock

Open **More → Archived products**. The list includes both archived and deleted
products despite its name. Search by title or permanent SKU, then open the part
to read its retained information. An administrator can use **Restore product**
on a deleted product. That button is not an undo for archiving.

[Shopify also separates archiving from deletion](https://help.shopify.com/en/manual/products/add-update-products).
The important difference is that BikePart keeps records even when you choose
**Delete product**, so old shop activity stays traceable.

## Implementation notes

Archiving rechecks zero stock and unfinished cart lines in the same Room
transaction as the update. Completed receipts don't block archival. A successful
archive advances the business revision once; a repeat call is a no-op. Room's
historical 10 → 11 migration defaulted existing products to active. See
[product lifecycle](sync/product-lifecycle.md) for the separate deletion and
restoration contract, including its effect on shared-shop checkout.

## Historical verification

The original archive implementation was verified using the public Shop boundary with file-backed Room and actual app
UI. Persistence coverage includes zero/nonzero stock, unfinished and completed
carts, stale attempts through another Shop connection, competing stock/cart
writes, history/receipt preservation, reopen, retry, revision advancement,
storage interruption and revision overflow. Migration coverage upgrades every
supported historical schema and checks foreign keys and integrity. UI coverage
checks live blockers, successful archival, read-only details, recreation and
fresh-launch navigation. Visual coverage captures long titles, maximum prices
and the archive list/search in Light/Dark at normal and 200% system text. These
screens reuse the current Now in Android adaptation without changing its tokens.

Physical-phone and TalkBack listening checks have not been performed.

## Standards

Review against starting commit `3df959c` found one low-priority violation:
archiving the last active product exposed first-use Home/Stock copy despite
retained archived records. Both screens now say “No active products” and point
to More for archived products/history; a genuinely empty shop keeps first-use
copy. No material baseline code smells were reported.

## Spec

The independent Spec review found no missing/partial requirements, unasked
behavior or incorrect implementation. Its inspection covered atomic guards,
active selection, retained history and receipts, revisions, migration and real
persistence/UI workflows.

Review totals: Standards — one copy violation fixed; Spec — zero findings.

## Results — 2026-11-11

- All five archival persistence tests passed, including concurrent cart/count
  writes, stale attempts, retained catalog/ledger/receipts, retry, storage failure
  and revision overflow.
- Both final archival UI workflows passed, including blocker explanations,
  read-only history, fresh launch and the repeated four-appearance visual run.
- Final historical migration run: ten tests passed. Upgrades from versions 2–10
  additionally archive after the existing preservation checks and verify reopen,
  retained receipts/opening history and revision advancement. Version 1 retains
  its original full-chain preservation and integrity checks.
- Full instrumentation run: 80 tests, 79 passed, one checkout UI timeout waiting
  for the cash-entry screen after editing the customer label. The timeout also
  repeated on the first checkout-class rerun; the affected method then passed
  alone and all three checkout tests passed on the subsequent class rerun. Its
  cause remains unconfirmed. No production checkout changes or temporary
  diagnostics remain.
- Two unit tests passed. Final app/test Kotlin compilation and Android lint
  passed; lint reports zero errors and 12 warnings. All 94 contrast checks pass
  with minimum normal-text contrast 4.55:1.
- Actual app screenshots were inspected in Light/Dark at normal and 200% text,
  including long titles, maximum prices, empty search results and keyboard
  insets. Captures are local in `.scratch/archive-visual/`.

The full suite ran once; review copy changes and expanded migration assertions
were checked afterward with final compilation, lint and focused workflows.
