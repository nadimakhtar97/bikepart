# Automatic live sync protocol (v2)

Current source: Room-first metadata sync plus strict primary checkout authority
([ADR 0012](../adr/0012-primary-checkout-authority.md)). The prior manual
allocation/independent stock writer is retired. Connected Staging and Production
activation require separate approval; source verification is not hosted deployment.

All screen/domain reads come from Room. Save each supported mutation and its
immutable outgoing intent together, then send after commit. Apply complete
verified incoming commits and cursor atomically. Never execute network calls
inside a Room transaction. Read the [plain guide](primary-checkout.md) for sales,
stock authority, offline behavior and replacement.

## 1. Dataset activation and paths

Retain the existing shop and dataset identity. Add a backend-managed document:

`shops/{shopId}/sync/live`

Fields: `schemaVersion: 2`, `datasetId`, `epoch` (stable generation UUID), `state` (`preparing`, `active`, `blocked`), `minimumClientProtocol: 2`.

Under `shops/{shopId}/liveGenerations/{epoch}` use:

| Collection | Purpose / writers |
| --- | --- |
| `requests/{operationId}` | Immutable Android intent body; client can create only for its authenticated actor and allowed operation |
| `results/{operationId}` | Backend acknowledgment: applied, superseded, rejected, waiting-dependency; original actor/Admin can read |
| `publicRecords/{recordKey}` | Console-editable permitted metadata records; backend mirrors accepted values here; not read by Android UI |
| `privateRecords/{recordKey}` | Console-editable buying-cost/photo manifest records; Admin-only read/normalization |
| `cartRecords/{cartId}` | Draft projection; never direct checkout authority |
| `publicHeads/{recordKey}` | Backend-only accepted payload, per-field edit stamps and deletion state |
| `privateHeads/{recordKey}` | Backend-only private accepted payload and stamps |
| `cartHeads/{cartId}` | Backend-only accepted cart aggregate and terminal completion/discard state |
| `publicCommits/{revision}` | Immutable bounded public change batches, with dependency manifest |
| `privateCommits/{revision}` | Immutable private change batches; no private data in public batches |
| `cartCommits/{revision}` | Immutable permitted cart batches; no customer text in public batches |
| `consoleErrors/{operationId}` | Admin-only safe rejection record keyed by the deterministic console operationId (source `eventId`, `recordKey`, stable code; no payload/customer text) |
| `head/{audience}` | Last committed monotonically increasing revision for public/private/carts; transactionally updated with the commit |

Financial records (`stockBalances`, `stockOperations`, `sales`) are backend-owned.
Only the signed primary checkout callable protocol may publish stock, lifecycle or
receipts. Clients cannot directly read/write those collections. Use bounded
permission-scoped stock/history projection endpoints instead.
[Console editing](console-editing.md) never permits arbitrary stock writes, creation,
archive/delete/restore of a stock-bearing product, or sale cancellation.

## 2. Envelope, types and atomicity

Use stable table/aggregate keys, not display names. For compound keys use the
SHA-256 of the canonical JSON tuple, following the v2 canonical-JSON digest rule
used by the wire key helper; do not concatenate unescaped IDs with a delimiter
and assume it is reversible.

A request has exactly these top-level fields:

```json
{
  "schemaVersion": 2,
  "datasetId": "00000000-0000-0000-0000-000000000001",
  "epoch": "00000000-0000-0000-0000-000000000002",
  "operationId": "00000000-0000-0000-0000-000000000003",
  "actorUid": "synthetic-admin",
  "deviceId": "synthetic-device",
  "kind": "edit",
  "editedAtMillis": "1796495400000",
  "counter": "0",
  "changes": [
    {
      "audience": "public",
      "recordKey": "products-00000000-0000-0000-0000-000000000004",
      "fields": {"title": "Rear brake pad", "description": "Workshop replacement"},
      "dependencies": ["categories-00000000-0000-0000-0000-000000000005"]
    }
  ]
}
```

`kind` is `create`, `edit`, `delete`, `restore`, or an explicitly named immutable-history command. Do not overload a null payload to mean several operations. Missing fields in a patch mean “unchanged”; an explicit JSON null means “clear a nullable field.” Unknown fields, wrong types, invalid UUIDs, invalid signed-64-bit quantities/money, or mismatched ownership/dataset are rejected.

Encode signed-64-bit business numbers as canonical decimal strings in new backend payloads and parse with Kotlin `toLongOrNull` / Node `BigInt`; never coerce arbitrary money/stock to JavaScript `Number`. Firestore revision counters are separate checked integers. Reject a transaction that cannot fit its validated byte/document budget; do not silently truncate attributes, photo lists, cart lines or checkout size.

