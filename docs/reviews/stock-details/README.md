# BikePart Android review

One draft against develop, based on 0a727b65. The source is the editable Remix of BikePart Android Design System, project 211086259614179764. The private snapshot retains DESIGN.md, the Canvas files and renderings, and 74 individually retrieved IDs. The 28 uploaded PNGs, six JPEGs, original notes and component references are separate from generated screens.

## Review follow-up after fb56d48

The comparison sheets below predate these corrections. They show the earlier rollout, not the result of this follow-up. No new device screenshots were captured.

| Surface | Before | Revised behavior and regression coverage |
|---|---|---|
| 14 Add to draft | The destination omitted the origin. An active product with zero pieces could be selected. | List and picker share a number label. A foreign draft reads “Draft 1 · Other phone · Test customer” while its local counterpart omits “Other phone”. The cart ID remains the target. Zero-stock results keep their stock label, but cannot be selected. A selected item that runs out keeps its quantity visible with the field and Add disabled. ProductMetadataVisibilityTest covers both origins, taps, positive stock and a live drop to zero. |
| 20 Sync status | The zero-count review section included healthy photo and live connection messages. Held edits implied phone setup was incomplete. | Connection and local saves have separate text. Waiting distinguishes unsent, queued and awaiting-result edits. Review shows stock conflicts, photo issues and verified rejections. SyncStatusAccessibilityTest covers healthy, waiting, rejected and conflicting states. LiveEditCountsTest checks member, dataset and enrollment boundaries. |
| 23–26 and 30–32 | Search, empty results, retained values and some actions still used archived or retired terminology. | Active and Inactive describe availability. Deleted products remain explicitly labeled. Delete product, Archive product, restore permissions and device retirement remain distinct. LiveProductLifecycleUiTest and ArchivalWorkflowTest check the actual search and retained details. |
| 09 Create Product | The capture loop opened the blank form only. | RolloutReviewTest now exercises Assigned fitment, a prefilled model and a synthetic catalog photo with a labeled removal control in Light and Dark at 360dp and 412dp. This does not exercise the camera or system picker. |

### Sync evidence and limits

