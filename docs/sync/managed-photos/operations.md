# Storage operations (planned)

[Start here](README.md). These are intended workflows, **not present UI or tested real Drive behavior**.

1. Admin opens storage settings, selects Connect primary account. Explicit Google consent for drive.file, server verifies account/environment and creates a private bound folder. Second phone/Staff just sign into BikePart; no Drive credentials.
2. Additional account: explicit separate consent, configured priority and purpose. Do not create accounts automatically. Capacity summary is advisory until provider-specific checks; reserve headroom for pending writes. All full means photo edits remain pending with "Storage full — connect or free capacity", no false success. Text, stock and sales continue under existing contracts.
3. Revoked: show Reconnect required, reconnect to the intended subject. Wrong account/cancel stays blocked, never rebind silently. No automatic prompt.
4. Move: choose approved destination, preview exact asset count/bytes, schedule bounded job. Source remains until destination reread matches SHA/size and registry revision CAS succeeds. Pause/resume safely; report partial, conflict and verified counts without raw IDs. Old copies remain; no automatic deletion.
5. Reconcile: Admin selects specifically authorized relocated file(s) for missing refs. Exact content and account/folder proof required; wrong bytes or unknown grants fail closed. Never scan entire Drive or match names. A manual move outside app may remain unavailable until explicit grant.
6. A failed photo fetch shows pending/error, not deleted product. Recover from verified cache or complete backup if provider copy missing.

## Prerequisites and costs

Separate explicit activation approval. Isolated Staging Firebase project and OAuth client, verified redirect/PKCE/state flow, Drive API enabled, valid server refresh token with drive.file, Secret Manager access only to relevant Functions identity, private account/folder proof, billing review. Do not paste keys into chat or commit them. Confirm actual available quota and OAuth verification requirements; no entitlement assumed. [Drive scopes](https://developers.google.com/workspace/drive/api/guides/api-specific-auth), [Drive quota](https://developers.google.com/workspace/drive/api/guides/quotas), [about.get](https://developers.google.com/workspace/drive/api/reference/rest/v3/about/get), [Functions secrets](https://firebase.google.com/docs/functions/config-env). Verify current prices/limits before hosted rollout. Costs can include Functions compute/egress, Firestore reads/writes, secrets, Drive account capacity, backup duplicates. 10,000 x 500 KB = 5 GB maximum image bytes before dedup, backups or overhead. No provider provisioning, purchases or deployments performed.
