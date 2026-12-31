# Prevent automatic transfer of Firebase sign-in state

The application previously excluded only two exact preference filenames. The
pinned Firebase Auth SDK (24.0.1) has a dynamically named session store under
shared preferences, independent of the two app files. Android includes this
domain in default Auto Backup. A device transfer must not silently carry a
previous phone's authenticated session. Even a previously authenticated user
must reverify their own access and, separately, the primary checkout authority.

The new exclusion covers `sharedpref` at its root in every backup mode, which
also retains the existing exclusions for installation-local update and cached
membership preferences. Those are the only app-owned SharedPreferences usages
in the current source; shop settings and business records are in Room and the
explicit verified backup flow. SDK-owned preference files are installation-local.
This change does not sign anyone out, delete any on-device data, alter the
backend, or change BikePart's deliberate backup/export and restore behavior.

RED: one focused JVM regression failed on unchanged develop because the legacy
resource did not exclude the full shared-preference domain. The Android test
creates one synthetic account using the local Auth emulator and checks the
packaged rules against the actual new SDK preference filename; it never reads
credential values. [Android Auto Backup guidance](https://developer.android.com/identity/data/autobackup).
OEM transfer behavior is not yet verified.

GREEN: 167 JVM tests and 10 actual API37 Android tests (including a real
local Firebase Auth session, packaged path checks and deliberate local backup
regressions) passed; both APKs and lint passed. No hosted resource changed.
