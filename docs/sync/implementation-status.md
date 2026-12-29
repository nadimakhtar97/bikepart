# Current implementation checkpoint

The six-phase primary-authority redesign is implemented in a reviewable stacked
source series. The primary-only stock writer, secure device enrollment, full
verified stock, atomic Room checkout journal, automatic secondary requests,
bounded followers, owner/Admin UI, normal and lost-phone replacement, and
legacy writer retirement are locally exercised. Manual per-product allocation
and its Sync Status section, old mobile stock classes/Room tables and old
direct server admission paths are removed. Room stays v1.

Verified milestones include [#374](https://github.com/nadimakhtar97/bikepart/pull/374)
(50k synthetic local catalog setup), [#379](https://github.com/nadimakhtar97/bikepart/pull/379)
(normal authority replacement), [#382](https://github.com/nadimakhtar97/bikepart/pull/382)
(lost phone recovery), [#385](https://github.com/nadimakhtar97/bikepart/pull/385)
(retired Android runtime), and [#386](https://github.com/nadimakhtar97/bikepart/pull/386)
(strict backend).

Source verification is not Connected Staging or Production activation. The
reviewed stack must be merged in dependency order and the matching Staging
app, normal Functions, rules and primary callable package separately authorized.
The physical Samsung locked/idle, reconnect and replacement drills remain
acceptance gates. No automatic hosted reset, migration, deployment or release.
See [primary checkout](primary-checkout.md), [rollout](live-rollout.md) and the
[implementation plan](../superpowers/plans/BikePart-Primary-Checkout-Implementation-Plan.md).
