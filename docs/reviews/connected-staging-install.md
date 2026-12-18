# Review: Connected Staging install shortcut

The Staging runbook only showed how to build an APK and install it manually,
even though the repository now has a Windows install helper and an Android
Studio configuration. This update shows both ways to use that helper and
explains how to keep the install on the intended test device.

- For an APK file only, keep using the existing build step.
- To build and install on Windows, confirm only the intended test device is
  attached, then use **Install Connected Staging** or its PowerShell helper.
- Use `-DryRun` to preview the Gradle task. It does not verify signing, install
  an APK, or prove sync.

The commands and links were checked against the merged helper and run
configuration. This is a documentation change only; no Windows Android Studio
run, signed APK build, or physical install was performed.

Reference: [Android Developers: Build your app from the command
line](https://developer.android.com/build/building-cmdline).
