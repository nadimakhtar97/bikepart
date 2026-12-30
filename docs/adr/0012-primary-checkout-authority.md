# One primary checkout authority for each shop

**Status:** Accepted final architecture. Source implemented and locally exercised; Connected Staging and Production activation remain separately gated. The former manual allocation architecture is retired.

## Why change?

Manual allocation previously required an Admin to reserve quantities per product for one phone. Ten units with three reserved meant seven sellable online and three offline. The former limit was 450 products. At 50,000 products this is impractical. Making the same ten independently available on two devices would allow duplicate selling.

## Decision

An Admin designates one primary **installation**. The shop owner or authorized seller signs in normally; an Admin need not stay logged in there. User Checkout permission and primary device authority are distinct.

The primary Room ledger serializes all stock-changing operations, both online and actually offline. The primary can sell the entire verified local stock, without manual SKU quantities. Secondary phones can browse and draft within their permissions. For online checkout or stock changes, they send requests to the primary, which automatically validates and processes them. They may show a confirmed receipt only after verification. If the primary is unreachable, no independent stock mutation is allowed.

```mermaid
flowchart LR
  B[Secondary phone] -->|Authenticated request| F[Firebase request queue]
  F -->|Claim and validate| A[Primary phone]
  A -->|Atomic sale and stock change| R[(Primary Room ledger)]
  R -->|Idempotent ordered publication| F
  F -->|Verified original receipt| B
  A -->|Actual offline checkout| R
```

The server cannot instantly detect disconnection. Presence is a UI hint, never authority. A missing response is not a failed sale: recover the same operation ID and receipt. Preserve the originating cashier, cart and installation independently of primary executor. Current permission, dataset, lifecycle and generation fences remain.

## Safety and recovery

- One active authority epoch bound to an authenticated enrolled installation, not a public phone code or UID alone. No private key in backups or logs.
- Receipt, stock, cart completion and ordered pending publication are one Room transaction. Remote publication is epoch-fenced, ordered and idempotent. No partial multi-line commits.
- Arrivals, corrections, initial stock and lifecycle changes use the same authority; secondary stock requests need proper permission. Pure drafts/metadata are independently editable only when safe.
- Uncertain responses, explicit access denials and stale epochs never fall back to another checkout path.
- Lost primary: freeze, retire old authority, reconcile synced receipts and physical stock, record auditable adjustments, then activate a replacement. Unreplicated lost receipts cannot be recovered. A disconnected old device cannot instantly learn revocation; reject old epoch publication.
- Pre-release, disposable test data only: keep Room v1, remove manual allocation fields, old code, obsolete guides and Sync Status Offline checkout stock. No legacy migration or permanent compatibility mode. No hosted data deletion or deployment without separate authorization. Backup/restore cannot clone authority.

## Verification

Primary sells all ten offline; one last unit and competing secondary requests; network/process interruption; duplicate retries; wrong-device same account; stale permission/epoch; replacement; 30k/50k synthetic catalog and bounded updates. Hosted Staging verification requires separate approval.

## Read next

- [Simple primary checkout guide](../sync/primary-checkout.md)

- [Interactive architecture explainer](../superpowers/plans/BikePart-Checkout-Architecture.html): historical models and approved final design.
- [Implementation plan](../superpowers/plans/BikePart-Primary-Checkout-Implementation-Plan.md)
- [Phase 1 writer audit and review](../reviews/primary-checkout-authority-baseline.md)
