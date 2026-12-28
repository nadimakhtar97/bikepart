# One-tap product picker (#169)

The cashier chooses a product in Sales → current draft → Add items. A single
tap adds exactly one piece and returns to the same draft; quantity steppers
remain in the draft editor. Remove selected-product confirmation and quantity
input from the manual picker only.

Keep the existing permission-aware ShopViewModel.write and Room
Shop.addCartProduct path, which checks the current version and remaining stock,
retains quoted price and commits only the draft. The synchronous busy guard
rejects another write before the first finishes; disabled rows/search/Back
follow existing busy state. An error remains in the picker, accessible near
the search, until a new attempt or query. Zero-stock/archived/deleted are not
selectable. The scanner flow, manual search, and checkout remain unchanged.

Regression: direct row tap calls one add, no confirmation; true MainActivity
flow adds one, adds one to an existing line, retains original quote, reports
max-stock error, prevents duplicate rapid taps, remains on picker on failure,
and can Back to the same draft. Run relevant adjacent scanner and permission
tests, JVM/build/lint, disposable AVD, APKSim visual smoke.
