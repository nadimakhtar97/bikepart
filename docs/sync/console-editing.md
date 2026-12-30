# Allowed console metadata editing

This is a source contract, not permission to edit a hosted shop. Use only
synthetic local fixtures unless the exact action is separately authorized.

Within the active dataset and generation, `publicRecords` represents accepted
public metadata and `privateRecords` authorized private buying cost. Support
validated categories, typed attributes/options, makes, models, locations and
descriptive fields of **existing** products. The bridge turns an editable record
into a validated request, preserving actual event time and mirror digest. An
accepted result creates a bounded complete commit. The UI reads Room only.

- Stable typed UUID keys, not display names. Existing product SKU is immutable.
- Canonical signed-64-bit decimal strings for business values; no floating point.
  Fitment/location arrays are sorted unique complete sets. Attribute ownership,
  dependency graphs and normalized lookup uniqueness are validated.
- Omitted fields in requests stay unchanged; JSON null clears only nullable fields.
  Console removals of required fields are invalid. Unknown fields reject.
- No direct product create, archive, hard-delete or restore. These are
  primary-authorized commands; a forbidden hard-delete of an accepted projection
  is rejected and the projection is repaired. Do not edit stock, receipt,
  cash, actor, permissions, authority, raw accepted heads/commits, or queue.
- IAM administrators bypass client Security Rules. Raw internal corruption
  is not an authorized edit API and cannot be promised automatically reversible.
  Use the app's authorized receiving, correction, lifecycle and checkout flow.

See [live protocol](live-protocol.md) and [primary checkout](primary-checkout.md).
