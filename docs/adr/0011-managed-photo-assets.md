# Managed photo assets independent of storage provider

- Status: accepted design; staged implementation, separately gated activation.
- Scope: supersedes ADR 0009 decision 4 only when a compatible managed-photo generation is explicitly activated. Before transition, existing device-owned private photo sync remains unchanged.

A product retains ordered content references (SHA-256 and byte count), not provider location. Authorized backend owns a versioned registry of independently verified immutable blobs, with provider/account/folder/object binding. Staff receive only permitted product photo refs/bytes through a distinct audience, never private costs or Drive credentials. Admin authorizes storage accounts explicitly; no public shares. Copy and verify before CAS location change; retain old copies pending pins and separately approved retention. Portable complete backups verify their own blobs independent of live location.

See [managed photo hub](../sync/managed-photos/README.md) for rationale, flows, permissions, rollout, verification and remaining issues. This decision is not authorization to change hosted data/configuration.
