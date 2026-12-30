# A claimed inventory request is confirmed with the stock change

Submitting an arrival or physical count does not change inventory. The
selected primary first claims the authenticated original request. It may then
publish a signed movement only if it matches the exact requested product,
quantity, correction type/reason and any authorized cost. A physical count
also matches the balance the requester reviewed, so a sale made in the
meantime cannot accidentally be restored by a stale count.

One Firebase transaction verifies the selected device, authority epoch,
original requester and executor permissions, changes stock, records the
requester separately from the executor, advances the shared sequence and
marks the request confirmed. A lost reply reuses the same signed operation;
no second movement occurs. An origin phone recovers confirmation evidence,
not an old historical balance. Request IDs cannot be reused by a direct
stock movement, sale or catalog operation. Revocation or uncertain local
execution never releases a claim automatically.

Only the local test harness exposes these endpoints. Android durable
execution and UI routing still follow; no live deployment or merge.

Verified: the red test demonstrated that an unclaimed request ID could be
used by a direct primary movement. After the fix, 228 Functions unit tests,
real local callable publication and replay, and 104 local Firebase regression
and rules tests pass. No Android change in this server-only PR.
