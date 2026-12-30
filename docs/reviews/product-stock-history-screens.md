# Product stock activity: open history in a separate screen

Previously, Product Details included three expandable stock activity sections. They made the detail screen longer and mixed history review with everyday product actions.

Now open **More product actions (⋮)** on a product and choose **Stock correction history**, **Stock arrival history**, or **Sale stock history**. Each option opens its own read-only list with the product name and Back button. Corrections and arrivals keep their Newer/Older page buttons; sales keep Load older sales. Empty histories say “No records yet.” Back returns to the same product details. The detail screen no longer displays inline history sections.

The menus respect existing permissions: Admin can review corrections and arrivals, and a user with ReadSales can review sale history when their authorized read session is ready. A sales-only user can see the history menu even without edit permission. Permission loss hides the records. Inactive products retain their permitted history. No changes to stock quantities, checkout, sync, Room, or Firebase.

## Try it

On an isolated Debug shop, create one product, receive and correct stock, and complete a sale. Open each menu item and check the appropriate record, pagination, and Back. Open an empty product's history; it should not show records from the first product. Test a ReadSales-only account and then revoke that permission. Private stock histories must remain hidden.

Verification: regression tests exercise all three destinations, pagination, Back, product identity, read permissions and an empty list. The old inline UI failed the new no-inline-history expectation. Report actual build, lint, JVM and emulator results separately in the pull request.

## Actual verification

- 165 JVM tests passed, including route serialization and role checks.
- Debug APK, device-test APK and lint passed on the final source.
- API 37 emulator: four actual tests passed, including all three history destinations, newer/older pages, Back, permission revocation, empty product history, large text and existing product actions. The RED run failed because inline history was still present; the GREEN run passed.
- Physical phone/Staging not tested. No hosted writes or deployment.

Synthetic emulator screenshots: [overflow menu](product-stock-history-screens/history-menu.png), [corrections](product-stock-history-screens/history-corrections.png), [arrivals](product-stock-history-screens/history-arrivals.png), [sales](product-stock-history-screens/history-sales.png).
