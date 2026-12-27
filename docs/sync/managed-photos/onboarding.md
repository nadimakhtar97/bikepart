# Connect a managed product photo account

[Start here](README.md). The intended workflow is one explicit Admin consent per authorized Google storage account, not a Google Drive login on each receiving phone. This feature is **inactive** until a reviewed Staging deployment and generation activation. Do not enable the opt-in build before backup, capacity and security acceptance.

1. On the verified Admin phone, open **More → Google account → Product photo storage** after the shop is Ready and managed mode verified.
2. Tap **Connect primary account**. The server issues a five-minute one-use attempt for the exact Admin and current dataset/epoch. Google system authorization requests only `openid` and `drive.file` plus offline server access. Choose the intended legitimate Google account. Nothing opens automatically.
3. The phone sends the one-use server authorization code to the fixed environment-bound callable. It does **not** send/persist the account email, Drive access token, refresh token or any locator.
4. The server exchanges the code, checks the actual Google subject and exact granted scopes, reserves and verifies a private application-owned folder, and stores refresh credentials in an explicitly scoped Secret Manager version. The first verified account is primary; additional explicitly connected accounts are approved secondary accounts in a bounded ordered list (maximum five). The phone receives only opaque handles and primary/secondary labels.
5. Admin and Staff just sign in to BikePart on another phone. Their product photos use the verified managed service, not Google Drive credentials. Admin can publish; Staff can fetch only authorized current product refs. Private financial data stays under existing Admin-only authority.
6. If authorization is revoked, tap **Reconnect this account** and choose the same Google account. Wrong account, revocation, cancel or changed shop/member fail closed; no repeated automatic prompts. An inactive or unverified account cannot be treated as usable storage.

```mermaid
sequenceDiagram
 participant A as Admin phone
 participant F as Authorized Functions
 participant G as Google system consent
 participant V as Private storage account
 A->>F: Begin one-use attempt
 F-->>A: Attempt and fixed web client ID
 A->>G: Explicit offline-access consent
 G-->>A: One-use server code
 A->>F: Finish attempt, code
 F->>V: Verify subject, scope, private folder
 F-->>A: Connected account handle only
```

## Before real Staging rollout

- A separate Staging OAuth web client compatible with Android Identity AuthorizationClient and exact redirect configuration; Drive API enabled. No Firebase sign-in identity or production OAuth credential reused without explicit review. Validate real token exchange/granted scopes; some Google grants require re-consent or consent screen review.
- Server credential access scoped to the Staging project and deterministic managed-photo secret namespace; never paste secrets into source/chat. Workload IAM, OAuth secret and cloud deployment require separate approval. No arbitrary client-supplied endpoint/secret name or provider ID.
- Exact active managed generation marker and absent legacy photo heads/pending manifests. Initial Staging test data is disposable by the owner's decision, but no reset, migration, or hosted activation was performed by these PRs.
- Keep legacy backup unavailable in managed mode until complete portable recovery is implemented and verified. A cache-only export must not be called a complete restore point.
- Actual Google system consent, server refresh, Drive folder ownership/permissions, second phone and disconnected retries remain real-world acceptance tests; synthetic tests are not evidence of hosted consent.

## Verified implementation (synthetic)

Debug, AndroidTest, default offline Staging, 148 JVM tests and lint passed on the current-develop integration checkout. Actual API 37 Android consent orchestration and Room/legacy backup guard **4/4 passed (1.964 s)**: explicit begin and finish once, code only, cancel/session change never sends finish, managed mode cannot export a misleading legacy cache. No actual Google authorization dialog invoked. Server pure enrollment/service **6/6**; real local Auth/Firestore authority suite **14/14** plus the next cutover guard test **1/1** (15 total), including Admin primary/secondary list, wrong-role denial and single-use enrollment/reconnect identity. The account and folder interaction is a mocked provider; no hosted credentials, real Drive, deployment, merge or reset.
