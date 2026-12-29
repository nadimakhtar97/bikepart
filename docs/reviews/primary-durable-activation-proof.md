# Durable primary activation proof

A primary device may hold unsynced sales. If its Room database is cleared, the
same Keystore identity and a fresh server snapshot are not sufficient to regain
authority. The server cannot know about the lost offline sales.

During activation, the app records the exact server challenge in its local
database before signing the activation request. The challenge pins the shop,
authority epoch, device, member, stock sequence and catalog audience/revisions.
A lost successful response can be recovered only by that same prepared local
workspace. The device-only evidence is excluded from portable backups. A fresh
or wiped workspace must instead follow the explicit recovery procedure.

During normal replacement, a journal entry authored by the Owner still needs
that Owner's identity to publish; signing in as an Admin does not impersonate
the original seller. The setup screen explains when to switch back.

The fail-first API 37 regression reproduced active-key rebinding in fresh Room,
stale catalog activation, and missing durable activation evidence. The matching
server regression reproduced an activation challenge without the catalog
revision. Verification uses synthetic identities and local Firebase only.
