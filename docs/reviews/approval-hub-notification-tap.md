# Approval Hub: open the right request from a notification

Notifications are only opaque hints, never permission grants. The Activity
accepts exactly the notification type, event and binding IDs. Opening a request
requires the current authenticated account, verified workspace, locally bound
installation and nonexpired binding. It must fetch the current request from
the real server before navigation; stale scope, denied requests, wrong account,
and late responses cannot open details. A newer revision of the same request
may be shown; an older response cannot. No automatic approval or activation.

A consumed hint is not saved as pending and does not replace the original
Activity launch identity. This avoids reopening an old alert on recreation and
preserves the existing navigation lifecycle. Normal pending hints can survive
an Activity recreation and still wait for verified access. Existing legacy
member-alert route and predictive Back are unchanged.

Actual API37 local Firebase tests: strict Intent handling, binding/session
and stale response tests, and real Owner enroll/request, signed synthetic
notification binding, Admin approval, actual MainActivity new-intent dispatch,
verified request detail followed by separately authorized activation. All 3
Android tests and 169 JVM tests passed; both APKs and lint passed. Earlier
instrumentation attempts reached activation but failed ActivityScenario cleanup:
the first launched a second task and the next replaced the tracked Activity
intent. Final original-intent preservation and Android Instrumentation dispatch
passed without changing business assertions. No real FCM delivery or physical
notification shade tap; the next phase connects provider and current workspace
registration. No hosted changes or merge.
