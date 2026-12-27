# APKSim on Ubuntu: lightweight APK smoke checks

For quick launcher, Demo Shop layout and navigation checks on Ubuntu, prefer APKSim
when available instead of starting a full Android Virtual Device (AVD). It runs a
single Android app natively on the host, rather than booting a full Android system.
It is experimental: verify the current installed tool and supported capability
before relying on it.

## Preconditions and scope

- Use a normal, non-privileged user on a supported host. Android CLI
  `1.1.17205650` on Ubuntu x86_64 exposed the experimental API 37 runtime with
  `ANDROID_CLI_APKSIM=1`. The first run may fetch its official runtime pack
  (approximately 320 MB in the verified setup). Do not assume every installation
  or platform supports it, and do not use sudo or other privilege escalation.
- APK code executes natively with the host user's access. The named instance is
  for test-data isolation, not a security boundary. Run only a trusted BikePart
  Debug APK built from reviewed source with the synthetic fixture described in
  [SETUP.md](../../SETUP.md). Use its signed-out Demo Shop and sample records only.
  Never use an untrusted or third-party APK, Connected Staging, a Production APK,
  real shop/account data, Google sign-in, or live Firebase/Drive access here.
- Check the exact source revision and APK SHA-256. Do not build just for a
  documentation change, and do not assume a locally signed APK is the trusted
  CI-distributed test build.

## Launch, inspect, interact, quit

From the repo root, set the known synthetic APK path and a unique instance name
for this test (do not reuse another worker's instance). Confirm the current
Android CLI and runtime syntax:

```bash
command -v android
android --version
export ANDROID_CLI_APKSIM=1
android apksim --help
android apksim -- --help

APK=app/build/outputs/apk/debug/app-debug.apk
sha256sum "$APK"
INSTANCE="bikepart-apksim-$(date +%Y%m%d-%H%M%S)-$$"
echo "$INSTANCE"
android apksim -- "$APK" --instance "$INSTANCE" --headless --timeout 90
```

The launch can stay in the foreground; use a second terminal with the same
`ANDROID_CLI_APKSIM=1` and exact printed instance name if needed. While it is
running, list instances and inspect the actual screenshot before tapping:

```bash
export ANDROID_CLI_APKSIM=1
# Replace this example with the exact instance name printed at launch.
INSTANCE=bikepart-apksim-YYYYMMDD-HHMMSS-PID
android apksim -- instances
android apksim -- screenshot "$INSTANCE" /tmp/bikepart-apksim-launch.png
# Example only: choose tap coordinates from the current screenshot/profile.
android apksim -- input "$INSTANCE" tap 790 1238
android apksim -- screenshot "$INSTANCE" /tmp/bikepart-apksim-after-tap.png
# Inspect that screenshot; tap Open demo shop at its current position.
android apksim -- input "$INSTANCE" tap 540 1405
android apksim -- screenshot "$INSTANCE" /tmp/bikepart-apksim-demo.png
```

In the verified 1080×2400 profile the Admin Demo role and Open demo shop
buttons were at different coordinates; do not hard-code those coordinates for
other profiles or UI revisions. Select only the sample Demo Shop, then inspect
the relevant screen. The optional `--profile` argument selects a supported
device profile; check runtime help instead of assuming all device behaviors
are implemented.

Stop only the test's own instance when finished and confirm it is no longer
running. The launch timeout also stops the app (exit 124); a timeout or an APK
launch alone is not a passing UI check.

```bash
android apksim -- ctl "$INSTANCE" quit
android apksim -- instances
```

## What this verifies

The verified smoke check rendered the BikePart Debug launcher, selected Admin,
opened Demo Shop, and rendered its sample catalog, then quit that exact
instance. This supports lightweight visual checks only; it does not establish
general performance ratios or equivalent device behavior.

Report APKSim separately from JVM/build/lint checks, compiled instrumentation
APKs, full Android emulator test execution, and physical-device tests. Say
which exact APK, CLI/runtime version, profile, role, screens and interactions
were inspected, along with any unsupported or failed operation.

Use the existing [AGENTS.md verification matrix](../../AGENTS.md#build-and-verify)
and [SETUP.md](../../SETUP.md) for full instrumentation, Android system lifecycle
or process-death/LMK reproduction, Google sign-in, verified Firebase transports,
real camera/gallery permission handling, backup/restore permissions, USB/printer
and other hardware checks. APKSim does not provide evidence from a full Android
system for these flows. Fall back to the disposable emulator or authorized
sample-data physical device as appropriate, never weakening the required test
or connecting a real shop just to make a smoke check pass.
