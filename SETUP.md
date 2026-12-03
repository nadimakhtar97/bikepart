# Build setup

Read this before installing build tools or running Gradle or theme commands.

## Required tools

- JDK 25. The Gradle daemon JVM is pinned in `gradle/gradle-daemon-jvm.properties`.
- Android SDK with the API 37.1 platform and Build Tools 37.0.0. Install these
  in Android Studio's SDK Manager or with `sdkmanager` using
  `platforms;android-37.1` and `build-tools;37.0.0`.
- Android SDK Platform Tools for `adb` when using a connected device.

Point Gradle at the SDK with `ANDROID_HOME` or a local `local.properties` file
containing `sdk.dir=<absolute SDK path>`. `local.properties` is ignored by Git
and is specific to each machine. Accept the Android SDK license in SDK Manager
before building.

## Build the app

Place the Firebase Android configuration for `com.nadim.bikepart` at
`app/google-services.json` in each checkout. For Google sign-in, register the
SHA-1 fingerprint of the signing certificate for the build in that Firebase
project, enable the Google provider, and download the updated configuration.
For an isolated test build with an application ID suffix, use a configuration
for that package in the matching build-type source set.

Use the checked-in Gradle wrapper from the repository root:

```sh
./gradlew :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Gradle
downloads the wrapper distribution and project dependencies on the first build.

## Theme tooling

The Material 3 contrast test checks the production BikePart light and dark
color schemes. Run it from the repository root:

```sh
./gradlew :app:testDebugUnitTest --tests '*ThemeContrastTest'
```

See [UI guidelines](docs/ui-guidelines.md) for rendered-screen verification.

## Device tests

Instrumented tests live in `app/src/androidTest`. Running them requires a
connected Android device or an emulator with a compatible system image; they are
not needed to assemble the APK.
