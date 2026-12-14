# Linoid

Linoid is an Android-hosted Linux platform. Its goal is to run a real Fedora
ARM64 userspace on the device's Linux kernel, without a virtual machine,
instruction translation or a second kernel. Android and Linux tools should
work with the same files and Android services wherever the OS permits.

**Core** is the runtime and its Android administration app. The first target
is Android 15 (API 35) on ARM64. This is a source build, not a released
distribution. Device compatibility is not established by CPU architecture alone.

## Using Core

Open **Linoid Core**, choose a Linux profile name, tap **Continue**, review
**Android access** and tap **Set up and start**. No optional grant is needed.
Fedora is bundled with the APK. Setup reuses an existing image or extracts
it offline. A profile selects the prompt and `/home/<name>`, not a separate
system user. To change profiles, stop the session and open **Settings**.
Existing home directories remain available.

Automatic mode checks the kernel
from inside the application. It prefers an isolated Fedora environment and
can start a native console instead. Overview shows the mode, session uptime,
process count and device usage. See **Kernel & mounts** for probe results.
Both modes run ARM64 code directly, not through PRoot.

| | Isolated | Native console |
| --- | --- | --- |
| Identity | Guest UID 0 mapped to Core | Android app UID |
| Files | Private Fedora root | Home in Fedora, Android filesystem view |
| Programs | Fedora image executables | Bash, coreutils, compatible dynamic ELF and Bash scripts |
| Process control | Private PID namespace | Terminal session |
| Package database | Fedora RPM database | DNF5 queries, downloads and restricted RPM installs |

**Only run trusted commands in the console.** It shares Core's app sandbox,
including access to Core's own files. Turn on **Require isolation** before
starting to prevent fallback. This does not upgrade the device kernel.
No active shell, command or service migrates between modes.

- **Terminal** connects to persistent Bash with a controlling PTY, xterm.js
  and an optional shortcut keyboard. Try `uname -m`, `ls /`, `rpm -q bash`
  or `printenv LINOID_ANDROID_API`. The ARM64 console maps common Fedora
  paths for Bash redirects and dynamically linked apps. This is not a
  chroot: programs using direct syscalls, internal libc calls or unhandled
  operations may still need `$LINOID_ROOT`. Tap **Aa** to change font size or hide the extra keys
  without losing the session. The keyboard icon toggles the Android IME.
- **Processes** lists visible jobs with PID and memory usage, and offers
  termination. **Filesystem** opens at `/`. Tap the magnifier to filter the
  directory, `+` to create a file or folder, and a file to preview it.
  The browser does not follow arbitrary symbolic links.
- **Kernel**, **Bridge** and **Logs** show host capabilities, Android values
  exposed at launch and recent session diagnostics. **Applications**
  lists added commands in console mode. Service and desktop entry launch
  require the isolated environment.
- Leave the activity to keep a running session in a foreground service.
  **Stop** pauses startup across launches until **Start**. Configure
  **Start on open** in Settings. Android may stop the app; closing
  the UI is not a guarantee of persistence. There is no automatic boot start.

<img src="docs/core-overview.png" width="260" alt="Core overview on an ARM64 phone without user and PID namespaces"> <img src="docs/core-files.png" width="260" alt="Fedora filesystem with inline path and search controls">

## Android access

Core checks the foreground service permissions granted at installation.
Internet is a normal Android permission used for repositories and network
tools. Notifications are optional, including for starting a session.
Revisit **Settings > Android access** or **Android bridge > Android access**
to manage notifications and storage. Denying optional requests does not
disable the terminal or offline setup.

- **Storage & mounts** lists Android volumes. `/mnt/android/internal`
  points to Core's own app-specific folder in primary storage. Removable
  volumes can provide a folder under `/mnt/android/<UUID>`. Android removes
  app-specific data when you uninstall.
- `/mnt/android/shared` (`$LINOID_SHARED`) is the **Linoid** location in
  Android's document picker. Compatible editors can open and save the same
  files, even while Bash is stopped. **Import file** creates a separate
  copy here, **Save folder** remembers a picker location, and **Export**
  in a file preview saves a copy to a destination you choose.
- **All files access** is optional special access controlled by Android.
  If granted, the native console can use `/mnt/android/storage` for the
  primary shared volume and `/mnt/android/storage-<UUID>` for supported
  secondary volumes. `$LINOID_ANDROID_STORAGE` is set at launch when
  the primary path is available. This is not host root or permission to
  access other apps' private directories. **All console processes can
  read, modify and delete personal files covered by this grant.**
  Prefer the picker for individual files. Volume links are not kernel
  mounts and are unavailable inside the isolated root.

## Installing console applications

```sh
dnf list --installed coreutils
dnf makecache
dnf search tree
dnf install --assumeno tree
dnf install tree
rpm -q tree
tree --version
```

Core uses Android's network and DNS, Fedora's CA bundle and the official
Fedora 44 release and updates repositories. Initial metadata can take tens
of MiB. DNF5 resolves and downloads strong dependencies. The `dnf install`
shell function checks Fedora 44 signatures and performs an additive,
relocated RPM transaction under `/opt/linoid`, not a privileged DNF
transaction. `--assumeno` downloads and checks without installing. For
offline installs supply all signed packages together as `./file.rpm`
arguments in the current directory. `dnf list --installed` reads RPM's
database; DNF history does not record these RPM transactions.

<img src="docs/core-dnf.png" width="420" alt="Native terminal confirming a verified Fastfetch and yyjson install">

Use `run PROGRAM [ARGS...]` or type the name at the Bash prompt. Apps
requiring system paths outside `/usr`, system scriptlets, privileged
operations, arbitrary interpreters, hard links or a display may not work.
No base upgrades or removal. This is not a general replacement for Fedora
package management. Do not stop Core during an RPM transaction.

## Build and install

Use Linux x86-64 with JDK 21, Python 3.11+, Android SDK platform 35, build
tools 35.0.0 and Android NDK r26d. Set `ANDROID_HOME` to the SDK directory
and `ANDROID_NDK_HOME` to the NDK directory (default:
`$ANDROID_HOME/ndk/android-ndk-r26d`). Install the usual GNU build tools
including GCC, make, gawk, bison, patch, tar, xz, coreutils, curl and gettext.
The first build fetches digest-pinned Fedora Minimal 44, GNU libc 2.43,
ncurses 6.6, xterm.js and Bootlin's ARM64 cross compiler. Allow several minutes for compilation.
Subsequent builds reuse the local cache.

```sh
./gradlew :core:assembleDebug
adb devices -l
tools/device install
```

The APK is written to `core/build/outputs/apk/debug/`. The Android project
lives in `core/`; see [Architecture](ARCHITECTURE.md) for component boundaries.
Enable Android debugging and authorize the computer. Set `ANDROID_SERIAL`
if more than one ADB transport is connected. `tools/device install` builds,
installs and opens Core without needing Android root.

## Runtime requirements

An isolated root requires working unprivileged user, PID, mount, IPC, network
and UTS namespaces as well as permission to mount and execute the userspace.
Many Android kernels omit these features. Android process policies can also
limit native software independently of CPU and kernel support. See
[device validation](docs/validation.md) for the tested configurations.
The isolated runtime does not provide network access, a full boot process
or general-purpose package installation. This project does not include a
desktop or compositor.

The included Fedora and GNU components retain their upstream licenses.
The console uses a compatibility build of GNU libc; its source URL, digest,
patches and build recipe are under `core/fedora/`.
