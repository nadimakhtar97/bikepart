# Fresh phone setup uses the strict checkout authority

A new phone must show the same confirmed stock even if its user cannot see other cashiers’ receipts. When the new runtime is selected, the normal setup downloader verifies the shop and the member, pins catalog revisions, and builds an isolated catalog. It uses the primary stock snapshot and permission-scoped history instead of the legacy sales, stock-operation or balance collections. It activates only the exact verified copy; it does not import any local primary authority, drafts, or pending writes. The ordinary user backup validator is not used to transfer server-authorized follower state.

Public and private catalog heads are fetched in at most 200 document-ID-ordered records per request; commit reads remain bounded at 50. Private records remain Admin-only. At the final generation flip, current membership, catalog revisions, authority identity and confirmed sequence must all still match. A missing primary setup connection fails closed, never falls back to legacy checkout.

The new runtime remains inactive pending final cutover. This change wires real small-shop setup; the 50,000-record stock projection was separately tested in #371. Catalog replay cost and interrupted full-phone setup resume still require separate scale verification.
