# Linoid

Linoid is an Android-hosted Linux platform. Its goal is to run a real Fedora
ARM64 userspace on the device's Linux kernel, without a virtual machine,
instruction translation or a second kernel.

**Core** is the runtime and its Android administration app. The first target
is Android 15 (API 35) on ARM64. This is a source build, not a released
distribution. Device compatibility is not established by CPU architecture alone.

## Build

Use Linux with JDK 21, the Android SDK platform 35 and build tools 35.0.0.
Set `ANDROID_HOME` to the SDK directory.

```sh
./gradlew :core:assembleDebug
```

The APK is written to `core/build/outputs/apk/debug/`. The Android project
lives in `core/`; see [Architecture](ARCHITECTURE.md) for component boundaries.
