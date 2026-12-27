# Phase 2B: managed photo heads, commits and authorized reads

[Start here](README.md). Internal backend only, not a callable endpoint or client feature.

Managed photo publication is distinct from uploading a blob. A permitted Admin supplies a complete ordered list (max20 unique hash/size pairs), stable operation ID and recorded edit stamp. Transaction checks current membership, dataset/epoch, accepted product, verified asset registry for every referenced blob. Use the existing recorded-edit-time LWW comparison (millis, counter, actor, operation ID), not upload or ACK time. Applied operation atomically updates current product head, immutable commit, global managed photo cursor and terminal operation result. Duplicate same request returns original result; changed digest rejects. Superseded edit advances no cursor. Explicit empty list accepted, missing head not silently converted to empty. No private cost/receipt/contact/stock writes.

Read: active catalog role only. Head response is productId, operationId, revision, ordered hash/size; no registry/account/locator data. Blob read requires current accepted reference on current nondeleted product, current account and exact byte/hash proof; membership and current reference/location rechecked after I/O. No ability to ask for an arbitrary hash or Drive ID. Revoked member, removed ref or changed registry revision fails closed. Move read pins not part of this phase.

Incremental pages: request afterRevision (0 initially), limit 1–50. Server verifies each exact contiguous commit document through throughRevision, reports current targetRevision. It returns only each changed product's **current** head (can have newer revision) rather than outdated photo lists; deleted products return null head. Android will apply head monotonically in Room, advance checkpoint only through proven contiguous revisions, and continue until target reached. Missing/invalid commit, current head or product proof fails rather than returning an empty successful page. Core setup independent of blob availability remains Android phase.

Managed-marker legacy fence: processRequest rejects new legacy productPhotos changes while server-owned managedPhotoProtocol/current active, or once managedPhotoCursor exists even if marker disappears. Existing terminal legacy operation ACK stays immutable. No marker/cursor on legacy generation means unchanged behavior; private costs and catalog unaffected. Never switch back to legacy merely by deleting marker. There is no activation function in this PR. Actual cutover still requires compatible client gate and separately reviewed rollout.

## Verification

Pure memory transaction/Firebase Auth stub cases: 5/5 pass (managed head, replay, current authorized read, page continuity and legacy fencing). Actual local Auth/Firestore/Functions emulator verification pending host availability; no hosted or Android tests. Do not treat memory-store pass as Firestore transaction/rules proof.
