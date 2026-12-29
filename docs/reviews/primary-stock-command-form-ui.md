# Stock forms distinguish a primary change from a request

Receive stock and stock correction now use the strict router in the new
mode. Only the selected primary reports a real local commit. Secondary
stock requests stay on a clear sending/waiting/processing screen, with
cancel available only before claim. A confirmed request tells the user the
primary completed it while stock projection catches up; no false local
success or editable pending form. The request survives reopening the route
under the exact original actor and operation ID.

A physical count holds the balance that the user reviewed. If the displayed
stock changes, the form requires an explicit fresh review before submission.
The primary Room transaction independently checks the reviewed balance.
The old mode remains unchanged while the feature is gated. Secondary price
mediation and the full legacy-writer removal remain before activation.

Verified 66 actual API37 tests including both new UI cases and real
actor-scoped notice, 160 JVM and 229 Functions tests, debug/test APK build,
lint, exact Room v1 and packaged schema. No hosted activation or merge.
