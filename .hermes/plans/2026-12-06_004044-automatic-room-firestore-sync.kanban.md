# Automatic live-sync Kanban index

Board: **BikePart — Automatic Live Sync** (`bikepart-live-sync`).

The board is the source of truth for ongoing task state. The original plan remains the contract: [automatic Room/Firestore sync](2026-12-06_004044-automatic-room-firestore-sync.md).

All 89 source checklist rows are imported. Previously reported completion is provisional: 47 cards are for acceptance review, not automatically Done. Remaining/partial work stays in the backlog; production activation requires separate explicit authorization.

Import does not authorize autonomous execution, commits, deployment, billing changes or production-data operations. Cards were initially unassigned; later board assignments are preserved. Serialize builds, test devices and edits against the shared uncommitted checkout. Verify the workspace before dispatch.

User-confirmed follow-up: keep whole-group LWW for historical attribute values, including explicit truncation/clearing; stock movements and completed receipts remain immutable.

Next proposed implementation slice: **E3** (makes/models/locations and complete fitment/location sets), after prerequisite review.

```sh
hermes kanban --board bikepart-live-sync list
hermes kanban --board bikepart-live-sync show <task-id>
```

## Task mapping

| Plan ID | Kanban ID | Task | Imported classification |
| --- | --- | --- | --- |
| A1 | `t_84f2827a` | Verify local prerequisites | Acceptance review (provisional) |
| A2 | `t_5fccf789` | Record approved live-sync ADR | Acceptance review (provisional) |
| A3 | `t_6fb5b5e8` | Document protocol and table policy | Acceptance review (provisional) |
| A4 | `t_cf42e98c` | Implement Kotlin edit-stamp ordering | Acceptance review (provisional) |
| A5 | `t_8e9e3740` | Set up Node Functions package | Acceptance review (provisional) |
| A6 | `t_462364bd` | Implement Node LWW contracts | Acceptance review (provisional) |
| A7 | `t_37748656` | Capture intent before first publication | Acceptance review (provisional) |
| B1 | `t_33a11a7a` | Add additive live-sync Room migration | Acceptance review (provisional) |
| B2 | `t_2eb7bf02` | Add product deletion flag | Acceptance review (provisional) |
| B3 | `t_f5f6da49` | Preserve cart and sale origin identity | Acceptance review (provisional) |
| B4 | `t_2d4c5808` | Commit product and intent atomically | Acceptance review (provisional) |
| B5 | `t_52ad1c30` | Persist edit clock and retry identity | Acceptance review (provisional) |
| B6 | `t_18e1afd6` | Preserve distinct queued edit bodies | Acceptance review (provisional) |
| B7 | `t_73e00e52` | Preserve portable version evidence safely | Acceptance review (provisional) |
| B8 | `t_f7bcbc9a` | Verify supported upgrades and restores | Acceptance review (provisional) |
| C1 | `t_f0aeca54` | Validate envelopes and typed payloads | Acceptance review (provisional) |
| C2 | `t_ebbb712a` | Enforce request actor and audience security | Acceptance review (provisional) |
| C3 | `t_832719c7` | Deduplicate backend request processing | Acceptance review (provisional) |
| C4 | `t_fa114110` | Publish product and opening stock atomically | Acceptance review (provisional) |
| C5 | `t_110a00a7` | Merge scalar and coherent-group LWW edits | Acceptance review (provisional) |
| C6 | `t_a8a0c47f` | Supersede older offline edits safely | Acceptance review (provisional) |
| C7 | `t_156c12e8` | Normalize console create and update events | Acceptance review (provisional) |
| C8 | `t_c7d39161` | Retain console hard-delete tombstones | Acceptance review (provisional) |
| C9 | `t_cf03f15b` | Prevent mirror loops and hidden edits | Acceptance review (provisional) |
| C10 | `t_e29d8a07` | Handle reordered console events and mirrors | Acceptance review (provisional) |
| C11 | `t_2d9a3335` | Resume requests after missing dependencies | Acceptance review (provisional) |
| C12 | `t_4df63608` | Recheck membership before backend commit | Acceptance review (provisional) |
| C13 | `t_69f21fc3` | Isolate public and private streams | Acceptance review (provisional) |
| C14 | `t_05521342` | Enforce complete bounded commit manifests | Remaining / partial |
| C15 | `t_15e238ff` | Load and test real exported triggers | Acceptance review (provisional) |
| D1 | `t_ccce25d7` | Receive public commits into Room | Acceptance review (provisional) |
| D2 | `t_9ccf25f2` | Apply remote records without echo intents | Acceptance review (provisional) |
| D3 | `t_be594912` | Apply dependent records atomically | Acceptance review (provisional) |
| D4 | `t_1de65f5d` | Preserve newer pending fields independently | Acceptance review (provisional) |
| D5 | `t_17245743` | Match acknowledgments to exact operations | Acceptance review (provisional) |
| D6 | `t_7a71c9fe` | Deduplicate and order inbound commits | Acceptance review (provisional) |
| D7 | `t_ebe7a494` | Verify open screens react through Room | Remaining / partial |
| D8 | `t_97052cff` | Cancel stale session and restore callbacks | Remaining / partial |
| D9 | `t_19116514` | Reconnect listeners automatically | Remaining / partial |
| D10 | `t_a3a0369a` | Decouple v2 stock from legacy publication | Remaining / partial |
| E1 | `t_5e19c9ae` | Synchronize categories and lifecycle | Acceptance review (provisional) |
| E2 | `t_2ea8ee4d` | Synchronize attributes options and values | Acceptance review (provisional) |
| E3 | `t_f22321e4` | Synchronize makes models locations and sets | Remaining / partial |
| E4 | `t_86793b0b` | Synchronize product templates | Remaining / partial |
| E5 | `t_97f0c848` | Synchronize barcode assignments and history | Remaining / partial |
| E6 | `t_4cb0af94` | Synchronize selling prices and cart repricing | Remaining / partial |
| E7 | `t_03088c59` | Synchronize private buying costs securely | Remaining / partial |
| E8 | `t_4f90bc16` | Enforce exhaustive Room table policy | Acceptance review (provisional) |
| F1 | `t_4a94bcc8` | Delete products without losing references | Acceptance review (provisional) |
| F2 | `t_fd4869e1` | Apply durable offline console deletions | Acceptance review (provisional) |
| F3 | `t_2f527857` | Prevent resurrection and authorize restore | Acceptance review (provisional) |
| F4 | `t_8cea157f` | Remove deleted cart lines and block sale | Acceptance review (provisional) |
| F5 | `t_cde9167a` | Preserve retired lookup references | Remaining / partial |
| F6 | `t_6af3667e` | Reject editable financial history injection | Acceptance review (provisional) |
| F7 | `t_35bf177e` | Synchronize immutable movement and sale history | Remaining / partial |
| F8 | `t_6fabd863` | Verify transactional stock and checkout regressions | Remaining / partial |
| F9 | `t_019fdfae` | Exclude deleted products from active entry points | Acceptance review (provisional) |
| G1 | `t_7032b5d6` | Synchronize complete cart draft aggregates | Remaining / partial |
| G2 | `t_efd3624d` | Distinguish equal cart numbers by origin | Remaining / partial |
| G3 | `t_29e8d845` | Merge cart headers and line groups safely | Remaining / partial |
| G4 | `t_fec87bb8` | Preserve typing across remote draft changes | Remaining / partial |
| G5 | `t_096258d9` | Avoid echo intents from derived cart changes | Remaining / partial |
| G6 | `t_952a70f5` | Enforce origin-only cart checkout | Remaining / partial |
| G7 | `t_ac503267` | Commit shared cart terminal sale state | Remaining / partial |
| G8 | `t_72b5ff7e` | Preserve offline origin and allocation authority | Remaining / partial |
| H1 | `t_ea1fd595` | Request photo consent during account setup | Remaining / partial |
| H2 | `t_b0bafebd` | Preserve metadata and photos after denial | Remaining / partial |
| H3 | `t_2963fd11` | Reject stale photo authorization results | Remaining / partial |
| H4 | `t_6b467bd5` | Resume private Drive setup automatically | Remaining / partial |
| H5 | `t_76d2e387` | Order photo manifests without duplicate uploads | Remaining / partial |
| H6 | `t_c0dc26a0` | Validate blobs and retain previous images | Remaining / partial |
| H7 | `t_63920d98` | Respect cross-account private Drive limits | Remaining / partial |
| I1 | `t_b76d8c04` | Recover commit-before-enqueue interruptions | Remaining / partial |
| I2 | `t_241803bf` | Serialize foreground and worker drains | Acceptance review (provisional) |
| I3 | `t_1d600080` | Recover late commits and KEEP races | Acceptance review (provisional) |
| I4 | `t_2b12881b` | Isolate current Room storage generations | Remaining / partial |
| I5 | `t_f524d653` | Pause revoked writes without data loss | Remaining / partial |
| I6 | `t_1b3ee974` | Add automatic sync status and recovery UI | Remaining / partial |
| I7 | `t_b1707aab` | Remove retired manual sync controls | Remaining / partial |
| I8 | `t_22e5de55` | Redirect saved legacy catalog routes safely | Remaining / partial |
| I9 | `t_4fc907c1` | Verify status accessibility and themes | Remaining / partial |
| J1 | `t_1e0ab158` | Inventory migration sources without writes | Remaining / partial |
| J2 | `t_8c2b43e7` | Block incompatible dataset binding | Remaining / partial |
| J3 | `t_d26407c8` | Seed migration without replaying stock or sales | Remaining / partial |
| J4 | `t_25a1ce2f` | Convert legacy intents exactly once | Remaining / partial |
| J5 | `t_2d7c1bec` | Activate only after complete validated seed | Remaining / partial |
| J6 | `t_325c9939` | Document supported console editing and recovery | Remaining / partial |
| J7 | `t_f8140a3b` | Document safe rollback boundaries | Acceptance review (provisional) |
| J8 | `t_c980a8cd` | Deploy and activate only after explicit approval | Production authorization gate |
