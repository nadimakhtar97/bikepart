# Phase 4E.3A: efficient fresh-phone stock snapshot

Fresh secondary phones should not replay 50,000 opening movements to learn
the current quantities. They first receive a stock snapshot by product ID,
then continue normal incremental synchronization.

- [x] Verified active member receives at most 200 current stock heads per
  page. A first page captures an authority sequence T; each next page keeps T.
- [x] Query is ordered by product ID and uses a bounded cursor, not a full
  catalog scan. Stock heads can be newer than T and remain authoritative.
- [x] Products created after T that sort before an existing paging cursor are
  caught by the normal incremental feed after T. A pre-T stock head is not
  physically erased by product lifecycle.
- [x] Wrong scope/epoch, revoked member, invalid cursor or malformed stock head
  fails closed. No private sales or cost data in this snapshot.
- [x] Verify pinned Functions and real local Auth/Firestore callable paging.

Android durable snapshot progress and measured large-catalog acceptance are
next. No hosted deployment.

Verified: 216 pinned Functions tests and one real local callable suite with stable-ID pages and revoked-account denial. Synthetic late insertion before the page cursor is recovered by the incremental feed after the captured sequence. This is not yet a 50k performance measurement.
