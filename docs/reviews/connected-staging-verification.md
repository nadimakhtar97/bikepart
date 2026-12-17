# Verify connected Staging before using it

The [runbook](../sync/connected-staging.md) now gives the exact shop document
the app opens in Staging. A different document name won't work. Keep the
Staging project, test data and dataset identity separate from Production.

The guide also shows how to verify one stock deduction after an offline sale
and measure background reads with both phones closed. Neither check is implied
by a green CI run.

To review, compare the [shop path](../../app/src/main/java/com/nadim/bikepart/sync/SharedShop.kt)
and [scheduled job](../../functions/src/index.mjs) with the guide. After an
approved deployment, use sample data on two phones and record the
[usage trend](https://firebase.google.com/docs/firestore/monitor-usage).

Documentation only. No device, deployment, billing or live usage test ran
for this change.
