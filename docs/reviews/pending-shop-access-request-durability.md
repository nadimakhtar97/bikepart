# Keep a pending shop access request safe across retry

When a new user requests shop access, the app may lose the network response
even if the server has accepted the request. Generating a new request ID on
every retry would make the user's status confusing.

Before submitting, retain exactly the generated request ID and normalized
reason in private, non-backup device storage for the current authenticated
pending applicant. If the answer is lost, reuse the same bytes. If the reason
changes or the file is unreadable, do not silently replace the pending intent.
Only a matching, verified server response retires it.

The existing remote-only pending account guard checks current UID, verified
email, pending/inactive membership, and the current access generation. The
local intent does not contain a shop ID, permission grant, device authority,
or other private shop data. It does not confer access. The server alone
derives the scope and can decide the request; ordinary membership verification
is still required after approval.

This slice prepares the model/client API before the approved UI is wired.
No new screen, stock operation, membership writer, Rules, IAM or hosted
deployment changes are included. It can be tested with synthetic offline
storage, response loss/mismatch, account switching and explicit retry.
