# Android durable photo state (inactive foundation)

[Start here](README.md). The phone stores canonical hash/size references, not provider IDs or credentials. An Admin edit captures the ordered local references and one stable operation in the same Room transaction. The per-reference upload ID is stable across process restarts and retries. A newer edit is never settled by an older acknowledgement. Server-accepted heads are separate from optimistic edits and are scoped to one verified shop/dataset/epoch. Staff receive only accepted references, not another Admin's pending photos, costs or tokens.

```mermaid
flowchart TD
 A[Admin selects photo] --> B[Canonical encoder: <=500 KB]
 B --> C[Room transaction: refs + durable operation]
 C --> D[Upload and verify exact bytes]
 D --> E[Publish ordered head with stable operation]
 E --> F[Accept metadata and advance independent cursor]
 F --> G[Fetch and verify each missing blob]
 G --> H[Refresh missing-image UI]
```

- `managed_photo_state`: local generation binding and independent cursor/cache readiness.
- `managed_photo_pending`: stable operation and immutable ordered refs, actor, timestamp/counter; no credentials.
- `managed_photo_accepted`: server head evidence used for read projection.

These are explicitly local-only tables. This changes the prerelease Room V1 identity; old prerelease archives are not silently accepted under a new schema. No live database migration/reset was attempted. Existing legacy mode and financial streams remain unchanged with default builds. A managed marker cannot adopt or silently discard existing legacy photo rows; legacy migration is out of scope for the disposable initial staging dataset.

The mode probe is authenticated and scoped to the active v2 generation. Legacy is returned only when neither managed marker nor cursor exists; ambiguous marker evidence does not permit fallback. Managed metadata and binary cache are independent, so missing bytes do not mean photo deletion. Fresh phone core setup remains separate and must not fail because a managed image is temporarily unavailable.

The next stacked phase wires foreground ShopSession, WorkManager and verified fresh-phone receiving, only behind the explicit Connected Staging opt-in. Account enrollment UX, capacity, backup/restore and rollout remain pending. Standard builds contain no enabled managed endpoint. The explicit Connected Staging build gate is provisional; no hosted endpoint is exported or deployed. Do not enable it until all phases and a separate rollout approval.

## Verified locally

On the integration checkout with current develop UI changes, Debug and AndroidTest built, all 148 JVM tests and lint passed after extending the strict schema and documentation matrices from 41 to 44 tables. API 37 + real local Auth/Firestore/Functions ran seven tests with **7/7 passed (16.797 s)**: ordered durable Room edit survives reopen and actor switch; late ACK cannot settle newer edit; incomplete page rejected; missing blob does not erase metadata; Admin upload/publish/read and separate Staff cached read via the actual callable; denied Staff edit; canonical encoder regressions. The initial callable test harness failed JUnit method validation (non-void inferred from a synthetic cleanup Boolean); corrected test signature before the successful rerun. The fresh Staff test uses an independent staged Room fixture, not full PhoneSetupDownloader or UI navigation. No real Google consent/Drive, hosted resources, physical devices or production rollout.

## Foreground, WorkManager and fresh setup integration

`ShopSyncCoordinator` verifies the exact current membership and live generation, then runs managed photo work in bounded passes under a photo-specific lock shared by foreground and WorkManager. Catalog/stock publication remains separate; the durable pending flow wakes existing constrained WorkManager, and periodic recovery remains enabled. A verified explicit legacy probe may use the legacy path; unknown/blocked mode never allows legacy consent/upload. On a fresh install, standard PhoneSetupDownloader validates and activates the core business snapshot first; managed mode and independently verified photos are loaded afterward. The UI distinguishes pending metadata from an empty photo gallery.

Actual API 37 with isolated Auth/Firestore/Functions: **43/43 passed (48.221 s)** — full 34 existing PhoneSetupEmulatorTest cases, eight WorkManager cases (new managed upload without ViewModel retains stable transfer ID), and new Admin+Staff fresh setup with managed photo already published. Core stock 9, Admin buying cost ₹73 and staged private checkpoint 1 verified before activation; installation-local checkpoints are intentionally reset by portable activation, cost persists. Missing image does not prevent core Ready; retry restores exact SHA/size bytes and Staff buying cost remains hidden. First test mistakenly expected checkpoint 1 after activation; corrected to the existing local-only contract and reran. All 148 JVM tests, Debug, AndroidTest and lint pass. No actual Google consent/Drive, hosted project, physical device, merge or deployment.
