# Product Details mockup parity

The approved visual mockup showed a compact photo-first screen. The original implementation followed the ordering but not the spacing or hierarchy. The image position was outside the carousel, the stock status occupied its own line, and fitment/location and editable alert fields took up most of the details card.

This change keeps the existing Material 3 route and its permission checks:

- The bounded photo decoder and read-only photo viewer are unchanged. A shallower landscape carousel uses a count overlay and dots below it.
- The normal-width product identity and positive stock status share a row. The green stock pill uses a check icon and text; other stock/lifecycle tones stay unchanged. The success text/container contrast is 7.29:1 in light mode and 7.59:1 in dark mode.
- Price and on-hand quantity use equal columns with a divider. The term **on-hand stock** avoids promising a sale that might be disallowed by checkout authority or other validation.
- Buying price (Admin only), fitment, locations, custom fields, opening stock and opening cost are displayed as compact icon/label/value rows. Multi-value and retired fields still appear separately. SKU and raw internal identifiers remain deliberately hidden.
- An authorized editor can expand the low-stock alert row to edit and save the threshold with the same validation; the form is collapsed initially. Viewers do not gain edit permission.
- The existing receive, correct, and preview-label actions remain after the card. Wide layouts use three aligned tonal action tiles; narrow/large-text layouts stack them. The overflow/history actions are unchanged.
- Text wraps or stacks when screen width and font size need it. No checkout, sync, storage, or permission model changes.

Design reference: [BikePart Material 3 guidelines](../ui-guidelines.md) and the approved Product Details mockup in the owner's chat. The screenshot fixture intentionally uses synthetic blue/green images, not production product photographs. Product names, current stock, opening stock, custom fields, and permissions will naturally differ from the illustrative mockup.

## Verification

The new bounds regression reproduced the original layout on API 37: `Photo counter must be inside the gallery`. The updated assertions compare the position counter to the actual gallery bounds, the title to the badge, and label/value baselines. Existing action, access, overflow, history, and large-text assertions remain.

- Debug APK and instrumentation APK built from final source; **165 JVM tests passed**.
- API 37: **3/3 ProductDetailsPresentationTest passed** (136.083 seconds), including 320/412dp, light/dark, normal/double font, photo positions and swipe, view-only gallery, all three action buttons, threshold save callback, overflow actions and permission-scoped history.
- Actual renders: [320dp light, normal type](product-details-mock-parity/light-320-normal.png) and [412dp dark, double type](product-details-mock-parity/dark-412-double-font.png). At normal font all three action tiles are visible in the captured portrait screen. At double font the metrics and fields stack and scroll.
- The new location and alert glyphs are original local outline vectors, not fetched assets.
- Android lint completed successfully. No hosted Firebase or production data were used.
- The supplementary authenticated search/threshold workflow initially failed at the post-Back category summary assertion, after successfully rejecting invalid threshold input and saving valid input. The same failure reproduced on the prior Product Details implementation (icon-only build #395). The active-filter summary is one joined text node, so the test now requires all five filters together rather than incorrectly expecting a standalone category label. The rerun on the new UI passed the complete test, including set/reset and navigation across light/dark and 100/200% font scale using local Auth/Firestore.
