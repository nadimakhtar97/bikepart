# New product form: approved design and actual UI

Nadim approved the [visual mockup](new-product-form/approved-mockup.png) on
2026-12-30. This PR changes the actual New product route, not product or
checkout rules. It is one scrollable form, not a multi-step wizard.

## What changed

- The optional Admin photo section starts the form. The preview strip keeps an
  Add photos tile visible, with direct Take photo and Choose from gallery
  shortcuts to the existing camera and picker. The first picture remains the
  stock thumbnail; removal keeps a 48dp touch target with a smaller visual icon.
- Basic details, opening stock/prices, category fields and fitment/locations
  remain grouped in shared Material 3 surfaces. Single selected category,
  choice and make values occupy one outlined field instead of an empty disabled
  search bar plus chip. Multi-selection still shows removable choices. Selected
  single values can be cleared to search again.
- Prices use two columns when space permits and stack at narrower widths or
  larger fonts; whole pieces/rupees and private buying-cost visibility remain
  unchanged. The category-management link now belongs inside its section.
- Save product remains visible in the bottom footer as the fields scroll;
  input errors can bring the affected text field/category into view. A pending
  save or camera preparation still disables it. There is only one submit action.
- The existing shared authority submission, validation, saveable form values,
  process-death camera journal, permissions, pending request status and existing
  Edit/Template layout are retained. No change to Room or Firebase.

## Compare the real screen

| Approved design | Actual API 37 light screen |
| --- | --- |
| [Mockup](new-product-form/approved-mockup.png) | [Top](new-product-form/actual-light-top.png), [prices](new-product-form/actual-light-prices.png), [lower fields](new-product-form/actual-light-lower.png) |

[320dp dark at 200% font](new-product-form/actual-dark-large.png) demonstrates
wrapping with the same persistent Save action. The preview photographs in the
approved sketch were conceptual; actual screenshots use synthetic fixture part
silhouettes (not shop data). Native system insets, field heights and the clear
icon remain appropriate to Android; the price row is reached with a small scroll
on this emulator. Actual multiple fitment/location selections retain chips rather
than replacing them with a single location value.

## Try it

In a disposable Debug shop, open New product and enter a title/category, stock
of 40, buying price 280 (Admin) and selling price 450. Try the photo shortcuts,
choose a category field, select assigned fitment and location, then scroll up
and down: Save product should stay visible. Set invalid stock or price, and
correct the error without losing draft values. Confirm the new product and stock
through the existing primary-authority operation. Repeat at high font scale and
with the keyboard open. The Debug-only standalone Demo uses its separate sample
form; this change targets the actual shop route.

## Verification

- RED: actual API37 `NewProductPresentationTest` failed on the untouched baseline
  because Save product was not displayed at the beginning of the form.
- GREEN: `NewProductPresentationTest` and `RolloutReviewTest#createProductFitmentAndPhotoVariants`
  passed on the updated native route (2 tests, 35.628 seconds); eight width/theme/font
  variants verify photo-first order, fixed footer, two-column/stacked prices, saved
  field values, selected fitment, locations and photos. Original photo controls
  remain reachable after scrolling.
- Debug APK, Android test APK, 165 JVM tests, and Android lint passed in the final
  parity build. Actual physical Samsung camera, Connected Staging and hosted
  Firebase were not tested.
- Isolated `demo-bikepart-ci` Auth/Firestore on API37: **9/9** tests passed in
  77.649 seconds (`ProductPhotoWorkflowTest`, `PrimaryCatalogFormUiTest`,
  `DurableCameraRouteTest`). Direct gallery and camera buttons, photo replacement,
  removal, reopening, actual primary stock lifecycle and cold-start/revoked
  workspace camera recovery all passed. Camera intent used a synthetic test
  bitmap, not a physical camera.
- Two additional authenticated `AppearanceWorkflowTest` cases passed (50.058
  seconds): theme persistence/primary colors, normal and double font, keyboard
  focus, field validation and the [visible Save action above the keyboard](new-product-form/actual-keyboard-dark-large.png).
- Total: **13 Android instrumentation tests**; 165 JVM tests, build and lint
  green. All data was synthetic. No deployment or production access.
