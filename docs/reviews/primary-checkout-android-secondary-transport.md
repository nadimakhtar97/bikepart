# Phase 4C.1: signed Android secondary checkout request client

- [x] Match Node's separate request signing bytes with Android Keystore.
- [x] Typed immutable cart snapshot, canonical decimal/IDs and bounded fields;
  preserve original draft display label in request and signed receipt.
- [x] Authenticated submission/status/list/claim/cancel/reject transport with
  exact epoch, request ID and hash validation. Reject unexpected responses.
  Only request endpoint may return a bounded large verified receipt; no global
  unbounded HTTP reads. Status must verify receipt body hash and original
  cart/request fingerprint, never treat an unknown result as a sale.
- [x] Real local Android+Firebase two distinct keys and actors, submit/claim
  including same-UID isolation, cancellation race or lost submit response,
  verified receipt recovery; no runtime activation.

Next Phase 4C.2 persists outgoing and incoming request state before any network
or stock work. Phase 4D performs the claimed Room transaction and secondary
receipt/stock projection; do not wire incomplete transport into the app.

## Verified

159 JVM and 211 Functions tests passed, debug and instrumented APK built,
lint passed. 47/47 actual Android API37 tests with local Firebase. In the
transport integration a distinct Staff key submits, loses the response and
recovers the same request; a second key on the same owner UID cannot claim
or read another actor's request. The real selected key claims, cancellation
is fenced, and a synthetic signed receipt with the original draft display
label is returned through status and verified byte-for-byte. A changed
receipt fails closed. The server balance changes once from 5 to 3. This last
scenario deliberately exercises the transport and server contract, not the
future claimed Room transaction; local mediated checkout and durable state
are still required. No hosted data touched, merge or runtime activation.
