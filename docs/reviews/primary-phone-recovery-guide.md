# Recover or replace a primary phone without guessing stock

## Problem and change

The checkout and Staging guides already explain the safety model, but the
day-to-day instructions stop at "reconcile all stock." An Admin facing a
lost primary needs the real sequence of buttons and what each status means.

The [primary checkout guide](../sync/primary-checkout.md#phone-replacement-and-loss)
now describes when to wait, when to perform a planned handoff, and when to
use permanent-loss recovery. It explains explicit counts including zero,
archived/deleted products, unknown save replies, missing-count verification,
replacement activation and manually closing a checkout with an unknown
outcome. The Sync status guide links directly to those steps.

Example: server stock is 2, but only 1 is on the shelf. Record the actual 1
and reconcile; the missing receipt is not invented. A temporarily offline
primary is not a lost primary.

## How to review

Walk through the documentation against the UI and the
[connected Staging acceptance drills](../sync/primary-connected-staging-drills.md).
The steps were checked against `PrimaryDeviceControls`,
`PrimaryLostRecoveryControls`, `CheckoutRoute`, their string resources
and the strict primary ADR. The review references Square and Shopify's public
operator guidance, not their internal implementation.

Docs only: checked exact UI labels, links, state conditions and diff.
No Android builds or new device tests; no recovery, reset, deployment,
or production access performed. A real two-phone hands-on drill remains
separate and must use approved test data.
