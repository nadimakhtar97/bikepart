# Phase 4E.3B: durable fresh-phone snapshot

- [x] A fresh follower reads stable-ID pages instead of replaying sales and
  openings. Each page stores current absolute heads and snapshot progress in
  one Room transaction. A restart continues at the exact saved product ID.
- [x] Do not switch to incremental sync until the entire snapshot is applied;
  the final snapshot page establishes its fixed starting sequence. Later
  stock changes are recovered from the feed, not missed or double deducted.
- [x] Wrong scope/session, missing metadata, cursor gap and primary-device
  application are refused. Replays are safe; inconsistent empty snapshot
  after confirmed stock commits is rejected by the server.
- [x] Real local Firebase + fresh Room follower: interrupt after first page,
  change primary stock, reopen follower, finish snapshot and catch up to
  exact current stock. No receipt or additional stock write.
- [x] Room v1 and backup contract aligned; progress table is device-only.

This establishes the bounded fresh-follower protocol; actual 30k/50k benchmark,
history and runtime/UX remain pending. No hosted deployment.

Verified: 53 actual API37 tests with local Firebase and fresh follower, 159 JVM, 217 Functions, build/lint and Room v1 backup contract. Follower restarted after first page; primary stock changed from 2 to 1 while snapshot was unfinished; final snapshot plus feed matched quantity 1, without any follower sale.
