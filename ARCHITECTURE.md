# Linoid architecture

## Ownership

`settings.gradle` selects independently buildable components. `core/` is the
only module. The Gradle wrapper pins the build; Android plugins and platform
dependencies belong to the consuming module. Core uses platform Java APIs
and a native process boundary, not a second Linux kernel.

| Owner | Boundary |
| --- | --- |
| Core | Android APK, environment, process supervision, distribution data, platform bridge and administration |
| Compositor (future APK) | Wayland endpoints, rendering, input and Android task/window association |
| Launcher (future APK) | Android package discovery, presentation and user launch requests |
| Installer (future) | Provisioning, setup and recovery UI; no runtime ownership |

Future APKs must not share a UID or read Core's data directory. Use an
authenticated, versioned Binder contract for catalog metadata, launch
requests, lifecycle events and scoped file descriptors. Do not export a
general shell. No cross-APK API is published yet.

## Execution constraints

The foreground service, not an Activity, must own a session. A fresh process
must never infer liveness from persisted state. Android controls permission
grants and service lifetime; boot and process death are not transparent.

The Linux root must not map to Android root. A real root filesystem needs
private mount and process views, an unprivileged UID mapping and permission
to execute the guest ELF interpreter. Android SELinux and syscall filtering
can deny these independently. An ISA match or a namespace entry in procfs
does not prove that a feature is usable. A diagnostic process using Android's
app sandbox alone is not a container.

## Native runtime

- `core/build.gradle` compiles `src/main/c/supervisor.c` with NDK Clang and
  runs `core/fedora/package.py` as independent incremental tasks. Fedora
  Minimal 44 is a single pinned OCI layer per architecture. The ARM64
  manifest is `sha256:9b693c975bac1f1ed57bf39bbd06577b48109386f11412b59539379dbd006e42`.
  Only `tools/test-runtime` and the optional `-Px86Test` build use amd64 on
  x86-64. No emulation or image daemon is involved.
- `RootImage` extracts a private staging tree from the APK, creates links
  last and atomically publishes the root. The image preserves RPM metadata,
  binaries and layout, not multiple owners, xattrs, setuid or exact modes.
  A single mapped UID cannot support arbitrary package scriptlets.
- `isolated` refuses host root, maps namespace UID/GID 0 to the caller, makes
  mounts private, forks PID 1, binds null/zero/urandom into a fresh `/dev`,
  mounts read-only procfs, pivots away from the host and clears capabilities.
  No network, Android mounts, systemd, udev, hardware management or host
  boot sequence. PID 1 reaps children; its exit tears down the namespace.
  This experimental boundary shares the kernel and is not security audited.
- `console` executes the Fedora loader from Android's installed native library
  directory with an explicit library search path. The signed APK contains
  unmodified ELF files named `lib*.so` for package extraction. Bash functions
  invoke packaged tools through that loader. No Android shell, writable-code
  execution, patched interpreter, PRoot or root impersonation. This mode has
  the app's full data access and Android filesystem view; process-group
  management is cooperative, not containment.
- `probe` attempts namespace creation in a disposable process; it does not
  prove root pivot or guest execution. `tools/test-runtime` exercises the
  same supervisor and Java extractor on the host with a matching Fedora
  image. See [validation](docs/validation.md) for observed results.
