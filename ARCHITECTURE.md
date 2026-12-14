# Linoid architecture

## Ownership

`settings.gradle` selects `core/` and `compositor/`, which share the AIDL
sources in `protocol/`. The Gradle wrapper pins the build; Android plugins and platform
dependencies belong to the consuming module. Core uses platform Java APIs
and a native process boundary, not a second Linux kernel.

`gradle/android-version.gradle` derives both app versions from the same
release tag. The Android release workflow isolates Gradle and native builds
from the signing job. `tools/sign-apks` verifies that both packages have
the same certificate, required by the signature-protected display service.

The goal is to integrate Linux programs into Android rather than maintain
a separate simulated device. Use the real kernel, Android services, storage
volumes and standard document grants. Prefer live files over copies and
identify compatibility paths as such. Isolation is a backend capability,
not a prerequisite for using Linux tools.

| Owner | Boundary |
| --- | --- |
| Core | Android APK, environment, process supervision, distribution data, platform bridge and administration |
| Compositor | Wayland server, rendering, input and Android task/window association |
| Launcher (future APK) | Android package discovery, presentation and user launch requests |
| Installer (future) | Provisioning, setup and recovery UI; no runtime ownership |

The apps have distinct UIDs. Core verifies the provider signature, binds
the signature-protected display service and passes a listening Unix socket
FD over versioned Binder. Wayland clients connect to `wayland-0` in Core's
private runtime directory. Binder does not transport frames or shell input.
The independent graphical PTY belongs to Core, as does the private session
D-Bus daemon. Compositor maps xdg toplevels to non-exported document
Activities and composites child surfaces in software. A visible Core can
delegate activity starts to the bound provider. Only Compositor creates
window intents; Core posts pending actions with its own notification grant.
Without that grant, windows remain reachable through Sessions.

Core's Android label is Linoid. It publishes system shortcuts, not a home
screen replacement. A private activity alias accepts a catalog ID, never a
guest command. The profile and desktop ID are resolved again on launch,
using the same XDG precedence, visibility and command checks as Applications.
The active service observes desktop directories and republishes changes.
Launcher confirmation is requested only from the visible UI.

The compatibility supervisor starts a private Fedora PulseAudio daemon with
pipe source/sink modules and a local native socket. ALSA uses its PulseAudio
plugin. Core streams 48 kHz PCM to AudioTrack, and a libpulse subscription
tracks live unmuted source demand for AudioRecord. The optional microphone
foreground service type is added only after a visible user action and the
Android grant. This is a session-level convenience, not an independent
permission boundary between processes sharing the app UID.

The compositor configures maximized toplevels and selects server-side
decoration when clients negotiate `xdg-decoration`. Android supplies the
window controls. Applications can still draw their own chrome. Buffer
presentation and pointer coordinates share the committed XDG window
geometry, excluding client shadows. Activity stop/start signals suspended
state to xdg-shell v6 clients and pauses/resumes frame callbacks for the
window tree, including older clients. Focus loss alone is not minimization;
no process or sibling toplevel is stopped. A normal close is an XDG
request, while explicit force-close disconnects the Wayland client.

Each Activity owns its gesture state. Mouse mode arbitrates tap, drag and
two-finger pan before sending buttons or smooth `wl_pointer.axis` events.
Native touch mode instead sends `wl_touch` contacts with Android pointer IDs.
The Wayland seat advertises touch alongside pointer and keyboard: the IME
uses the keyboard even without physical keys. No AT-SPI setting, accessibility
service or D-Bus override is needed. A client binding touch does not guarantee
every widget implements touch gestures.

Parented `xdg_popup` surfaces share their toplevel's Android task. The server
uses the positioner's anchor, gravity and offset, constrains placement to the
visible area, and hit-tests the popup stack before the toplevel. Basic grabs
support outside dismissal, not full desktop grab or focus semantics.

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
  x86-64. The supervisor and APK share the API 29 floor. The x86-64
  Android build uses the same console components, compiled for the test
  ABI, in a separate build directory. `android-x86.patch` selects modern
  glibc interfaces such as `faccessat` instead of x86-only legacy calls.
  The Android Emulator is a test device, not part of Linoid.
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
  `Profile` enrolls each name in Fedora's `wheel` once. `core/fedora/sudo`
  checks that file and dispatches commands with no password, UID change
  or host privilege. Group edits are not an Android authorization mechanism.
