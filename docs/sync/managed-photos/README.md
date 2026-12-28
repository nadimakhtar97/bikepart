# Managed product photos and portable recovery

**Start here.** This implemented but inactive replacement for phone-owned Google Drive sync keeps photo identity independent of storage. It is not active yet. No changes to stock, sales, buying-cost or contact permissions.

| What do I need? | Read |
| --- | --- |
| Architecture, data model, permissions, phone flows | [Design](../../superpowers/specs/2026-12-28-managed-photo-assets-design.md) |
| PR phases, exact checks and implementation status | [Plan](../../superpowers/plans/2026-12-28-managed-photo-assets-plan.md) |
| Server registry/auth foundations | [Phase 2A authority](server-authority.md) |
| Managed head/commit and read contract | [Phase 2B heads](heads.md) |
| Drive-specific implementation prerequisites | [Drive adapter notes](drive-adapter.md) |
| Canonical JPEG validation | [Image validation](image-validation.md) |
| Internal callable/service and local-only harness | [Callable service](callable-service.md) |
| Android encoder and wire compatibility | [Android encoder](android-encoder.md) |
| Android durable queue, accepted refs and local cache | [Android state](android-state.md) |
| Staging runtime packaging and activation guard | [Staging runtime](staging-runtime.md) |
| Connect, consent, reconnect and prerequisites | [Onboarding](onboarding.md) |
| Connect account, capacity, move, reconcile, prerequisites and cost | [Operations](operations.md) |
| Implemented server capacity, retained moves and exact granted-file recovery | [Capacity and relocation](capacity-move-reconcile.md) |
| Bounded Admin preview and resumable managed move jobs | [Bulk move](bulk-move.md) |
| Android portable business subset and restore validation | [Android portable backup](android-portable.md) |
| Portable backup and restore | [Backup](backup.md) |
| Android backup usage and verification boundary | [Portable phone workflow](portable-phone.md) |
| Cancellation races and private preview cleanup | [Managed backup lifecycle](lifecycle.md) |

```mermaid
flowchart LR
  A[Admin: compress and Room queue] --> F[Authorized Functions]
  S[Staff: product photo read] --> F
  F --> R[Asset registry: hash to verified location]
  F --> D[Drive primary or approved secondary]
  F -. future adapter .-> P[Other provider]
  F --> B[Independent portable backup]
```

A product's ordered photo list contains SHA-256 + byte size, never a Drive link. The first photo stays primary. The server resolves the verified location; users never receive storage credentials or public links.

**Vocabulary:** canonical photo = exact compressed bytes; asset = one verified hash/size per shop/dataset; locator = provider/account/folder/object IDs + revision; pin = evidence an operation or backup still needs a location; reconcile = explicit Admin recovery of specifically granted missing files; restore point = complete business snapshot plus all verified blobs.

**Implementation now exists:** server-authorized photo storage, Android offline queue and Staff reads, account capacity/fallback, explicit verified move/reconcile, separate portable backup and isolated historical restore preview. Synthetic local Android/Firebase tests verify these contracts. Current app remains on private phone-owned Drive photos until compatible reviewed Staging server/client gates are explicitly approved and activated. Real Google consent, Drive permissions/quota and physical two-phone acceptance are still pending. No live replacement by portable restore preview. No live data, credentials, billing, deployment, resets or deletions authorized by these PRs.
