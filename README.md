# bikepart

**An offline-first Android app for motorcycle spare-parts shops.** Track what is in stock, find the right bin or shelf, and complete cash sales in a single shop. The designated primary can sell offline; online secondary phones request checkout through the primary.

## What it does

- **Catalog and inventory:** Create products with permanent SKUs, [photos](docs/product-photos-validation.md#current-phone-workflow), fitment, storage locations, and category-specific fields. Track low stock and record arrivals and corrections. Product templates are disabled in normal builds.
- **Scan and label:** Find products with shared QR labels or link existing barcodes. A shared QR identifies a product, not an individual piece; staff enter the quantity. Preview labels before printing.
- **Carts and sales:** Pause and resume carts, check stock at checkout, calculate cash change, and look up past receipts. Checkout records the sale and deducts stock in one database transaction.
- **Backup and recovery:** Use the available local, classic Drive or managed portable backup workflow. [Choose the right backup or recovery path](docs/backup-and-recovery.md); restoring a copy does not transfer primary checkout authority.

Google Drive backups are for recovery, **not live inventory sync between phones**.
For Firebase sync, offline checkout, and how private photo access differs from backup, see
[How BikePart sync works](docs/sync/live-sync-explainer.md). The final [primary checkout guide](docs/sync/primary-checkout.md) and [ADR 0012](docs/adr/0012-primary-checkout-authority.md) describe the single-writer model; the [interactive explainer](docs/superpowers/plans/BikePart-Checkout-Architecture.html) includes the current model and historical comparisons. Hosted activation is separately gated. The [TSC TE244 USB printing workflow](docs/usb-label-printing.md) is implemented, but physical printer validation is still pending.

## Run locally

Use **JDK 25**, the **Android SDK API 37.1** platform (`platforms;android-37.1`), and **Build Tools 37.0.0**. The app runs on **Android 13 (API 33) or newer**.

```sh
git clone --branch develop https://github.com/nadimakhtar97/bikepart.git
cd bikepart
```

Follow [SETUP.md](SETUP.md#clean-checkout-and-pull-request-checks) to copy the required synthetic fixture. BikePart Debug installs as `com.nadim.bikepart.debug` and uses local Firebase emulators only.

```sh
./gradlew :app:assembleDebug
```

On Windows, use `gradlew.bat :app:assembleDebug`. The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

### Try the app without a cloud account

1. Open the project in Android Studio, select the **debug** build variant and a disposable Android emulator or test device. Run **app** with Launch set to **Default Activity** (not MainActivity).
2. On **BikePart Debug**, select **Staff**, then **Open demo shop**. The Home screen should say **Offline demo · Staff**. Search Stock for `brake`, then open the sample draft in Sales and complete a cash checkout to view the receipt.
3. Select **Exit demo** to discard this visit's changes. Open the demo again as **Admin** to try creating a product, receiving stock and correcting a count. These temporary roles are not live shop or Firebase accounts.

The demo has sample data, no working cloud sign-in, no real camera/scanning or sync, and no persistent shop data. Do not use real customer details. For detailed steps, including the PowerShell install/launch command, see [Open the offline demo shop](SETUP.md#open-the-offline-demo-shop).

For account setup or live-sync development choose [Debug Firebase emulator mode](SETUP.md#debug-firebase-emulator-mode) instead. Real Google sign-in, two-phone Staging and hardware acceptance require their own authorized checks; the demo is not proof of those flows. Do not use Production for a sample test.

## How it’s built

- **Kotlin, Jetpack Compose, and Material 3** for the Android UI.
- [`Shop`](app/src/main/java/com/nadim/bikepart/shop/Shop.kt) is the entry point for shop operations. [Room](app/src/main/java/com/nadim/bikepart/shop/ShopDatabase.kt) stores catalog, stock, cart, and sale data on the device.
- **CameraX and bundled ML Kit** scan codes without a model download. Manual lookup remains available if scanning fails.
- **WorkManager** schedules automatic backups when configured. The app also supports manual backup and restore.

## Tests and design notes

```sh
./gradlew :app:testDebugUnitTest
./gradlew :app:connectedDebugAndroidTest
```

The second command needs a disposable emulator or explicitly approved test device. Verify the serial with `adb devices` and leave only the intended test target connected. Instrumented tests cover stock, checkout, scanning, and backup and restore workflows.

[Shop glossary](GLOSSARY.md) · [Checkout design](docs/cash-checkout.md) · [Offline scanning](docs/contextual-offline-scanning.md) · [Count and correct stock](docs/stock-corrections-validation.md) · [Safe restore](docs/safe-restore.md) · [Release process](docs/releases.md)
