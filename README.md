# Linoid

Linoid is an Android-hosted Linux platform. Its goal is to run a real Fedora
ARM64 userspace on the device's Linux kernel, without a virtual machine,
instruction translation or a second kernel.

**Core** is the runtime and its Android administration app. The first target
is Android 15 (API 35) on ARM64. This is a source build, not a released
distribution. Device compatibility is not established by CPU architecture alone.

## Build

Use Linux x86-64 with JDK 21, Python 3.11+, Android SDK platform 35, build
tools 35.0.0 and Android NDK r26d. Set `ANDROID_HOME` to the SDK directory
and `ANDROID_NDK_HOME` to the NDK directory (default:
`$ANDROID_HOME/ndk/android-ndk-r26d`). The first build fetches a SHA-256
pinned Fedora Minimal 44 ARM64 layer from Fedora's registry.

```sh
./gradlew :core:assembleDebug
```

The APK is written to `core/build/outputs/apk/debug/`. The Android project
lives in `core/`; see [Architecture](ARCHITECTURE.md) for component boundaries.

## Runtime requirements

An isolated root requires working unprivileged user, PID, mount, IPC, network
and UTS namespaces as well as permission to mount and execute the userspace.
Many Android kernels omit these features. A separate native console uses
Fedora Bash, glibc and selected utilities with the caller's UID. **It is not
a container. Only run trusted commands there.**
