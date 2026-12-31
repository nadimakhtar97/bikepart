# Stock search stays usable after an equal sync refresh

A refresh can publish a new ShopSnapshot whose product values are exactly
the same as before. Stock search used Compose's structural equality to
decide whether to restart background search, but also required the result
to belong to the exact current object. Those two checks disagreed: after
an equal-but-new snapshot, the old result was no longer selectable and
no new background search started. The Stock screen could show Searching
indefinitely even when products had not changed.

Stock search now reuses the cart/manual picker's referential snapshot key.
Both preparation and filtered results restart when the actual snapshot
changes. Results are never presented from an earlier query or snapshot.
Prepared/result wrappers compare by identity, avoiding an unnecessary
structural catalog comparison when setting Compose state. Filtering,
sorting, pagination, stock health and existing product selection are
unchanged; all search preparation remains on the background dispatcher.

## Review

Search for two synthetic products; publish an independently allocated copy
of exactly the same data. Previously the test could not find the two
matching products after 10 seconds. The same actual emulator test passes
with the shared key and opens the correct current product. No stock,
receipt, access, schema or sync contract has changed.

Related actual Stock route, stock health, picker and existing 50k-product
picker tests are included in regression verification. No new quantitative
Stock-route speedup or physical-device result is claimed.
