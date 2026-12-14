# Linoid

Linoid is an Android-hosted Linux platform. Its goal is to run a real Fedora
ARM64 userspace on the device's Linux kernel, without a virtual machine,
instruction translation or a second kernel. Android and Linux tools should
work with the same files and Android services wherever the OS permits.

**Core** is the runtime and its Android administration app. The standard
APK requires Android 10 (API 29) or newer with a **64-bit ARM64 OS**
(`arm64-v8a`), not just a 64-bit processor. It targets API 35. These are
installation requirements, not a guarantee that the kernel will run Fedora.
See [validation](docs/validation.md) for actual device and emulator results.

## Download

Get **Linoid** and **Linoid Compositor** from the
[latest GitHub release](https://github.com/sammwyy/linoid/releases/latest).
Install both ARM64 APKs from the same release for graphical apps, or just
Linoid for the terminal. Open Linoid; the Compositor has no launcher icon.
Release and debug builds have different signatures. Back up your Fedora
files before switching: uninstalling an APK deletes its private data.

## Using Core

Open **Linoid**, choose a Linux profile name, tap **Continue**, review
**Android access** and tap **Set up and start**. No optional grant is needed.
Fedora is bundled with the APK. Setup reuses an existing image or extracts
it offline. A profile selects the prompt and `/home/<name>`, not a separate
system user. To change profiles, stop the session and open **Settings**.
Existing home directories remain available.

Automatic mode checks the kernel
from inside the application. It prefers an isolated Fedora environment and
can start a native console instead. Overview shows the mode, session uptime,
process count and device usage. See **Diagnostics > Kernel** for probe results.
Both modes run ARM64 code directly, not through PRoot.

| | Isolated | Native console |
| --- | --- | --- |
| Identity | Guest UID 0 mapped to Core | Android app UID |
| Files | Private Fedora root | Home in Fedora, Android filesystem view |
| Programs | Fedora image executables | Bash, coreutils, compatible dynamic ELF and Bash scripts |
| Process control | Private PID namespace | PTY session and Linoid user services |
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
  operations may still need `$LINOID_ROOT`. Tap **Aa** to adjust the font
  (6-24 px), see the current columns and rows, or hide the extra keys.
  The rotation button beside **Aa** switches between portrait and landscape
  without restarting Bash. Entering landscape hides the keyboard; tap the
  keyboard icon to type again. Leaving Terminal restores Android's orientation policy.
- **Processes** lists visible jobs with PID and memory usage. Tap a row to
  inspect a job or request termination. **Filesystem** opens at `/`. Tap the magnifier to filter the
  directory, `+` to create a file or folder, and a file to preview it.
  The browser does not follow arbitrary symbolic links.
- **Applications** lists Terminal, Files and visible XDG desktop applications.
  Tap to open one or use the home-plus icon to pin it to your Android home
  screen. Hold a Fedora entry for its command and folder. Arbitrary arguments,
  terminal-only desktop entries and D-Bus-only activation are not supported.
- **Sessions** opens the terminal, starts or stops Wayland and brings
  existing windows to the foreground. Graphical sessions require the
  separately installed Linoid Compositor and compatibility mode.
- **Packages** manages DNF in compatibility mode. **Services** manages
  user units. **Diagnostics** groups the runtime logs, Fedora release,
  kernel capabilities, Android environment and raw mount table.
- Leave the activity to keep a running session in a foreground service.
  **Stop** pauses automatic startup. Opening Terminal or a supported app
  explicitly starts Fedora again. Configure
  **Start on open** in Settings. Android may stop the app; closing
  the UI is not a guarantee of persistence. There is no automatic boot start.

<img src="docs/core-overview.png" width="235" alt="Core overview in native console mode"> <img src="docs/core-storage.png" width="235" alt="Storage locations and file import"> <img src="docs/core-files.png" width="235" alt="Fedora filesystem with inline path and search controls">

## Android access

Core checks the foreground service permissions granted at installation.
Internet is a normal Android permission used for repositories and network
tools. Notifications are optional, including for starting a session.
Android 10-12 use the system notification settings; Android 13+ can
prompt for runtime notification permission.
Revisit **Settings > Android access**
to manage notifications and storage. Denying optional requests does not
disable the terminal or offline setup.

- **Storage** opens your Fedora home, shared files and accessible phone folders.
  Use Back at the selected folder to return to Storage. `/mnt/android/internal`
  points to Core's own app-specific folder in primary storage. Removable
  volumes can provide a folder under `/mnt/android/<UUID>`. Android removes
  app-specific data when you uninstall.
- `/mnt/android/shared` (`$LINOID_SHARED`) is the **Linoid** location in
  Android's document picker. Compatible editors can open and save the same
  files, even while Bash is stopped. **Copy to shared folder** creates a separate
  copy here, **Save folder** remembers a picker location, and **Export**
  in a file preview saves a copy to a destination you choose.
- **All files access** is optional special access on Android 11+.
  On Android 10 use the app folders and document picker described above.
  If granted, the native console can use `/mnt/android/storage` for the
  primary shared volume and `/mnt/android/storage-<UUID>` for supported
  secondary volumes. `$LINOID_ANDROID_STORAGE` is set at launch when
  the primary path is available. This is not host root or permission to
  access other apps' private directories. **All console processes can
  read, modify and delete personal files covered by this grant.**
  Prefer the picker for individual files. Volume links are not kernel
  mounts and are unavailable inside the isolated root.

## Profiles and sudo

On first use Core adds the profile name to `wheel` in Fedora's `/etc/group`.
`/usr/local/bin/sudo` is a **passwordless compatibility command**, not a
setuid binary. It checks this membership and dispatches under the current
UID. Removing the profile from `wheel` disables the wrapper for that profile;
it is not re-added on every start. `sudo -l` describes the policy and `sudo
-n COMMAND` runs without prompting. User switching is unsupported.

```sh
sudo -l
sudo -n id -u
sudo dnf install tree
```

This does not change the Android UID, kernel groups, SELinux policy or
capabilities. Profiles share an app UID and can edit group data themselves;
the convenience check does not protect files from other profiles. The
isolated shell already runs as the namespace's UID 0. Neither mode has
Android root. No Android password, PAM database or host sudoers file is used.

## User services and journal

The native console includes Fedora 44's `systemctl` and `journalctl`
clients and a Linoid user manager tied to the Core session. **Services**
filters user units by running state or issues. Tap a service for its
process ID or failure status, start/stop/restart controls, startup policy
and journal. **Start with Fedora** affects future console sessions only.
The folder, journal and reload icons above the list apply to all user units.

<img src="docs/core-services.png" width="235" alt="Example user services on the Android emulator"> <img src="docs/core-service.png" width="235" alt="Controls for one running test service">

Try a foreground unit:

```sh
cat > ~/.config/systemd/user/example.service <<'EOF'
[Unit]
Description=Example worker
[Service]
Type=simple
ExecStart=/bin/bash -c 'echo Ready; exec sleep 300'
Restart=on-failure
RestartSec=3
[Install]
WantedBy=default.target
EOF
systemctl daemon-reload
systemctl enable --now example
systemctl status example
journalctl -u example.service -n 20
systemctl disable --now example
```

`systemctl` defaults to `--user`. The manager supports a subset of the
private systemd D-Bus interface, including start, stop, restart, status,
list-units, is-active, is-failed and daemon-reload. A small adapter handles
`enable` and `disable` for one `default.target` user service. Enabling starts
it on future console sessions, not at Android boot. Supported unit settings
include `Description`, `Type=simple` or `notify` (main process `READY=1`),
one `ExecStart`, `WorkingDirectory`, literal `Environment` assignments,
`Restart=no|on-failure|always` and integer `RestartSec` in seconds. Unknown
directives, including `User=`, are rejected, not silently ignored.

The manager records service stdout, stderr and lifecycle events in binary
journals under `~/.local/state/linoid`. Logs can contain sensitive output.
This is not a full booted systemd, system bus or journald daemon. No host
unit management, timers, sockets, cgroups, dependency ordering, logind or
privileged service setup. Use foreground processes, not self-daemonizing
services. Closing the UI leaves the session running. A clean Bash exit
reopens the shell in compatibility mode. Stop Core to end the session.

## Android shortcuts

**Settings > Launcher** controls two independent features:

- **Show shortcuts on long press** publishes Terminal, Files and as many
  supported Fedora apps as Android allows. Hold the Linoid icon to see them.
  Turning this off does not remove pinned shortcuts.
- **Ask to pin new apps** is off by default. Enable it to request a home
  screen shortcut for each newly discovered launcher when Linoid is visible.
  Android and your home app control confirmation, placement, the penguin
  badge and label truncation. No third-party launcher APK is required.

Shortcuts use the localized desktop name and look for PNG or SVG icons in
the profile and Fedora data directories, with a generic fallback. Removing
an app disables its pinned entry. Restoring the same desktop ID in the same
profile re-enables it.

## Audio

Compatibility sessions include PulseAudio and an ALSA default device.
`pactl info`, `paplay`, `parec`, `aplay` and `arecord` work independently
of Wayland. Android controls playback volume, focus and output routing.
This is not a native PipeWire, JACK or raw hardware interface.

In **Sessions > Microphone**, enable input and grant Android permission.
This applies to all apps in that Fedora session, not one app. The bridge
opens the Android microphone only on demand and supplies silence when off.
Mute from Sessions or the Linoid notification. Restarting Fedora resets
the switch. Muting the bridge does not revoke the Android UID's permission;
use Android app settings to revoke it.

## Wayland windows

Install both APKs signed with the same key. Compositor has no launcher icon.
Core starts the private session bus independently of Wayland. In **Sessions**,
turn on **Start with Linoid** or start Wayland manually, then run `linoid-window`
or use **Diagnostics > Open test window**. Each top-level window is an Android
task owned by Compositor. The bottom bar toggles the keyboard, rotates just
this window, minimizes it to Recents or requests close. If an app ignores
close, tap close again to confirm disconnecting that Wayland client. This
can close several windows and lose unsaved changes. It does not kill Core.

- Swipe with two fingers to scroll vertically or horizontally in mouse
  mode. The arrows toggle one-finger scrolling instead of dragging. Taps
  still click. A scroll does not use up a pending right click.
- Tap the mouse icon to cycle between left click, right click once
  (lightning bolt), and locked right click (padlock). Try a right click
  in `linoid-window` to open its color palette.
- The hand switches to native multitouch for clients that bind `wl_touch`.
  Apps then handle gestures themselves, including pinch zoom if supported.
  Tap the hand again or select the mouse to return to mouse controls.
  The virtual keyboard works in either mode.

If both apps are in the background, tap the Core notification or select
the window in **Sessions**. No overlay permission is needed.

The current renderer uses shared memory and CPU composition, not GPU
passthrough or X11. Not all Wayland protocols, popups, input methods or
desktop services are implemented. `tools/install-graphics` optionally stages
a verified Fedora ARM64 GTK 3 / Qt 6 test kit on a provisioned debug device.
Restart Core to use its Calculator, Analog Clock and `yad` clients.

## Installing console applications

Open **Packages** in a running compatibility session:

- **Installed** filters local packages. Tap an item for its version,
  architecture and summary, or use **Check** to run `dnf check`.
- **Find** searches enabled Fedora repositories by package name. Tap a
  result and confirm **Install** to download and verify it and its dependencies.
- **Repos** enables or disables the official Fedora 44 base and updates
  sources. The selection persists across launches and applies to the next
  DNF invocation in an existing terminal. **Refresh metadata** updates the
  index, not the installed software. Custom repository URLs are not supported.

<img src="docs/core-packages.png" width="235" alt="Installed package list"> <img src="docs/core-search.png" width="235" alt="Package search results"> <img src="docs/core-repos.png" width="235" alt="Fedora repository controls">

The same operations are available in the terminal:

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
shell function checks Fedora 44 signatures and installs into the private
Fedora tree. Paths such as `/usr/bin`, `/etc/fonts` and `/var/lib` are
Fedora paths, not Android system directories. Older `/opt/linoid` packages
remain usable. `--assumeno` downloads and checks without installing. For
offline installs supply all signed packages together as `./file.rpm`
arguments in the current directory. `dnf list --installed` reads RPM's
database; DNF history does not record these RPM transactions.

<img src="docs/core-dnf.png" width="420" alt="Native terminal confirming a verified Fastfetch and yyjson install">

Type the name at the Bash prompt or use `run PROGRAM [ARGS...]`. The
ARM64 compatibility layer resolves `PATH`, common exec/spawn calls and
executable shebang scripts for available interpreters. Apps
requiring system scriptlets, privileged operations, arbitrary interpreters,
hard links or unsupported display protocols may not work. RPM does not run
scriptlets, triggers or sysusers; generated caches may be absent. Use
`rpm -qf /usr/bin/PROGRAM` to check ownership and `dnf check` for dependencies.
No base upgrades or removal. This is not a general replacement for Fedora
package management. Do not stop Core during an RPM transaction.

`dnf install htop` installs Fedora's process monitor. Run `htop` in the
terminal and press `q` to return to Bash. Android limits which processes
the app can see. In compatibility mode, if Android denies `/proc/stat`,
the CPU bars estimate busy time from available CPU idle counters without
a user/kernel split. Missing counters can leave individual bars unavailable.
Memory, uptime and load refer to the device, not just the visible processes.

## Build and install

Use Linux x86-64 with JDK 21, Python 3.11+, Android SDK platform 35, build
tools 35.0.0 and Android NDK r26d. Set `ANDROID_HOME` to the SDK directory
and `ANDROID_NDK_HOME` to the NDK directory (default:
`$ANDROID_HOME/ndk/android-ndk-r26d`). Install the usual GNU build tools
including GCC, G++, make, gawk, bison, patch, tar, bsdtar, xz, coreutils,
curl, gettext, wayland-scanner, libxkbcommon, xkeyboard-config, Python
Pillow and GTK 3's `gtk-update-icon-cache`.
The first build fetches digest-pinned Fedora Minimal 44, GNU libc 2.43,
ncurses 6.6, systemd and systemd-shared 259.5 RPMs, xterm.js, esbuild and Bootlin's
ARM64 cross compiler. Allow several minutes for compilation.
Subsequent builds reuse the local cache.

```sh
./gradlew :core:assembleDebug :compositor:assembleDebug
adb devices -l
tools/device install
# Optional ARM64 graphics provider
adb install -r compositor/build/outputs/apk/debug/compositor-debug.apk
```

The APK is written to `core/build/outputs/apk/debug/`. The Android project
lives in `core/`; see [Architecture](ARCHITECTURE.md) for component boundaries.
Enable Android debugging and authorize the computer. Set `ANDROID_SERIAL`
if more than one ADB transport is connected. `tools/device install` builds,
installs and opens Core without needing Android root.
On an x86-64 Android emulator it selects `-Px86Test` and writes a separate
test APK under `core/build/x86Test/outputs/apk/debug/`. This runs x86-64
Fedora, not an emulated copy of the ARM64 payload.

## Publishing a release

Push a tag such as `v0.1.0` to run [Android release](.github/workflows/release.yml).
Use `vMAJOR.MINOR.PATCH` with no leading zeroes and minor/patch below 1000.
Both APKs use the tag without `v` and the Android version code
`major * 1000000 + minor * 1000 + patch`. Add `docs/releases/<tag>.md`
before tagging for custom release notes; otherwise GitHub generates them.
If the tag already exists but the release is missing, select **Actions >
Android release > Run workflow** on `main` and enter the existing tag.
Both jobs check out that tag, not the tip of `main`.

Configure these repository Actions secrets **once**, before pushing the
first tag. Use the same private key for both packages and all updates:

- `LINOID_KEYSTORE_BASE64`: base64 of a PKCS12 keystore with alias `linoid`.
- `LINOID_KEYSTORE_PASSWORD`: the shared keystore and key password.

Keep a separate secure backup of the key and password. Do not commit them.
The build job runs unit tests, lint and both ARM64 release builds without
signing credentials. A separate job signs the APKs, verifies the certificates,
package names, versions, ABI and alignment, then publishes both APKs and
`SHA256SUMS` to the tagged release. Check downloads with `sha256sum -c SHA256SUMS`.

## Runtime requirements

An isolated root requires working unprivileged user, PID, mount, IPC, network
and UTS namespaces as well as permission to mount and execute the userspace.
Many Android kernels omit these features. Android process policies can also
limit native software independently of CPU and kernel support. See
[device validation](docs/validation.md) for the tested configurations.
The isolated runtime does not provide network access, a full boot process
or general-purpose package installation. There is no full desktop shell.

The included Fedora and GNU components retain their upstream licenses.
The console uses a compatibility build of GNU libc; its source URL, digest,
patches and build recipe are under `core/fedora/`.
The Fedora systemd clients are packaged unchanged. Their matching shared
library, checksums and extraction recipe are pinned in `core/systemd/build.py`.
See [upstream source](https://github.com/systemd/systemd/tree/v259.5) and
[Fedora source RPM](https://dl.fedoraproject.org/pub/fedora/linux/releases/44/Everything/source/tree/Packages/s/systemd-259.5-1.fc44.src.rpm).
