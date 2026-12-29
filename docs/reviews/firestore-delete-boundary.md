# A Firestore delete is not a sale reversal

> Historical evidence only. This predates the current strict primary checkout authority and is not an active rollout or stock-write guide. See [ADR 0012](../adr/0012-primary-checkout-authority.md).

The sync guide used “a console document” without saying which collection.
Someone testing with a sale could think it should vanish from the phone.
The guide now distinguishes a supported catalog deletion from a removed
sale document and points to the isolated staging plan.

For a safe example, follow the [staging plan](https://github.com/nadimakhtar97/bikepart/issues/136)
using a zero-stock sample part with no cart lines. In a connected test shop,
the part should leave active Stock but keep its history. Do not delete a
sale document to test this. No Firebase project or app code was changed.

Checked the [sales listener](../../app/src/main/java/com/nadim/bikepart/sync/StockSync.kt)
and the [catalog console bridge guide](../sync/console-editing.md). Firestore
[can report removed documents](https://firebase.google.com/docs/firestore/query-data/listen#view_changes_between_snapshots),
but BikePart's receipt import does not treat removal as a reversal. No phone,
emulator, or Firestore test was run.