- `MainActivity` owns a drawer, section history and directory navigation.
  Diagnostics groups the release, kernel, mount table, environment and logs.
  Folder shortcuts return to the referring screen at the shortcut boundary.
  Process details are scoped to the selected session, PID and task name.
  `Dashboard`, `Management`, `StoragePane`, `FilesPane` and `TerminalPane` render independent
  views; `Ui` holds shared styles. `CoreService` is a private `specialUse`
  foreground service (special-use permission checked on API 34+).
  AndroidX handles IME and bar insets. API 29-32 use `onBackPressed`;
  API 33+ register a predictive Back callback. Opening Core requests startup unless automatic start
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
  registration at process start and fork. It uses glibc's existing `clone`
  and access implementations instead of probing `clone3` or `faccessat2`
  on older Android kernels. On API 29-34 or without an API snapshot,
  `statx` uses glibc's `fstatat` fallback and reports only basic metadata.
  This conservative cutoff is not a kernel version test. Process-shared robust mutexes
  are unsupported. The compatibility build uses standard termios for
  `isatty` as well as `tcgetattr` so ncurses can detect and resize its PTY, and
  matching ncursesw and tinfo libraries without optional filesystem
  credential changes. They share private ABI state. `console.bash`
  maps selected file operands and exposes RPM queries against the extracted
  tree. `paths.c` translates common libc file operations for the console
  shell and compatible dynamic programs, including many Bash redirects.
  `exec.c` uses the same translation and the packaged loader for common
  exec/spawn functions and shebangs. Android device, procfs and sysfs paths
  remain native. DNF uses an explicit installroot. Calls inside libc, direct
  syscalls, absolute symlinks and unhandled operations are not virtualized.
  This is compatibility, not isolation. The isolated Fedora image is unchanged.
- `paths.c` only consults `htop.c` for denied read-only requests from
  `htop`. Boot time comes from realtime and boottime clocks, load from
  `getloadavg`, and estimated CPU busy time from monotonic time minus
  sysfs cpuidle residency. The running count samples readable process
  leaders of the calling UID. No procfs mount or permission changes are
  involved; successful kernel reads and other programs are unaffected.
- `ApplicationsPane` indexes `.desktop` files in XDG precedence order,
  including relocated packages. The profile data home shadows shared
  desktop IDs even for hidden entries. `DesktopEntry` separates display
  metadata from `Workload`'s restricted isolated launch syntax. The scan
  skips links and files over 256 KiB and visits at most 2048 entries.
- `PackagesPane` observes a session-owned `PackageJobs` runner. Fixed Bash
  commands pass package names as positional parameters, never through
  terminal keystrokes. UI jobs run serially off the service and UI threads.
  Stop waits for the current UI job, not arbitrary terminal transactions.
  `PackagesPane` reads DNF's JSON repository list. An app-private selection
  file controls which of two pinned Fedora sources `packages.bash` adds
  on each invocation. It contains no URLs or executable shell code.
