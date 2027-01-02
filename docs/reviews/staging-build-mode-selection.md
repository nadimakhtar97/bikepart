# Choose the right Staging APK

## What was confusing

The Connected Staging runbook described two shortcuts near the top and said
only Release included Firebase Messaging. Later in the same document, the
Approval Hub + IAM opt-in required a third property and included the Staging
messaging client. Someone testing approval could install the primary-only APK
and mistake the missing approval screen or push client for a server problem.

## What changed

The [runbook's build selection table](../sync/connected-staging.md#choose-the-staging-build-for-the-check)
shows which mode matches each test and points to the exact command for the
third opt-in. The explanation of messaging now agrees with the package rules.
It also explains why all Staging modes share the same installation slot and
why a signing mismatch must not be fixed by uninstalling Production.

For example, a two-phone Approval Hub test needs the three explicit Gradle
properties. An ordinary sign-in check does not. The existing Primary Connected
Staging shortcut alone enables checkout, not Approval Hub or IAM.

## Review and limits

Read the table and compare the three property checks, messaging dependencies,
and manifest selection in [app/build.gradle.kts](../../app/build.gradle.kts).
The [installer script](../../tools/install-connected-staging.ps1) and
[primary wrapper](../../tools/install-primary-connected-staging.ps1) keep their
existing behavior. Follow the signed-app instructions only on the authorized
Staging signing machine and sample-data devices. See the
[Approval Hub client gate](approval-iam-connected-staging-gate.md) for the
existing verification evidence. The Firebase project and signing setup,
notification enablement, and physical two-phone acceptance remain distinct.

This documentation change follows the Android [build identity guidance](https://developer.android.com/build/build-variants)
and Firebase's [separate environments guidance](https://firebase.google.com/docs/projects/multiprojects).
No build, installer, runtime, cloud configuration, hosted data or credentials
were changed. Only source/command inspection and documentation link checks are
needed here; no new APK or physical-device test is claimed.
