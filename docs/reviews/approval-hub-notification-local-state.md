# Approval Hub: keep push hints tied to the current phone account

A push carries only the type, opaque event ID and notification binding ID.
The strict client parser rejects missing fields, unexpected fields and invalid
IDs or revisions. The phone retains just the verified actor/scope/installation,
token hash, binding ID and expiry, plus the last 256 accepted event IDs, in
an atomic no-backup file. A token/account/scope change invalidates the former
binding locally before re-registration. The same current registration is
reused until renewal is needed; late responses are discarded if the current
verified session changed. The raw token is not written to this file.

A duplicate event is ignored after process restart, but a tap on a previously
shown notification may still be handled if its binding is current. This
metadata is not proof of permission. The next route must fetch authorized
current detail from the server before displaying any sensitive content.

Verification: two focused parser JVM tests and all 169 JVM tests passed;
2 actual API37 Android tests exercised atomic registration state, token/account
rotation, wrong actor/device, expiration, duplicate suppression on reopening,
and a late binding response. Both APKs assembled and lint passed. Tests use synthetic binding
responses, not actual FCM. The signed Android/local Firebase binding wire
protocol was independently tested in #437; this change does not alter it.

Next: connect the registration lifecycle to verified workspace/auth and FCM
token callbacks, generic OS notification handling, verified tap routing and
in-app refresh. No hosted messaging, activation, merge or real accounts.
