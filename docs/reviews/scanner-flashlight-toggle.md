# Make the scanner flashlight state visible

The scanner's flash icon used to look the same whether the light was on or off.
It checked the light only after a tap. The standard Material 3 toggle now
changes appearance and exposes its checked state to TalkBack. It follows the
camera's actual flashlight state and stays hidden on cameras without a flash.

## Try it with a sample label

On a test phone with a flash, open a barcode scanner and tap **Flashlight**.
Check that its appearance and TalkBack state change when the lamp turns on and
off. Leave the scanner, then open it again and check that it starts off. Repeat
in light and dark mode. On a device without a flash, look for the camera preview
without a flashlight control. Barcode recognition and stock writes are unchanged.

## Checks

Source and resource references, resource XML and diff whitespace were checked
locally. The Compose test checks that tapping requests a change without
pretending the camera has already applied it. It has not been run here. The
normal PR workflow covers debug build, lint and JVM tests. No device, camera,
TalkBack session or screenshot was verified locally.

Reference: [Android's Material 3 filled tonal icon toggle](https://developer.android.com/reference/kotlin/androidx/compose/material3/FilledTonalIconToggleButton.composable).
