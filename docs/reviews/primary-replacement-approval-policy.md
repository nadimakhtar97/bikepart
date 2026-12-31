# Primary replacement request: validate before any drain

This Phase 5 source-only candidate covers the normal request to replace an
active primary checkout phone. The requester identifies their own securely
enrolled replacement installation and the current old primary installation
and authority epoch. The server must verify the requester still has Checkout,
the signed request is bound to that user's enrolled key, the current shop
scope matches, and the old authority is still exactly active. A different
epoch, a draining/retired/recovery-required old phone or an invalid enrollment
invalidates the candidate. The old and new phones cannot be the same.

Only another active Admin can review. Approval must not act as a checkout
grant. The next integration step must use the existing Admin drain service
after explicit review, preserve pending operations and old-phone seal, and
only allow new selection/activation after verified retirement. A lost phone
continues to require the existing separate physical reconciliation path.
No client can claim a completed drain or recovery in this request.

For this slice the candidate parser and policy checks are not registered in
the live approval registry or dispatched from any callable. The current
approval registry explicitly rejects the new type; no primary domain code or
stock writes changed. The next source step will integrate canonical signed
proof, typed inbox/state/decision and the existing drain flow with actual
local Firebase and Android tests. Owner-facing replacement UI remains
separately reviewable. No hosted deployment or permission changes.

Test-first: the candidate tests failed before the module existed. The three
focused candidate tests and nine existing approval foundation tests pass.
The full Functions unit suite passes 289/289, zero skips.
