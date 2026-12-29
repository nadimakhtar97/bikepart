# How BikePart sync works

The [primary checkout guide](primary-checkout.md) explains the current design in
simple terms. Room is the only database the screens read. Firebase carries
validated changes between phones; it is not a second local database.

**Descriptive edits:** a permitted edit to a product name, category, attribute,
fitment or location saves its immutable operation ID and edit stamp in Room.
A Cloud Function checks access, dependencies and edit order. The accepted
numbered commit travels to other phones, which apply it and the cursor in one
Room transaction. Independent fields can merge, but clocks are not proof of
real-world order. Pending work remains visible; retry does not restamp it.

**Stock and cash:** there is one designated primary phone. It holds full verified
stock and is the sole stock writer. It can sell while actually offline. Other
authorized phones can send an online request to it; they wait for the verified
receipt. No secondary offline checkout or independent stock correction.
The old manual allocation system and direct checkout path are retired.

**Private data:** account permission controls private cost, customer contact
and receipt history. The managed photo system is independent; images travel
through authorized managed provider access, not public catalog commits.

**Fresh setup and recovery:** a verified complete, bounded and resumable copy
opens only after identity and evidence checks. The primary authority must be
enrolled and activated separately. A backup copy never grants checkout authority.
See [fresh phone setup](fresh-phone-setup.md) and [replacement](primary-checkout.md#phone-replacement-and-loss).

**Glossary:** dataset = shop's record identity; live epoch = current catalog
generation; authority epoch = active primary device generation; operation ID =
stable retry identity; sequence = primary stock journal order; cursor = last
verified applied page. These are distinct.

Read [wire contract](live-protocol.md), [table coverage](table-coverage.md) and
[rollout](live-rollout.md). Hosted Staging/Production is not activated by this guide.