For [#236](https://github.com/nadimakhtar97/bikepart/issues/236), the summary reads the existing outbox. It counts unbound awaiting-enrollment rows separately from pending and awaiting-result rows. Only rejected and rejected-awaiting-apply count as rejections. Bound rows must match the local enrollment epoch. No payload, raw error code, identifier or new retry control is shown. The queue also holds draft edits, so the copy says “edits”. Acknowledgement removes rows, including superseded edits. Neither an empty queue nor an active marker proves that an individual edit synced. The overview cannot report a confirmed-edit history. No persistence, transport, authorization or checkout rules changed.

### Activity startup and reproduction

The original develop and PR startup failures are recorded below. Source comparison between 0a727b65 and fb56d48 showed the same phone check and Hilt fixture. The fixture supplied a fixed Admin identity without matching Firebase Auth or a verified shop reader. VerifiedActivityTest uses Debug loopback clients, an anonymous synthetic member, a unique emulator shop and a marker for the test database. The app still checks the signed-in UID, membership and dataset. A failed setup fails the test.

Follow [Debug setup](../../../SETUP.md#clean-checkout-and-pull-request-checks) with a disposable Android emulator, the exact Debug fixture, both adb reverse mappings and Auth and Firestore running for demo-bikepart-ci. The existing named-client PhoneSetupEmulatorTest still uses its own [integration setup](../../../tools/firestore/README.md). Run the Activity workflows only with these synthetic fixtures. SearchWorkflowTest checks the query, sort and category after Details → Back. CheckoutWorkflowTest exercises Sales → Draft → Checkout → Receipt, stale changes and receipt recovery. The Admin, Owner and Staff action guards have separate coverage in LiveProductLifecycleUiTest.

### Verification for this follow-up

- Used a detached worktree at fb56d48 and the checked-in synthetic Debug configuration. Verified that the five startup files (ShopViewModel, ShopSession, PhoneSetup, VerifiedShopReader and HiltShopTest) had no changes between develop and the reviewed head. The earlier 13 failures were not reproduced here.
- Checked the previous captures for 09, 14 and 20. The 09 sheet shows the blank form, not the added variants. Parsed Android resource XML and checked search, empty results, template, draft origin, device retirement and separate Archive and Delete action labels.
- A host-side smoke test using the local Auth emulator for demo-bikepart-ci created two independent anonymous synthetic users. The full Auth and Firestore check stopped before seeding because the official Firestore emulator 1.23.0 JAR download returned HTTP 403. Membership rules and server verification remain untested here.
- ADB listed no device. Android Emulator 37.4.5 with a disposable API 33 image required 7,373 MB for userdata with about 3,921 MB available even after requesting a smaller partition. Hardware acceleration was unavailable (no KVM or vmx/svm). No on-device tests, TalkBack checks, navigation traces or new screenshots ran. Recheck the 13 Activity cases, role guards, stock and sales navigation, picker, sync and the 09 variants on a device before sign-off.
- Ran `:app:assembleDebug`, `:app:assembleDebugAndroidTest`, `:app:testDebugUnitTest` and `:app:lintDebug` with JDK 25, SDK 37.1 and Build Tools 37.0.0. Both APKs built. Lint completed with 0 errors, 219 warnings and 1 hint. All 113 JVM tests passed, including DraftPickerTest and LiveEditCountsTest, with none skipped. Two earlier builds overlapped edits and failed on stale resource symbols and the newly added picker extension respectively. Rebuilding the updated sources resolved both failures.
- `:app:connectedDebugAndroidTest` stopped with `DeviceException: No connected devices!` before executing any of the selected classes. The selection covered ProductMetadataVisibilityTest, SyncStatusAccessibilityTest, StockRouteTest, StockDetailsReviewTest, CartListTest, CartWorkflowTest, CheckoutWorkflowTest, SearchWorkflowTest, AppearanceWorkflowTest, DeveloperOptionWorkflowTest, ArchivalWorkflowTest, LiveCategoryUiTest, LiveProductLifecycleUiTest, LiveSyncReactiveScreensTest and RolloutReviewTest.

## Original comparison sheets

The comparison sheets use synthetic Android data. Each row shows Light before and after at 360dp and Dark before and after at the emulator’s nominal 412dp. Large text is 150% on the wider fixtures. Screens 02 and 03 also have independent normal and large text runs. Fixture captures omit the application shell unless the route supplies it. These checks do not establish full app navigation or hardware behavior.

| Screens | Result and scope | Android comparisons |
|---|---|---|
| 01–03 | Implemented Home tile sizing and draft wording, wrapping status filters, search, prices, thumbnails and a single role-gated edit pencil. Empty means no search results. The zero-catalog state keeps its existing design. | [Home and inventory](home.png) |
| 04, 05, 09, 11 | Implemented shared required fields, pricing before photos and catalog result rows. Product fields already had product-only definitions, search and management. Create, selected models and photos use one form. | [Product forms](forms.png) |
| 23–26 | Implemented New category, editable row actions and confirmation, category details, fields, lookup status and Inactive products. The list includes archived and deleted entries. Archive still requires its own stock checks. Administrator restore remains a separate operation. | [Catalog](catalog.png) |
| 30–32 | Implemented New template, Active and Inactive filters and shared form order. A retired template remains historical. No unsupported activation operation was added. | [Templates](templates.png) |
| 06–08, 10, 16 | Implemented distinct count and arrival summaries, label format and copies, alignment guide, manual fallback and receiving result rows. Label evidence stops before barcode rendering. The camera fixture has no live preview. | [Operations](operations.png) |
| 12–15 | Implemented Sales, Drafts and Completed via the existing permission-gated history route. Delete confirms the selected draft version. Items precede customer fields. The picker names the destination. Checkout retains the existing cash validation and payment action. | [Drafts and checkout](drafts.png) |
| 27–29 | Implemented Completed and item wording, receipt scope and report pieces. The report date range and phone-local scope are unchanged. | [History and reports](sales.png) |
| 17–22 | Implemented settings grouping, selection, local status, waiting and review headings and developer help. Account and backup controls already separate the signed-in role, local capture, recovery and Drive state. No sign-in, Drive or restore was performed. | [Settings](settings.png) |

[Empty Stock and keyboard checkout](states.png) shows the app viewport. Both checkout captures use 360dp and normal text. The keyboard is outside the captured Compose root. Some Stock captures also have a reduced viewport while search has focus.

## Original verification at fb56d48

Debug APK, Android test APK, lint and all 110 JVM tests passed. The emulator used synthetic data. The focused device runs used connectedDebugAndroidTest and direct instrumentation. 133 focused tests passed counting repeats once.

- StockRouteTest (5) passed after updating the Sales selector. LiveCategoryUiTest (40) passed. SalesHistoryQueryTest (2) passed on rerun after an initial receipt-count timeout without changing that test or the app.
- StockDetailsReviewTest (1) checks the route state holder with search, availability and sort after returning from Details. The interactive filter case uses 360dp Light.
- StockCorrectionsTest (4), LabelPreviewTest (2) and ScanningTest (2) passed.
- CartListTest (4), CartsTest (6), CheckoutTest (8) and ReportsQueryTest (12) passed. Removing the last piece leaves the other item intact. The Room test rejects adding an archived product.
- LiveProductLifecycleUiTest (32) and SyncStatusAccessibilityTest (12) passed.
- RolloutReviewTest (1) and CheckoutKeyboardReviewTest (2) passed on both builds. Cash, change and payment remained reachable with the input focused.
- Full activity tests failed on both develop and this branch. SearchWorkflowTest (2), CartWorkflowTest (3) and CheckoutWorkflowTest (3) encountered “Checking this phone…” and “Checkout and changes stay locked until verification finishes.” AppearanceWorkflowTest (4) timed out. DeveloperOptionWorkflowTest (1) could not find More. Stock → Details → Back through the application remains unverified.

Device gaps include manual TalkBack, comprehensive contrast and touch targets, system insets, every width and font combination, receiving with the keyboard, photo and fitment variants, live scanning, USB printing, signed-in account, backups and connected sync. No production services were used.

## State and approval boundaries

- The original 09 Light and Dark pair sets the layout. Assigned Fitment is recorded separately because approval of that generated alternative is unclear. Keep the original form for missing or selected models and attached photos.
- Both 02 Canvas files have populated and no-match layouts. The Dark frame title names the empty state. The wrapping chip requirement supersedes the horizontal prototype in both themes.
- The keyboard variants for 08 and 15 render in Light. No explicit Dark keyboard frame was indexed. The app uses the existing theme there.
- Completed opens the real history destination. A mockup link cannot create a new route or bypass the sales permission. Product details has no Add to draft action.
- Sync text reflects the existing local, pending, conflict and live state. A local save never establishes server confirmation. #19 is Google account and #20 is Sync status.

## Pinned generated frames

Status describes the native implementation. A rendered fixture alone does not confirm the live workflow.

| Generated frame and state | Canvas ID | Compose destination | Flow | Status |
|---|---|---|---|---|
| 02 Stock (Light · 412dp) | node_11302269460325372221 | StockRoute.kt | 1 | Implemented |
| 03 Product Details (Light · 412dp) | node_17696195891481330477 | ProductDetailRoute.kt | 1 | Implemented |
| 09 Create Product (Light · 412dp) | node_10512831133662141810 | CreateProductRoute.kt | 2 | Implemented |
| 13 Cart (Light · 412dp) | node_1955030939026337337 | CartRoute.kt | 4 | Implemented |
| 15 Checkout (Light · 412dp) | node_3168727035392430535 | CheckoutRoute.kt | 4 | Implemented |
| 02 Stock (Dark · 412dp · Empty State) | node_4455850627739046244 | StockRoute.kt | 1 | Implemented |
| 03 Product Details (Dark · 412dp) | node_11316666965884649193 | ProductDetailRoute.kt | 1 | Implemented |
| 09 Create Product (Dark · 412dp) | node_9695539492297089956 | CreateProductRoute.kt | 2 | Implemented |
| 13 Cart (Dark · 412dp) | node_7192568401873888199 | CartRoute.kt | 4 | Implemented |
| 15 Checkout (Dark · 412dp) | node_12088910333654502639 | CheckoutRoute.kt | 4 | Implemented |
| 15 Checkout (360dp · Keyboard Open) | node_9366171954001668164 | CheckoutRoute.kt | 4 | Implemented |
| 04 Edit Product (Light · 412dp) | node_1444930431355761204 | EditProductRoute.kt | 2 | Implemented |
| 04 Edit Product (Dark · 412dp) | node_12877335551151661190 | EditProductRoute.kt | 2 | Implemented |
| 05 Product Fields (Light · 412dp) | node_10094903270655479279 | CatalogFieldsRoute.kt | 2 | Already matched |
| 05 Product Fields (Dark · 412dp) | node_557153955287438707 | CatalogFieldsRoute.kt | 2 | Already matched |
| 06 Physical Count (Light · 412dp) | node_10787198820459912695 | CorrectionRoute.kt | 3 | Implemented |
| 06 Physical Count (Dark · 412dp) | node_4118020279035319921 | CorrectionRoute.kt | 3 | Implemented |
| 07 Product Labels (Light · 412dp) | node_7561491647557333211 | LabelsRoute.kt | 3 | Implemented |
| 07 Product Labels (Dark · 412dp) | node_8231666080165253072 | LabelsRoute.kt | 3 | Implemented |
| 08 Receive Arrival (Light · 412dp) | node_4540154625706493982 | ArrivalRoute.kt | 3 | Implemented |
| 08 Receive Arrival (Dark · 412dp) | node_14568825902791933909 | ArrivalRoute.kt | 3 | Implemented |
| 08 Receive Arrival (360dp · Keyboard Open) | node_432895896761297540 | ArrivalRoute.kt | 3 | Implemented • IME check pending |
| 10 Scan Barcode (Light · 412dp) | node_2190142394959316714 | ScanRoute.kt | 3 | Implemented |
| 10 Scan Barcode (Dark · 412dp) | node_11428932498491238017 | ScanRoute.kt | 3 | Implemented |
| 11 Find Catalog Details (Light · 412dp) | node_18217569810842459100 | CatalogSearchRoute.kt | 2 | Implemented |
| 11 Find Catalog Details (Dark · 412dp) | node_9693991564233939476 | CatalogSearchRoute.kt | 2 | Implemented |
| 16 Receive Stock List (Light · 412dp) | node_16916447697424599357 | ReceiveProductsRoute.kt | 3 | Implemented |
| 16 Receive Stock List (Dark · 412dp) | node_11617669852053870746 | ReceiveProductsRoute.kt | 3 | Implemented |
| 27 Sales History (Light · 412dp) | node_10715648531606657910 | SalesRoute.kt | 4 | Implemented |
| 27 Sales History (Dark · 412dp) | node_1680903439925176657 | SalesRoute.kt | 4 | Implemented |
| 28 Receipt (Light · 412dp) | node_12248021209132165366 | ReceiptRoute.kt | 4 | Implemented |
| 28 Receipt (Dark · 412dp) | node_10645800366766540842 | ReceiptRoute.kt | 4 | Implemented |
| 29 Reports (Light · 412dp) | node_11304744408423225806 | ReportsRoute.kt | 4 | Implemented |
| 29 Reports (Dark · 412dp) | node_10638265563742687822 | ReportsRoute.kt | 4 | Implemented |
| 23 Categories (Light · 412dp) | node_12479369932236782867 | CategoriesRoute.kt | 2 | Implemented |
| 23 Categories (Dark · 412dp) | node_14149313095162690690 | CategoriesRoute.kt | 2 | Implemented |
| 24 Category Details (Light · 412dp) | node_6470490213567632573 | CategoryDetailRoute.kt | 2 | Implemented |
| 24 Category Details (Dark · 412dp) | node_3882329367890612921 | CategoryDetailRoute.kt | 2 | Implemented |
| 30 Product Templates (Light · 412dp) | node_2382805183873753778 | TemplateListRoute.kt | 2 | Implemented |
| 30 Product Templates (Dark · 412dp) | node_2585167857066178142 | TemplateListRoute.kt | 2 | Implemented |
| 31 Template Details (Light · 412dp) | node_15152262801367180369 | TemplateDetailRoute.kt | 2 | Implemented |
| 31 Template Details (Dark · 412dp) | node_11848390295778669687 | TemplateDetailRoute.kt | 2 | Implemented |
| 32 New Template (Light · 412dp) | node_17437772730500840386 | TemplateFormRoute.kt | 2 | Implemented |
| 32 New Template (Dark · 412dp) | node_17586222896564794062 | TemplateFormRoute.kt | 2 | Implemented |
| 17 More (Light · 412dp) | node_10539822831407797922 | MoreRoute.kt | 5 | Implemented |
| 17 More (Dark · 412dp) | node_8097886015699551397 | MoreRoute.kt | 5 | Implemented |
| 18 Appearance (Light · 412dp) | node_4337359154967866236 | AppearanceRoute.kt | 5 | Implemented |
| 18 Appearance (Dark · 412dp) | node_13533832918618630932 | AppearanceRoute.kt | 5 | Implemented |
| 20 Sync Status (Light · 412dp) | node_2749433514572971231 | SyncStatusRoute.kt | 5 | Implemented |
| 20 Sync Status (Dark · 412dp) | node_8818942675734328377 | SyncStatusRoute.kt | 5 | Implemented |
| 25 Fitment & Locations (Light) | node_14893228102773989881 | FindingLookupsRoute.kt | 2 | Implemented |
| 25 Fitment & Locations (Dark) | node_8973612231177163523 | FindingLookupsRoute.kt | 2 | Implemented |
| 26 Inactive products (Light) | node_5532006625220127935 | ArchivedProductsRoute.kt | 2 | Implemented |
| 26 Inactive products (Dark) | node_4941065692501749154 | ArchivedProductsRoute.kt | 2 | Implemented |
| 01 Home (Light) | node_15098878881950392034 | HomeRoute.kt | 1 | Implemented |
| 01 Home (Dark) | node_10985713122309147259 | HomeRoute.kt | 1 | Implemented |
| 12 Sales Drafts (Light) | node_15582627572928196650 | CartsRoute.kt | 4 | Implemented |
| 12 Sales Drafts (Dark) | node_9664195425806325081 | CartsRoute.kt | 4 | Implemented |
| 14 Add to draft (Light) | node_14546232588468694482 | CartProductsRoute.kt | 4 | Implemented |
| 14 Add to draft (Dark) | node_17506387291268030480 | CartProductsRoute.kt | 4 | Implemented |
| 19 Google Account (Light) | node_6140981312766163701 | GoogleAccountRoute.kt | 5 | Already matched • device check pending |
| 19 Google Account (Dark) | node_6011517543118293042 | GoogleAccountRoute.kt | 5 | Already matched • device check pending |
| 21 Developer Options (Light) | node_13443709302056304427 | DeveloperOptionRoute.kt | 5 | Implemented |
| 21 Developer Options (Dark) | node_12180464888426157654 | DeveloperOptionRoute.kt | 5 | Implemented |
| 22 Shop Backups (Light) | node_5562839995565733743 | BackupsRoute.kt | 5 | Already matched • device check pending |
| 22 Shop Backups (Dark) | node_12994107405053579622 | BackupsRoute.kt | 5 | Already matched • device check pending |
| 03 Product Details — With Photos (Light) | node_7882785693289160906 | ProductDetailRoute.kt | 1 | Implemented • gallery check pending |
| 03 Product Details — With Photos (Dark) | node_13515583786230447482 | ProductDetailRoute.kt | 1 | Implemented • gallery check pending |
| 09 New Product — Assigned Fitment (Light) | node_6684399094523999486 | CreateProductRoute.kt | 2 | Blocked • variant approval unclear |
| 09 New Product — Assigned Fitment (Dark) | node_9116537963068792772 | CreateProductRoute.kt | 2 | Blocked • variant approval unclear |
| 09 New Product — Photos Added (Light) | node_10786249102773678804 | CreateProductRoute.kt | 2 | Implemented |
| 09 New Product — Photos Added (Dark) | node_6793380628434619627 | CreateProductRoute.kt | 2 | Implemented |
| 09 New Product — Model Selected (Light) | node_14492223846023772256 | CreateProductRoute.kt | 2 | Implemented |
| 09 New Product — Model Selected (Dark) | node_8506260784994614637 | CreateProductRoute.kt | 2 | Implemented |

## Debug launcher follow-up

[Build and launch instructions for Android Studio and PowerShell](../../../SETUP.md#open-the-offline-demo-shop)

Only Debug replaces the launcher. **Open emulator mode** starts MainActivity
without arguments and retains normal account verification, membership and phone setup.
**Open demo shop** creates a new temporary Room database in private no-backup storage
and seeds it with Shop.addDummyData. The demo does not register this database with
the account repository, sync workers or backup. The Staff fixture is limited to
the local UI and sales reader. It cannot authorize an account. Existing Room cart
and checkout operations handle changes. The Debug application still initializes
its usual loopback-only Firebase clients independently.

Look for `step=demo_open outcome=ready` or `step=demo_open outcome=failed reason=local_storage`.
Rotation retains the visit. Exit cancels pending work, closes the shop and requests
database deletion. An abrupt process kill can leave a private temporary file behind.
The next visit creates a fresh database and never looks up previous files.

Use DemoLauncherTest on a fresh signed-out installation to check the launcher,
Staff restrictions, Stock search and return, draft checkout, receipt recreation,
reset, unchanged normal shop and the separate sign-in screen. DemoIsolationTest
checks the source boundary. Device validation should also cover 360 and 412 dp,
both themes and TalkBack. Device photo administration and real phone setup
remain in the regular gated flow.

### Initial Staff verification at 01c9d7f

- Both new JVM isolation assertions failed before implementation and passed after it.
- A temporary Robolectric 4.18.1 API 35 Compose probe passed with 360 dp/night
  and 412 dp/day configurations. It checked launcher resolution, Home, Stock
  search for brake pads, Details without Edit, Back preserving the query, Sales,
  pending draft, exact cash checkout, receipt recreation and fresh sample data
  after exit. Firebase Auth stayed signed out. Normal Room snapshots and sales
  matched before and after. The emulator button's intent opened MainActivity
  at Google sign-in without showing Home.
- The first host run failed because Robolectric skipped AndroidX Startup. A
  plain Application isolated the route check. The final probes explicitly ran
  DebugFirebaseInitializer before the real ShopApplication.onCreate and used
  the synthetic Debug fixture without a Firebase server. The temporary harness
  and dependencies were outside the repository. These were semantic checks,
  not screenshots, real Google sign-in or device startup evidence.
- All 115 Debug JVM tests passed. Debug and instrumentation APKs assembled.
  aapt found just the demo launcher alongside MainActivity and the Debug
  Firebase initializer. The first lint run flagged the missing explicit
  exported attribute on the Debug MainActivity override. It now matches main.
  The repeat lintDebug run passed with 0 errors, 221 warnings and 1 hint.
- The focused connectedDebugAndroidTest invocation in SETUP failed with
  `DeviceException: No connected devices!` before executing any tests. The
  API 33 AVD required 7372.80 MB for userdata with 3176.73 MB available.
  KVM was unavailable. Cold device startup, real provider order, TalkBack,
  screenshots, online emulator sign-in and authenticated workflows remain
  unverified. Connected Staging and Release were checked by source separation
  only. Neither variant includes src/debug, and neither was built or run.

### Staff and Admin workspaces

Choose a workspace before opening the demo. Each visit has a separate sample
database. Exit and start a new visit to change workspaces. Follow the
[walkthrough](../../../SETUP.md#open-the-offline-demo-shop) for both paths.

| Workspace | Available for review |
|---|---|
| Staff (default) | Home, Stock, product details, drafts, picker, cash checkout, receipts, sales history, Appearance and Inactive products |
| Admin | Local tool list, active product summary, New product, Edit details, category creation and field management, fitment and locations, stock receipts, physical counts, damage, loss and Appearance |

Admin names the tools shown. It creates no Admin membership, verified account
or remote actor. The Admin route list is separate from the Staff routes.
CreateProductRoute and EditProductRoute use the regular ProductForm and its
ProductFormInput mapping. A header slot, empty by default, provides the
demo price field and sample icon. Their position and the Admin list and
summary differ from the authenticated UI. The sample image is a per-visit
selection held in memory. No device URI, camera, photo import, upload or
photo persistence is involved. The local adapter sends form values to
Shop.createFromCatalog, editProduct, receiveStock and correctStock. Stock
transactions keep their existing validation and operation identities.

This does not cover the entire redesign. Templates, lifecycle administration,
stock history, labels, scanners, reports, accounts, backup, sync and the
gated Developer Options screen are outside these demo paths.

### Workspace regression checks

- The new Admin probe first failed because the launcher lacked an Admin choice.
  The temporary API 35 Robolectric probe described above then ran each workspace
  in its own test process to avoid duplicate Firebase initialization. Both
  passed with 360 dp/night and 412 dp/day. These were Compose semantic checks.
- Admin opened fitment settings, added Demo gears, opened category details,
  returned to a partially filled form, assigned Road 125 and created a product
  with a sample icon. Edit retained the icon, buying price and fitment. Renaming,
  receiving two pieces and correcting the physical count gave balances of 3,
  5 and 4. More opened without login. The first attempt at saving an imported
  icon failed on the host. The final fixture uses only a visit-local selection.
  The probe did not test real photo storage, damage or loss.
- Staff repeated Stock search, Details and Back, draft checkout, receipt
  recreation, reset and emulator-mode sign-in screen checks. Both probes
  confirmed signed-out Auth and unchanged normal Room snapshots and sales.
- All 116 Debug JVM tests passed. Debug and instrumentation APKs assembled.
  Debug lint passed with 0 errors, 221 warnings and 1 hint. Offline Staging
  assembled, launched from MainActivity per aapt and contained no demo DEX classes.
  The focused DemoLauncherTest and DebugFirebaseTest connected run stopped
  before any tests with `DeviceException: No connected devices!`. Device
  startup, TalkBack and actual display review remain outstanding.

### Handoff for PR Test Builds

The [one-file patch](after-252.patch) targets the shared Debug More screen.
It is intentionally unapplied. It was checked with `git apply --check` and
compared with the standalone Debug composable in
[#252 at e987659](https://github.com/nadimakhtar97/bikepart/blob/e9876595f417f6f0d8a0e7b19f8aee49cbc89499/app/src/debug/java/com/nadim/bikepart/ui/settings/PrTestBuilds.kt).
After both changes are present, from the repository root run

```sh
git apply --check docs/reviews/stock-details/after-252.patch
git apply docs/reviews/stock-details/after-252.patch
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
```

Acceptance test on a disposable signed-out Debug installation after integration

1. Stop Firebase emulators and disable networking. Open Staff → Open demo shop
   → More. Expect PR Test Builds, Pull request number and a disabled Check build.
   No sign-in prompt, account tools or update request should appear on entry.
2. Enter 251. Check build should enable. Tap it and expect “Could not check
   build metadata” while offline. No browser or installer should launch by itself.
3. Exit and repeat with Admin → Open demo shop → More. Verify the normal
   emulator-mode sign-in gate still applies and Auth remains signed out.
4. Run #252's update tests, including package, version, signature and installer
   consent checks. Verify neither Staging nor Release exposes the demo.
   The integration has not been built or run on this branch.