- `packages.bash` checks signatures and preflights each payload against
  the Fedora tree. Only `/usr`, `/etc`, `/var`, `/run` and `/opt` payloads
  are accepted. Existing symlink ancestors and conflicting local files
  stop the transaction. RPM 6 uses ordinary paths in the database; its
  `ensureDir` directory walk starts at an FD for the private root via
  `rpm-path.c`. Guest absolute symlinks become relative. Both `--test`
  and install use `libpaths` for metadata and free-space checks and skip
  scripts, triggers, sysusers, file capabilities and plugins. The app
  retains its UID. When DNF requests an identical legacy relocated build
  for an unsatisfied file dependency it can be registered at normal paths;
  old `/opt/linoid` files are not deleted. If storage refuses
  hard links between RPM 6 staging names, the helper exclusively creates
  independent destinations. RPM writes and verifies the first inode after
  requesting links, so copies must wait for the final `futimens` call.
  This relies on RPM 6's unpack order, supports up to 256 deferred copies
  per group and does not emulate shared inodes. It is not a filesystem
  security boundary or a way to obtain system privileges.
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
- `core/systemd` implements a console user manager, not PID 1. The supervisor
  starts it in a separate session and stops it with the runtime. Same-UID clients
  use sd-bus on `$XDG_RUNTIME_DIR/systemd/private`. `ServicePane` invokes
  the packaged clients off the UI thread. `ServiceUnit` parses the list
  and `show` properties, keeping load errors distinct from process state.
  `ServicePane` separates filtering, per-unit controls and journal history.
  Startup changes use the same enable/disable adapter as the terminal.
  The shell adapter defaults to
  `--user` and manages `default.target.wants` links. Unit files select argv
  and environment for trusted foreground programs, not sandbox policies.
  Start jobs observe early exits or wait for main-PID `READY=1` for notify
  units. Stop targets the owned process group before reaping its leader.
  Uncontrolled detached processes are not covered. The pinned Fedora
  systemd-shared library exposes private journal writer ABI; update the
  clients, library, declarations and tests together. A per-profile lock
  protects rotation after an interrupted write or at 16 MiB, retaining
  one previous file. This does not provide the host bus or journald socket.
- `TerminalPane` loads checksum-pinned xterm.js assets (`core/terminal`)
  into a network-blocked WebView. A pinned build-time esbuild lowers
  syntax to Chromium 74 for Android 10. An origin-scoped message port carries
  keystrokes, dimensions and output; never evaluate shell output as script.
  The PTY outlives the view, which redraws from bounded output on return.
  `MainActivity` handles orientation and screen size changes in place to
  retain the WebView and scrollback. Terminal rotation requests end when
  navigating away. On wide, short layouts the shortcut keys share the
  header. Rotation, font and key changes refit xterm and resize the existing
  PTY. System bars follow the terminal's dark palette.
- `GuestFiles` uses pinned directory descriptors and no-follow opens.
  `Workload` accepts foreground executables under `/etc/linoid/services`
  and simple `.desktop` entries from `/usr/share/applications`, limited to
  programs in `/usr/bin` without parameters except optional file/URL field
  codes. Isolated launches execute the path directly. In compatibility
  mode the graphics supervisor looks up a basename, using the same loader
  and shebang bridge as the console. Desktop commands are never evaluated
  as shell source. No isolated graphical display or general desktop-entry parser.
- `AndroidBridge` exports a versioned, read-only launch snapshot as
  `LINOID_BRIDGE_VERSION`, `LINOID_ANDROID_API` and, when available,
  `LINOID_BATTERY_PERCENT`. `AndroidAccess` separates install-time service
  requirements from optional notification and shared-storage grants in setup
  and Settings. All profiles and native console programs share Core's UID,
  including any special all-files grant. The app never grants itself access.
- `AndroidStorage` refreshes the Android volume registry on Core's worker.
  API 29 watches media broadcasts and uses only app directories and document
  grants. API 30+ supplies volume callbacks, volume roots and optional
  all-files access. There is no legacy external storage opt-out.
  Console paths under `/mnt/android` are links to Android-provided locations,
  not bind mounts. `FilesPane` uses the framework's current directory for a
  recognized volume, not a guest-supplied symlink target. Other links are
  still not followed. Disconnects can leave unavailable links in Fedora.
- `SharedDocuments` provides a single Android document root backed by
  `/mnt/android/shared`. Android enforces `MANAGE_DOCUMENTS` or URI grants.
  Document IDs are component-validated; opens pin the file and reject
  symlinks, special files and multiply linked regular files. `Transfers`
  handles explicit picker copies and saved read-only folder shortcuts.
  It does not grant a provider URI to Linux or mirror a whole directory.
