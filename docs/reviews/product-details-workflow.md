# Product Details: everyday stock work first

> Historical review: the inline stock activity sections below were later replaced by [dedicated history screens](product-stock-history-screens.md).

The detail screen was previously a long series of sections. The main photo
appeared once in the summary and again in the gallery, and frequently used
stock actions were scattered among catalog management and availability changes.

## Updated layout

1. **Summary:** one swipeable photo gallery that includes the primary photo,
   with a current/total count. Tap a photo to use the existing fullscreen viewer. Name, category, selling price, available pieces and stock
   status remain prominent; buying cost and photos are still Admin-only.
   At large fonts or narrow widths the photo and text stack.
2. **Product actions:** Receive stock, Correct stock and Preview product labels
   appear immediately after the summary when permitted. Correct stock opens a
   clear choice between physical count, damage and loss; it still uses the
   existing correction screens, validation and stock transaction.
3. **Fitment and locations, product details:** assigned vehicles and storage
   locations are near the summary. Description, current and historical custom
   fields, opening stock/cost, and the editable low-stock threshold remain.
4. **Stock activity:** correction, arrival and sale history have individually
   expandable rows. Each retains its existing paging position when collapsed
   and expanded, with an empty or loading message if needed. Stock history
   is still Admin-only; sale history requires an authorized sales-read session.
5. **Availability:** archive and delete are separate bottom sections with
   the existing explanations and delete confirmation. Deleted products remain
   read-only with the existing Admin-only restore action. Inactive/deleted
   products retain label preview for authorized Admins.

Edit stays in the top bar. Copy catalog details, Create template from product
and Manage product fields are in the adjacent overflow menu rather than three
additional full-width rows. No draft creation, additional stock action, database,
sync, checkout, backup, photo storage or permission changes were added.

## Verification

The focused UI test covers the real Product Details route with synthetic data:
360/412dp, light/dark, 100%/200% fonts, gallery swipe and fullscreen selection,
touch targets and action callbacks, independent role grants, private costs/photos,
stock-history pagination across disclosure and sales-read access. Existing
workflow tests were updated for the new interaction steps, not their business
expectations. Report actual local build, lint, emulator/runtime and APKSim
smoke results in the pull request; APKSim does not verify real camera, permissions,
hardware or authenticated shop behavior.
