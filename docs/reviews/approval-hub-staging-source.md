# Approval Hub: isolated Staging notification dispatcher source

The ordinary live-sync Functions index remains unchanged. This separate local
source package contains seven Approval Hub callables and two notification
triggers: creation of a private outbox event, and a bounded due retry scan every five
minutes. New events still trigger their first delivery attempt immediately;
only abandoned/failed pages and other due work wait for the scheduled scan.
The latter processes at most 20 event IDs and one leased page of at most 25
bindings per event per invocation; it uses the same durable next-attempt and
lease rules, not a parallel approval/stock writer. A failed event page does not stop other validated due IDs. The provider receives opaque generic hints only.

Both runtime flags default off. The callable and notification worker have
separate planned dedicated keyless Staging service identities. Exact trusted
project, managed runtime and purpose identity checks occur before SDK/ADC
initialization; request JSON cannot set them. These checks are not evidence
that any hosted identity or IAM is configured. The Staging source packager
copies only committed source/lockfile and rejects Production/emulator/deploy
arguments, returning provenance with both switches disabled. No release
packaging or hosted operation is included.

To review locally use `node tools/ci/test-approval-hub-staging-source.mjs` from
the exact committed branch. The new runtime tests inspect the endpoint
exports and false defaults without SDK initialization. Existing local
Firebase tests exercise the actual scheduler wrapper with a synthetic
messaging adapter and bounded paginated due queue.

Before any actual Staging rollout, separately approve account creation and
least-privilege IAM (callable Auth/Firestore, notifier Firestore/FCM), reviewed
rules/indexes, TTL retention of binding challenges/rates, explicit feature
flags and Android variant configuration. A deployed five-minute retry scheduler
would normally invoke 288 times each day even with the runtime disabled, so deployment itself
needs approval. No real device token, provider push, hosted job or database
change has been performed. Additional approval types, in-app state and
physical acceptance remain on the approved plan.

Verification: RED missing runtime/packager, then 283 Functions unit, full
Functions CI (including Unicode parity and exact source-package tests), 133
local Firebase integration and 34 Firestore rules tests pass, with no skips.
No Android code changed; no new physical/hosted claim.
