# Rehearse a shop pilot on one test phone

The [pilot issue](https://github.com/nadimakhtar97/bikepart/issues/96) names the
release gates. This checklist gives reviewers one sample shop and exact results
to compare after a sale, an app restart, and a restore. Use a spare phone and
sample data. Do not install over the shop phone or connect this test to the
shop's Drive folder or shared shop.

## 1. Make and reopen an offline sale

1. Create **Pilot brake shoe** at ₹80 with 5 pieces, and **Pilot gasket** with
   3 pieces. Set up the brake shoe's QR label before going offline. Note that
   Sales history starts empty.
2. Turn on airplane mode and make sure Wi-Fi is also off. Scan the brake shoe
   into a new cart, set the quantity to 2, and add one gasket. Tap **Remove
   line** on the gasket and wait for the cart to say it is saved. Use **Cart
   actions → Save and return to carts**, then reopen it. Expect one line, a
   total of ₹160, and no change to stock yet.
3. Open **Checkout**. Enter ₹150 and check that no sale is recorded and the cart
   survives. Then enter ₹200 and complete the cash sale. Expect ₹40 change.
4. While still offline, close BikePart, force-stop it from Android's app info,
   and reopen it. In **More → Sales history**, find exactly one receipt for
   two brake shoes, total ₹160, cash ₹200, change ₹40. Stock should show 3
   brake shoes and 3 gaskets. The completed cart should no longer be unfinished.
5. In a separate cart, add a brake shoe and wait for the save. Open **Discard
   cart** from the menu. Cancel once and check that the cart remains, then
   confirm. The cart should disappear; the receipt count and stock should stay
   unchanged. Try the cart buttons with the keyboard open and large system text.
   Close the keyboard if the checkout button is hidden to make room for editing.

See [cash checkout](../cash-checkout.md) for what the app saves and what happens
when the stock check fails.

## 2. Print and scan the real label

Use the spare phone and intended TE244 printer. Follow the
[USB printing guide](../usb-label-printing.md) to preview and print one brake
shoe label. Scan the physical output back into BikePart and check that it
picks the same product without changing stock. Record the phone, Android version,
printer model, and result. A preview or emulator scan does not pass this check.

## 3. Restore onto a spare replacement phone

Reconnect the test phone. Save a new unfinished cart containing one brake shoe,
then wait for the save before making a Drive backup with the test account and
folder. Record the verified capture time. Follow the
[replacement phone guide](../active-phone-replacement.md) and validate the exact
capture in [Restore preview](../restore-preview.md). Replace only the spare
phone's test shop. Check the ₹160 receipt, both stock counts at 3, and the
unfinished cart for one brake shoe. After retiring the old **test** phone and
activating the replacement, verify a fresh Drive backup from the replacement.
Preview alone does not prove the restore or new backup worked.

## Record which steps passed

Record the build or commit, test phones, date, and a pass, fail, or not-run for
each section. For a failure, write the first step where the result differed and
what was visible. Use sample data in any screenshot. Follow the
[release procedure](../releases.md) for signed-build and upgrade checks; this
checklist does not authorize publication.

The offline interruption and large-text checks adapt Android's
[core app quality guidelines](https://developer.android.com/develop/adaptive-apps/quality-guidelines/core-app-quality)
to a shop counter. The paths and expected results were reviewed against the
code and existing guides. No device, printer, Drive restore, or APK was tested
as part of adding this document.
