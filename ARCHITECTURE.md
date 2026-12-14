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
