# A secondary inventory request survives a restart

Before sending an arrival or count, Room captures the exact request ID,
actor, phone key, shop scope and payload. This never changes stock or history
on the secondary. The local state becomes submit-pending before the network
call, so a lost reply or restart can resend the same original request rather
than create another arrival. A count also checks that the local reviewed
balance is still the one shown to the worker.

Only the original authorized account and installation can submit, cancel or
recover an intent. Unsent work can be cancelled locally; server-pending work
may cancel only before the primary claims it. Late old replies cannot
regress a terminal result. Confirmation is stored as evidence and never
applies a historical balance to the secondary. The current stock feed owns
quantities. This new Room table is explicitly installation-local and excluded
from portable backups; the clean pre-release schema remains version 1.

The next phase persists incoming claims and commits the actual movement
and signed primary journal atomically. No hosted activation or merge.

Verified 64 real API37 Android tests, including lost submit response, reopen
same Room, exact retry, wrong-actor denial, and no local stock change even
after confirmed server movement. 160 JVM, 229 Functions, build/lint and
packaged Room v1 schema/portable contract pass (52 tables, 29 local-only).
