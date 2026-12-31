# Shop Access applicant UI (Phase 5, local candidate)

This draft introduces the approved applicant request and minimal status
screens at the existing pending-member gate in the **guarded local Debug
Approval Hub** only. The feature-off path is unchanged. An applicant sees
their verified account name, optional bounded reason, and Send request;
they do not choose a shop, a role, a permission, a primary phone or an
approver. No phone/device code or private workspace data is shown.

A submitted request is displayed only after a response confirms the exact
intent or an authenticated own status matches its request and reason.
Unconfirmed transport outcomes retain the same request ID and original
reason in private no-backup storage. Retry uses those bytes, and status
refresh can match the exact request without a second create. The screen
is dropped when the verified account or pending grant changes. Cancel uses
the exact displayed revision. Approved (including execution pending or
blocked) must not enable the workspace. Completed approval only permits
refreshing normal verified membership; sign-out remains reachable.

This is an intermediate stacked draft, not an accepted complete workflow:
the active Admin inbox still requires typed mixed-record rendering and
review controls. Cross-device pending conflict handling must allow an
authoritative different request to be reviewed/cancelled without clearing
the local uncertain intent. Those changes, real synthetic two-account UI
acceptance, responsive/dark screenshots and notification parity remain
follow-ups before this stack is ready to merge.

## Verification

Test-first compile on the isolated source branch failed specifically on
the new missing applicant presentation symbols. After implementation the
main and test APKs built, Android lint passed, and 169 JVM tests passed with zero failures or
skips. The two new applicant presentation tests passed on an actual
synthetic API37 Android AVD: retry sends the original reason and an
approved-but-not-verified applicant cannot request again or activate a
primary phone. This is presentation evidence, not end-to-end backend UI
acceptance. No hosted deployment, activation or production data change.

Diagnostic workflow boundaries use `step=shop_access_request_status`,
`step=shop_access_request` and `step=shop_access_cancel` with bounded
`outcome` and `reason` values only, no identity or request fields.
