# Secondary catalog lifecycle request

Authorized catalog editors can submit an immutable archive or delete intent; only an Admin can request restoration. Submission does not modify the catalog, balance or primary cursor. The selected checkout-authorized phone claims the exact product and operation, then signs the catalog-stock publication with the original request hash and actor. The original requester's permission is checked again in the publication transaction.

The server preserves stock quantities, requires zero stock for archive and atomically commits the accepted catalog transition, request confirmation, projection event and primary sequence. A duplicate must match the original signed catalog result. A direct catalog operation cannot steal a reserved request identity. The selected executor does not inherit the requester's direct permissions or impersonate their identity.

The backend contract is intentionally limited to archive/delete/restore. Android durable capture, execution and pending UI follow; rich new-product requests are separate. Runtime remains inactive.
