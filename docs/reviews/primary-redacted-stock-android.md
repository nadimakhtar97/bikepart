# Private cost in a primary stock request

An authorized Admin on a secondary phone can request a stock arrival with an exact buying cost. The selected primary gets only the public arrival (product and quantity). Both the original request hash and the distinct execution hash survive the local Room transaction, process restart and retry. The primary signs a movement linked to both hashes; it never supplies the private value or changes the current buying price based on an absent value. The server retains the original Admin cost as protected history evidence. Owner history never returns it; authorized Admin history can return it.

A redacted cost is unknown, not zero. The history model and UI distinguish unknown cost from verified zero. The next metadata phase must handle current price changes separately from immutable historical cost. This does not activate the strict checkout runtime.

## Reproduce with synthetic data

Run the local Firebase callable integration suite and the Android PrimaryCheckoutCallableEmulatorTest on API 37. The test captures an Admin arrival of 2 pieces at ₹41, verifies that modified hashes and leaked private payloads are refused, then processes the actual redacted claim on the Owner's selected primary. The resulting stock increases exactly once; the original request is retained, the primary's buying price is unchanged, and Admin and Owner history responses have different cost visibility. Room remains prerelease schema version 1.
