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
  When hard linking is unavailable it materializes independent copies.
  A single mapped UID cannot support arbitrary package scriptlets.
- `isolated` refuses host root, maps namespace UID/GID 0 to the caller, makes
  mounts private, forks PID 1, binds null/zero/urandom into a fresh `/dev`,
  mounts read-only procfs, pivots away from the host and clears capabilities.
  No network, Android mounts, systemd, udev, hardware management or host
  boot sequence. PID 1 reaps children; its exit tears down the namespace.
  This experimental boundary shares the kernel and is not security audited.
- `console` executes a glibc loader from Android's installed native library
  directory with an explicit library search path. The signed APK contains
  Fedora ELF files named `lib*.so` for package extraction. Bash functions
  invoke packaged tools through that loader and can load compatible dynamic
  ELF files from the private Fedora tree if Android policy permits. No
  Android shell, PRoot or root impersonation. This mode has
  the app's full data access and Android filesystem view; session
  management is cooperative, not containment.
- `probe` attempts namespace creation in a disposable process; it does not
  prove root pivot or guest execution. `tools/test-runtime` exercises the
  same supervisor and Java extractor on the host with a matching Fedora
  image. See [validation](docs/validation.md) for observed results.

## Android runtime

Java sources live under `core/src/main/java/dev/linoid/core/`.

- `SetupPane` collects a validated `Profile` before first launch. The private
  service prepares the bundled image and `/home/<name>` before spawning
  Bash. Only a successful prompt commits the selection. Existing homes stay
  intact; a pre-workspace console directory moves into the Fedora tree.
  Profiles are preferences, not separate OS identities or access boundaries.
- `MainActivity` owns a drawer, section history and directory navigation.
  `Dashboard`, `Management`, `FilesPane` and `TerminalPane` render independent
  views; `Ui` holds shared styles. `CoreService` is a private `specialUse`
  foreground service. Opening Core requests startup unless automatic start
  is disabled or Stop has paused it. Closing the activity
  unbinds but does not stop a started service. Shell exit, failure or stop
  ends foreground mode. A persisted active marker detects interruptions;
  output is bounded and in memory. `START_NOT_STICKY` prevents unattended
  restarts. Android can still kill the process or restrict background use.
- `Diagnostics` checks the app's namespace entries and attempts a separate
  `probe` when not conclusively missing. `RuntimePolicy` selects isolation
  on success. Automatic mode can retry once in console mode after an
  isolated setup error or SIGSYS before the first Bash prompt. Strict mode
  refuses fallback. No commands are accepted before startup. Image I/O
  errors, stops and running-session failures do not trigger migration.
- `Fedora` assembles a minimal environment. The Android ARM64 console pairs
  Fedora executables with a cross-built GNU loader and libc, not the host
  Bionic ABI. `core/fedora/build-libc` pins the source and cross compiler;
  `android-threads.patch` selects glibc's no-robust-list support and omits
  registration at process start and fork. It uses the legacy glibc access
  checks instead of `faccessat2`. Process-shared robust mutexes
  are unsupported. The compatibility build uses standard termios, and
  ncurses without optional filesystem credential changes. `console.bash`
  maps common path arguments and exposes a subset of RPM queries against
  the extracted tree. It does not rewrite shell redirects, globbing or system
  calls. The original isolated Fedora image is unchanged.
- `packages.bash` uses DNF5's installroot for queries and dependency
  resolution. RPM cannot chroot under the app UID. Instead, a verified
  `/usr` payload is relocated under the physical `opt/linoid` prefix.
  RPM's test and install use the extracted database without scripts,
  triggers, capabilities or plugins. `rpm-path.c` is loaded only by the
  RPM helper: directory ancestors that permit search but not reading
  can be traversed using `O_PATH` without listing them. This is not a
  filesystem security boundary or a way to obtain system privileges.
- `NameResolver` serves bounded forward lookups on a per-console local
  socket, checking peer UID. `resolver.c` supplies glibc NSS callbacks.
  Android handles network selection and private DNS. The app now requests
  INTERNET; the isolated backend does not receive this socket.
- `Session` bridges a private line protocol to the supervisor. Bash owns a
  controlling PTY in a new session. `K` carries hex-encoded terminal bytes,
  `W` resizes it, `I` submits one test line, `C` interrupts, `P` lists,
  `T` signals a scoped PID,
  `R` runs one absolute guest path and `Q` stops. Output and supervisor
  events use separate pipes. Process ownership follows the terminal session
  across foreground and background process groups. No externally reachable
  command channel or command replay. Detached console children are outside
  the session and are not contained.
- `TerminalPane` loads checksum-pinned xterm.js assets (`core/terminal`)
  into a network-blocked WebView. An origin-scoped message port carries
  keystrokes, dimensions and output; never evaluate shell output as script.
  The PTY outlives the view, which redraws from bounded output on return.
  Changes to terminal font size and extra keys refit xterm and resize the
  existing PTY. System bars follow the terminal's dark palette.
- `GuestFiles` uses pinned directory descriptors and no-follow opens.
  `Workload` accepts foreground executables under `/etc/linoid/services`
  and simple `.desktop` entries from `/usr/share/applications`, limited to
  programs in `/usr/bin` without parameters except optional file/URL field
  codes. Core runs these without a shell, only inside the isolated root.
  No service autostart, graphical display or general desktop-entry parser.
- `AndroidBridge` exports a versioned, read-only launch snapshot as
  `LINOID_BRIDGE_VERSION`, `LINOID_ANDROID_API` and, when available,
  `LINOID_BATTERY_PERCENT`. No sensitive permissions or device handles
  are granted. A future permissioned bridge needs separate caller isolation;
  the trusted console shares Core's UID.
