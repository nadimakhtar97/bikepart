# Make Sync status readable at a glance

**User goal:** open More → Sync status and understand exact local queues, what needs attention and what can be done, without reading a wall of paragraphs. Related #236 (not a backend/runtime fix; issue remains open for acceptance).

**Design:** top Product edits card with four distinct integer metrics (saved here/not sent, queued, awaiting result, server-rejected). All zeroes are visible without implying synced; rejected reason and safe Admin review remain visible. Connection is a separate card with explicit live-sync confirmation and product-edit upload setup status, plus no-history caveat. Photo sync has its own status badge and existing exact instructions. Stock sync has stock waiting, offline sales waiting, conflicts with readable separated title/reason/remote stock and unchanged retry. Offline sale reviews and allocation controls remain independent; allocation form still closed until requested, retirement and replacement confirmations unchanged. Use shared Material 3 surface/token, heading, status-icon and adaptive tile-grid primitives. At compact width or 200% font use one column and wrap labels; no color-only interpretation. No backend/Room/wire/photo-service changes; managed-photo pending stack reviewed, existing photo enum and message mapping retained.

Verification: on verified sample Admin actual More → Sync status with 51 synthetic held edits and active marker but no enrollment, check exact metric and setup separately. All counts/states via local UI fixtures, including queued, server-awaiting, rejected and unsupported runtime, each photo state, stock sale/conflict arithmetic, no manual sync/new action, disclosure and role guard. Light/dark 100/200% with narrow responsive previews. Full JVM, Debug/test APK, lint, API 37 and APKSim visual smoke where applicable. No live data or deployment.

## Emulator screenshots (synthetic data, API 37)

| Pending product edits | Photo and stock changes |
| --- | --- |
| ![Pending edits in light theme](pending-light.png) | ![Separate photo and stock status](stock-light.png) |

| Pending in dark theme | Zero counts, confirmed setup in dark theme |
| --- | --- |
| ![Pending in dark theme](pending-dark.png) | ![Zero counts in dark theme](healthy-dark.png) |

| 320dp and 200% font | Unconfirmed state at 320dp and 200% font |
| --- | --- |
| ![Large text and narrow pending dashboard](large-text-light.png) | ![Unconfirmed connection and large text](unconfirmed-large-light.png) |

These are captured from the Android emulator rendering the shipped SyncStatusRoute with synthetic state. They are not mockups, or a claim of successful hosted sync. The actual authenticated More → Sync status route was also exercised through the shipped MainActivity (not just the component preview).

## Results

- RED before the dashboard change: the actual 51-held-edit workflow found the former sentence but failed the separate accessible count-metric assertion.
- GREEN: **27/27 local API 37 instrumented tests**, including 3 shipped-Activity cases (51 held edits with active marker/no upload enrollment; active enrolled; inactive) and 24 Light/Dark and 100%/200% cases. Verified existing actions, permissions, exact queue and stock arithmetic, every photo state, warning visibility, accessibility touch targets and narrow 320dp layout. The 51-edit workflow also checks that opening the status page does not mutate its local synthetic Room snapshot.
- **148/148 JVM tests**, Debug APK and Debug AndroidTest APK built.
- APKSim launch, Admin demo and More smoke passed. The offline demo does not expose the authenticated Sync status route; the substantive dashboard verification and actual path used the API 37 emulator instead.
- Hosted Firebase, customer data, physical devices and real photo storage were not accessed. This change is a presentation-only dashboard: an active live marker is not proof of current connection or that an edit was received, and zeros do not prove successful history. No sync protocol, storage, permissions, migrations, or provider changes.

- Final lint: `:app:lintDebug` **passed** on the final test/source build.
