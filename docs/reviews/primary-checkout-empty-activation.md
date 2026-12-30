# Primary checkout: empty first activation (Phase 3B.1)

This is a local-testable server capability, not a deployed checkout path.

## The simple rule

The Admin selects an enrolled phone. Selection only prepares the authority and
fences the previous stock writers. The chosen phone then signs a fresh challenge
with its installation key while its logged-in seller still has checkout access.
Only that proof can activate the first authority.

First activation is deliberately restricted to a clean pre-release shop. The
server checks for stock balances, stock operations, sales, old checkout attempts,
proofs and reviews, offline designation, primary commits and product heads
(including deleted products). The checks use bounded existence queries, not a
catalog scan. It checks before creating the preparation fence and again during
activation. It never deletes or migrates data. An existing non-stock setup, such
as categories, does not prevent activation.

An expired or wrong-key challenge, switched Firebase user, revoked member, changed
live epoch/fence or already-active authority cannot create a second authority.
An exact consumed challenge can return the original active result while the
first zero-sequence activation remains valid. Status lookup allows recovery of
a lost response; activation never authorizes stock writes by itself.

## Remaining gates

- Android must verify the empty local Room baseline, current signed installation
  and server response before storing a local authority. No production client
  calls this activation capability yet.
- Ordered stock publication, atomic server receipts and secondary requests are
  separate implementation steps.
- Hosted Functions exports and activation remain unchanged. Production and
  staging data are not touched.
- The portable backup contract now matches the Room v1 identity introduced in
  Phase 3A. Its business table list stays unchanged; local authority and stock
  journal are installation-only, not portable backup data.
