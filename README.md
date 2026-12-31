# LockMyFile (Android)

Android application scaffold using Kotlin, Android Gradle Plugin and GitHub Actions.

## Project status

This repository currently contains the initial application shell and build configuration. The current MainActivity displays the LockMyFile welcome screen; file encryption, vault management and file-locking workflows have not yet been implemented.

## Build

Requirements: JDK 17 and Gradle 8.9 (Android SDK 35 is required by the Android Gradle Plugin).

```bash
gradle assembleDebug
```

GitHub Actions runs the same debug build on pushes, pull requests and manual dispatch. The APK is uploaded as the lockmyfile-debug-apk workflow artifact.

A vector launcher icon and watermark are included so resource references resolve without an external image file.
