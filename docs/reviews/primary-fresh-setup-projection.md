# Fresh phone: verified stock projection, not guessed history

This change adds the bounded downloader for the strict primary model. It does not yet switch ordinary phone setup to the new path or activate the new runtime.

## Why this is different

A cashier may not be allowed to see another cashier's receipts. The old setup needed those receipts to reconstruct the current balance, so a limited account could not safely bootstrap. The primary model separates the authoritative stock snapshot from permission-scoped historical receipts.

1. Read server authority status for the verified shop/dataset/epoch/fence.
2. Fetch stock heads in product-ID order, at most 200 per request. Persist each page and its cursor in the same Room transaction.
3. Catch up after the snapshot sequence using ordered projection pages (at most 20 operations). Each head and the cursor advance atomically.
4. An indexed SQL coverage check must find an exact, nonnegative current head and matching local balance for every catalog product, with no unknown products, wrong scope, epoch or ahead-of-cursor revision. Missing data is not zero.
5. Fetch visible history in pages of at most 20. Hidden entries advance only the history cursor, never disclose another cashier's data or change current stock.
6. Re-read exact authority state, epoch, installation and confirmed sequence. Refuse a changed authority or incomplete cursor. The eventual setup activation must recheck again immediately before the journal flip.

An unconfigured or preparing authority is accepted only with an empty stock baseline and no confirmed movements. No setup operation establishes a local primary grant. A lost or replaced primary still requires explicit recovery.

## Verification

- Synthetic 50,000-product fixture using real Room: bounded 200-product pages, resume after cancellation/reopen, verify the exact final coverage and sampled balances.
- Missing snapshot head: fail closed before history/activation.
- 1,000 sequence entries with no visible history: 50 bounded history pages, no authority grant; recheck rejects a changed selected installation.

The synthetic transport implements the same strict wire parser but is not a 50k-product hosted Firestore performance benchmark. Actual local Firebase callable and device regressions remain part of the full suite.

Measured on the isolated API37 Android emulator: 50,000 products, 250 successful pages plus one cancelled request, 33,705 ms including local fixture creation, cancellation, reopening, download and coverage checks. This is an on-device synthetic test, not hosted network latency or a full catalog/photograph bootstrap benchmark.