An operation can affect several dependent records. Build/stage immutable chunks first if necessary; publish a commit manifest only when every declared chunk exists and validates. Readers apply the complete manifest in one Room transaction and then advance its local cursor. A write to a manifest/head must never precede the data it announces. Use a conservative target of 400 KiB per chunk and 100 small writes per backend transaction; measure rules lookup limits separately. Signed primary commands have their own bounded envelope and transaction budget.

## 3. LWW contract and clock limitations

- Use field-level LWW for independent scalar fields. Treat coherent structures as a unit: product category plus its category-dependent attributes; ordered photos; a cart's complete line set/quotes. Fitment/location sets each use one stamp. Do not merge individual photo positions or unrelated halves of a category change.
- Version tuple: `(editedAtMillis, counter, actorId, operationId)` in lexicographic order. Milliseconds/counter compare numerically; identifiers compare lexically. Same tuple plus different payload is operation-ID reuse and is rejected, not randomly resolved.
- Store the stamp at the **local edit commit**, once. Reconnect, retry, worker restart and server acknowledgment must not replace it with “now.”
- Persist last-issued clock state. Advance counter when the observed wall clock is equal/backward; use the last observed server-time offset for new online edits, never rewrite existing intent stamps. Reject/quarantine timestamps more than five minutes in the future relative to server receipt instead of letting a broken clock permanently win.
- Console edits use their Firestore event occurrence timestamp, not function execution time; on creates/updates retain Firestore update-time precision for deterministic event identity. Console deletions must use the event's occurrence time and durable event ID, not the old document's prior edit time. Test delayed delivery explicitly.
- This gives deterministic **recorded-edit-time** LWW. Absolute real-world order cannot be proven for two disconnected devices with bad clocks. Document that limit; do not promise impossible clock accuracy. A clock-error status must retain local work rather than discarding it.
- A newer local field remains visible over an older incoming field. A newer accepted remote field replaces an older local field even when some unrelated intent remains pending. “There is any pending product edit” is not grounds to suppress every incoming product field.
- An authorized signed lifecycle delete sets the deletion field with its own stamp. Ordinary edits never implicitly clear that field. Only an explicit, authorized newer `restore` can un-delete an identity. Do not resurrect deleted products when an old offline edit or an old backup reconnects.
- Equal titles are not identity collisions. Keep distinct stable product IDs; do not auto-deduplicate by title/SKU similarity. Structural uniqueness violations (for example normalized lookup names) are validation errors, not LWW merge conflicts.

## 4. Backend state transitions and console CRUD

The server validates immutable requests, current actor/membership, generation,
dependencies and exact accepted payload. A supported metadata graph may add
lookup/attribute records while editing an existing product; it may not create or
revive the product. Missing dependencies wait; rejected or superseded outcomes are
not rewritten as fresh intents. Complete accepted heads, manifests, result and
revision commit together. Mirror tokens/digests prevent a bridge echo. Product
opening, archive, deletion and restore occur in the signed primary transaction;
console attempts are rejected, and an accepted projection may be repaired.

## 5. Table coverage and Room

The [complete table matrix](table-coverage.md) is checked against the exported
Room schema v1 and actual entities. Keep schema version 1 while unreleased;
do not carry obsolete migrations. The primary ledger, authority evidence,
request journals, local activation proof and cursor data are local-only.
Business projections are separate from portable backup authority: backups
cannot clone the active installation or grant.

## 6. Financial requests and history

Use the signed service in `functions/src/primary-checkout-authority.mjs` and
the Android `PrimaryCheckoutClient` and primary Room ledger. Authority depends on
the verified device key, original actor, shop, dataset, live generation, authority
epoch and ordered operation sequence. An already published operation is immutable;
exact retry returns the same result. Conflicting ID or signature is rejected.
The primary commits sale, receipt, stock and journal in one transaction.
Secondary checkout/stock requests are automatically claimed by the primary.
Pending/unknown is not a receipt. The follower applies bounded verified stock
pages and history without re-deducting an already confirmed sale.

The [receipt boundary](receipt-boundary.md), [product lifecycle](product-lifecycle.md)
and [primary checkout guide](primary-checkout.md) specify the financial invariants.

## 7. Verification and rollout

Real emulator and Android tests must cover authorization, duplicate/reordered
delivery, missing dependencies, immutable receipts, stock races, physical count,
lost-response recovery, replacement, revocation and 50,000-product resumable
setup. The [rollout guide](live-rollout.md) records explicit Staging safety gates.
Foreground networking is near-real-time; background is opportunistic and subject
to Android Doze, network and force-stop.
