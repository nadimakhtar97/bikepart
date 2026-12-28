# Readable Google account settings

User goal: improve the plain-text identity, access status, member management and sign-out page in More → Google account. Use a local initials avatar with full selectable/wrapping identity; separate sign-in from shop access. Present explicit verified, checking, offline, missing, failed and pending status without implying a cached role is currently server-verified. Keep manual loading of members, role gates and permissions/actions unchanged, but provide a coherent members card with progress, empty/error and list states. Keep sign-out separate and visually secondary/destructive, with identical callback and credential clearing; no new account or data action.

Approach: reuse current Material3 group, feedback and list components, not a new custom UI system or remote profile image. No auth/backend/network or schema change. Test the actual authenticated route using local synthetic Firebase, state/accessibility and long identity rendering at narrow size/200%, and permission change. Check screenshots, build, JVM and lint; no external account or hosted sync actions.

## Actual synthetic screenshots

The first pair is the real More → Google account MainActivity route authenticated with a unique `example.invalid` fixture in the local Auth emulator. The remaining screenshots render the same production cards and route spacing using synthetic long identity text at normal and large font sizes, without loading private member records. These are not mockups.

| Signed in / verified Admin | Member list manually loaded |
| --- | --- |
| ![Actual account screen](actual-admin.png) | ![Actual member list](actual-member-list.png) |

| Long identity, light | Long identity, dark |
| --- | --- |
| ![Long identity light](verified-Light-1.png) | ![Long identity dark](verified-Dark-1.png) |

| 320dp / 200% font, verified | 320dp / 200% font, offline |
| --- | --- |
| ![Narrow large type](verified-Light-2.png) | ![Offline cached access](offline-Dark-2.png) |

## Verification

- RED against unchanged develop: the actual More → Google account route displayed the signed-in sample account but lacked the separate Shop access section.
- GREEN: **6/6 API37 Android tests**. Actual local Auth + Firestore Admin route: sign-in and verified grant are distinct; manually loading a denied list presents a visible error, retry after the fixture's Admin grant presents empty state, then exactly one newly seeded Staff member is loaded, Edit products permission can be saved and is confirmed by a server read, changing the view's membership to Staff removes the list/edit/save controls. Actual Staff route: own identity and verified role visible, server member-list read denied, refresh and sign out preserve behavior; auth sign-out verified. The test deletes only its uniquely named synthetic members using an explicitly loopback demo fixture.
- Four light/dark, 100%/200% tests use the real page layout, verify long email text via Compose TextLayoutResult (no overflow or ellipsis), all access states (verified, checking, missing, failed, pending, cached offline, and Staff), signed-out state, action enablement and exactly one refresh/sign-out callback per tap. Existing photo authorization is left untouched; its live Google consent/Drive flow was not exercised.
- JVM **148/148**, Debug APK and AndroidTest APK builds passed.
- No hosted Firebase, real customer or personal accounts, production/staging data, live Google sign-in, permissions-contract changes, schema/wire/backend changes, or external avatar requests. Emulator-only verification is not a substitute for Connected Staging or physical-device acceptance.
- Final `:app:lintDebug` passed. APKSim startup, Admin Demo Shop → More visual smoke passed; the offline demo intentionally has no authenticated Google account route, which was verified on the actual API 37 MainActivity instead.
