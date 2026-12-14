# Runtime validation

## Android launcher and audio

- After the ARM64 update, the Xiaomi retained Fedora Firefox 162. Android
  registered Terminal, Files, Analog Clock, Calculator and Firefox as dynamic
  shortcuts. `pactl` reported the 48 kHz Android sink and microphone source
  idle with `RECORD_AUDIO` ungranted. No live microphone test was performed.
- Android 10 Launcher3 pinned Terminal and Files. A cold Terminal launch
  started Bash; the Files shortcut opened the filesystem at `/`.
- On the Android 16 Pixel launcher, an XDG fixture for `linoid-window`
  used a Fedora PNG icon, a single penguin badge and its display name.
  Launching it both with Fedora running and after Stop opened a Compositor
  task. Removing and restoring its desktop ID disabled and re-enabled the
  pinned shortcut. A second entry with an SVG triggered the optional Android
  pin prompt. Turning off dynamic shortcuts preserved the existing pin.
- PulseAudio 17 exposed a 48 kHz stereo sink and mono source on both
  emulators. Playback through `pacat` and ALSA `aplay` produced active
  Android AudioTracks. With input disabled, one second of 48 kHz mono
  capture returned 48,000 silent samples. Android 10 denial kept the
  microphone off. On Android 16, `dumpsys audio` showed MIC acquisition
  during a permitted `arecord` stream and release on mute before it ended.
  This checks routing and lifecycle, not physical audio quality or Firefox.

## Fedora packages and Wayland

- On the Xiaomi, a copy of the existing database and Fedora tree accepted
  the signed 181-RPM Firefox transaction as UID 10549. The live installation
  retained Firefox 162 and Python 3.14 after an APK update. `dnf check`
  passed and `rpm -qf /usr/bin/firefox /usr/bin/python3 /etc/fonts/fonts.conf`
  returned the expected packages. Both relative and guest-absolute
  fontconfig links resolved inside Fedora. `fc-match` selected Noto Sans.
- The ARM64 test profile displayed Firefox through the Compositor, using
  shared buffers and subsurfaces. The first test needed a precomputed GTK
  window icon cache, now included in Core. GTK may still report missing
  icons. Browser networking, complete menus and arbitrary image decoding
  are not covered. No Firefox sandbox preferences were changed.
- Android 10 and 16 x86-64 emulators installed Cantarell and the fonts
  filesystem RPMs, resolved the fontconfig link, and retained the files
  across updates. Run `tools/check-graphics` with both matching debug APKs,
  a portrait emulator, software keyboard enabled, Wayland running and Core
  visible. The test checks server decoration negotiation, maximization, a
  shared frame, pointer input, IME toggling, both orientations and close.
  It uses the emulator's two virtual touch slots for a vertical scroll
  and a native two-contact gesture. A horizontal drag checks one-finger
  scrolling. Button events and the sample client's palette check that
  secondary click works once or repeatedly, including menu selection
  and outside dismissal without clicking through.
- In manual checks, the same client received `suspended=1` on minimize
  and `suspended=0` on return from Recents on both emulators. Android 16
  reported 720x1416 in portrait, 720x858 with the IME and 1600x536 in
  landscape. A non-responsive test client was disconnected after explicit
  confirmation, removing its task without restarting Compositor.

## Android compatibility

API 29 is the installation floor for both the APK and NDK supervisor.
`targetSdk` and `compileSdk` remain 35. A 32-bit Android userspace on an
ARM64 chip is insufficient. Check `ro.product.cpu.abilist64`, not just
`uname -m`. API level alone does not determine kernel isolation, permitted
system calls, SELinux behavior, or which Fedora packages will work.

### Android 10 results

Tested AOSP API 29 x86-64 revision 8 (QSR1.210820.001), kernel
`4.14.175-g6f3fc9538452`, SELinux enforcing, WebView 74.0.3729.185 and
Android Emulator 37.3.10 with KVM. The older local 36.1.9 emulator crashed
before booting this image. The test APK contains Fedora 44 x86-64; this
does **not** validate an Android 10 ARM64 phone. No policy changes, root
or optional grants were needed.

- Onboarding showed the app-folder and picker option instead of all-files
  access. Notification management opened Android settings. Missing
  namespaces blocked strict startup; Automatic started the native console.
- The stock WebView lacked optional chaining and `replaceChildren`, and
  GPU text rasterization dropped rows. After compatibility fixes, the
  terminal displayed `uname -m` = `x86_64`, `LINOID_ANDROID_API` = `29`,
  `sudo -n id -u` = `10116` and Fedora 44 in `/etc/os-release`.
- The original x86-64 loader used `access`, and `ls`, RPM and DNF used
  `statx`; the Android 10 app policy terminated these calls with SIGSYS.
  After selecting glibc's existing alternatives, `ls /home` listed the
  profiles, `rpm -q bash` returned `bash-5.3.9-3.fc44.x86_64`, `dnf
  --version` reported 5.4.9.0 and `dnf check` exited 0.
- In **Packages**, **Find** located `fastfetch` and **Install** added it
  with its dependency (105 to 107 installed packages). Bash reported
  `fastfetch 2.68.1 (x86_64)`. `dnf check` exited 0 and the UI dependency
  check and metadata refresh both succeeded.
- `sudo systemctl start apitest.service` launched `/usr/bin/echo`.
  `journalctl -u apitest.service -o cat` showed the test message and exit
  status 0. `journalctl --verify` passed. The test unit was removed.
- `SharedDocumentsTest` passed under the application UID. The foreground
  smoke test covered filesystem search, Back, drawer navigation, PTY
  child visibility, reconnect and persistent Stop. Removable storage,
  external editor grants and manufacturer background limits need hardware
  validation.

### Android 16 regression check

The same x86-64 test build passed `tools/check-device --setup` and
`SharedDocumentsTest` on a fresh Google Play API 36 emulator (revision 7,
WebView 133, `6.6.66-android15-8-gb66429556fb8-ab13070261`, SELinux enforcing).
It ran in native console mode without optional grants. This is not a
retest of the physical Xiaomi. Android 11-15 remain untested.

Two `.desktop` files with the same ID in the profile and system paths
produced one entry with the profile's name. Disabling `updates` in Repos
removed it from `dnf repolist` and re-enabling it restored it in the same
Bash session. Both sources could also be disabled together.

### Android 10 Go hardware

The USB-connected Motorola moto e(6i) reported Android 10 (API 29),
`zygote32`, `armeabi-v7a,armeabi`, no 64-bit ABI, and kernel `4.14.133+`
with `uname -m` reporting `armv7l`. ADB worked, but this Android installation
cannot run the ARM64 APK. This is an ABI limitation, not a general exclusion
of Android Go. No app installation or Fedora execution was attempted there.

### Repeat on an emulator

Use a separate AOSP Android 10 x86-64 virtual device, not a personal
phone or an AVD with an active session. With Android SDK command-line
tools and hardware virtualization available:

```sh
sdkmanager 'system-images;android-29;default;x86_64' 'emulator'
avdmanager create avd -n Linoid29 -k 'system-images;android-29;default;x86_64'
emulator -avd Linoid29 -port 5582 -no-snapshot -gpu software
```

Once the launcher appears, in another terminal:

```sh
export ANDROID_SERIAL=emulator-5582
tools/device status
tools/device install
tools/check-device --setup
```

`--setup` is only for a fresh emulator with the profile form visible.
It provisions `linoidtest` without optional grants. On subsequent runs
start from Overview with Automatic selected and the runtime stopped,
and use `tools/check-device` without arguments. The check interacts
with the foreground UI, starts a temporary shell job and ends with Stop.
For the provider test below use `--project-cache-dir .gradle/x86Test -Px86Test`
to keep Gradle's output history separate and replace `core/build/`
with `core/build/x86Test/` in the test APK path.

### Repeat on ARM64

Use `adb devices -l`, select the intended serial with `ANDROID_SERIAL`
and run `tools/device status`. On a phone with `arm64-v8a` in the ABI
list, run `tools/device install` when no Linoid work is active. Complete
setup on the phone and inspect the mode. In Terminal check `uname -m`,
`printenv LINOID_ANDROID_API`, `sudo -n id -u`, `rpm -q bash` and
`dnf --version`. On Android 10 check that Android access opens notification
settings, does not request all-files access and allows offline startup.
Stop the session before running the UI smoke test or instrumentation.

### Services and file navigation

Use a disposable profile with a running native console. Create the example
unit in the README and reload from **Services**. Selecting its row should
not start it. In the detail screen:

1. Enable startup, check that the unit stays stopped, then start it.
2. Restart and check that the process ID changes. Disable startup and
   check that this does not stop the running process.
3. Open the journal and check the start message. Go back, stop the unit and
   confirm the new state both in the list and with `systemctl is-active`.
4. With a separate test unit running `/usr/bin/false`, confirm **Issues**
   limits the list to problem units and the detail page reports exit code 1.
5. Open the unit folder, navigate back to the service and return to the
   filtered list. Check **Storage > Fedora home** and **Shared with Android
   apps** return to Storage on Back without traversing parent directories.

The process check in `tools/check-device` opens a `sleep` child by name
and verifies that only its detail screen offers termination. The smoke
test never presses End process.

## Physical target (earlier ARM64 build)

The available 25078RA3EL reports Android **16**, API 36, `arm64-v8a`,
4096-byte pages, SELinux enforcing and `6.6.118-android15-8-ge56cf6b09cca-ab15511674-4k`.
The kernel branch name is not the Android version. API 35 remains untested.

`adb shell 'zcat /proc/config.gz | grep -E "CONFIG_(USER_NS|PID_NS|SECCOMP|SECURITY_LANDLOCK)"'`
reported `CONFIG_USER_NS`, `CONFIG_PID_NS` and `CONFIG_SECURITY_LANDLOCK`
unset and seccomp/filter enabled. `/proc/self/ns` had neither `user` nor
`pid`. The ARM64 supervisor's probe returned `unshare user: Invalid argument`
(125) as the ADB shell. The APK-packaged loader, Bash and utilities ran in
a temporary ADB directory: `5.3.9(1)-release`, UID 2000, `uname -m` = `aarch64`.
ADB shell policy is not app policy.

### Installed APK

The Android application reported missing namespace entries, as expected.
The original Fedora loader and libc exited 159 under the APK, even with
optional `rseq` registration disabled. Android's `strace`, limited to
SIGSYS events for Core's own debug process, reported `SYS_SECCOMP` for
`__NR_set_robust_list`. The console build of GNU libc 2.43 does not request
this unsupported facility. No Android policy or kernel setting was changed.

The updated foreground service started Bash under the application's UID
(`u0_a549` on this installation). From the activity `uname -m` returned
`aarch64` and `printenv LINOID_BRIDGE_VERSION` returned `1`. Strict mode
refused startup without a console retry. In **Distribution**, the first
hard link failed on this filesystem. After adding a regular-file copy
fallback, extraction succeeded; Bash, RPM and DNF5 were present. The
browser listed the Fedora tree and refused to follow `/bin` (a symlink).
The extracted tree is **not** a kernel-enforced root in compatibility mode.

`tools/check-device` passed against the installed ARM64 debug APK: automatic
start, shell command, bridge snapshot, process list, finishing and reopening
the activity with the session still running, then stop. The supervisor and
guest processes disappeared after stopping. The test did not exercise a
device reboot, forced process death, an isolated Android session or individual
process termination. All packaged ELF load segments had at least 16 KiB
alignment; a 16 KiB device was not available for execution.

### Workspace and compatibility updates

On the same phone, the new PTY required two more adaptations. Fedora's
libtinfo requested `setfsuid`/`setfsgid` while reading terminfo. Android
rejected them, so the console builds ncurses 6.6 without this optional
feature. SELinux also denied extended termios (`TCGETS2`). The ARM64
console libc uses standard termios for the PTY, not arbitrary baud rates.

In the installed app, `tty` returned `/dev/pts/27`, `stty size` reported
12 rows and 40 columns with the keyboard open, `pwd` showed `/home/linoid`,
`uname -m` returned `aarch64` and `rpm -q bash` returned
`bash-5.3.9-3.fc44.aarch64`. This tests an RPM query, not installation or
DNF5. The file browser opened directly at `/`; tapping the magnifier and
typing `home` narrowed the list to one directory. Closing search restored
the list. Back from `/home` returned to `/`, then Overview.
After reconnecting, the custom profile started in `/home/sammy` with its
own prompt. The dark terminal no longer has a separate PID row. With the
IME and extra keys open, changing Aa from 10 to 11 px changed `stty size`
from `24 57` to `20 52` in the same session. The smaller setting was
restored. `tree -C` rendered color in the terminal.

### Terminal rotation on emulators

At 6 px in 720 x 1600 phone emulators, `stty size` with the keyboard open
changed from `50 102` to `16 220` on API 29 and `44 95` to `5 218` on
API 36. The same Bash PID and output survived rotation. With the keyboard
hidden, the landscape display reported 32 and 28 rows respectively.
The shortcut keys moved into the header when typing. Rotating back restored
the portrait grid, and leaving a landscape terminal restored Overview to
portrait. Exact dimensions depend on the device, WebView and keyboard.

### Interactive process monitor

On the Xiaomi 25078RA3EL (Android 16, ARM64, SELinux enforcing),
Fedora's `htop-3.4.1-3.fc44.aarch64` first failed on `_nc_safe_fopen`,
then on denied access to `/proc/stat`. Exporting the missing symbol
without matching the ncursesw build still crashed during terminal setup.
With the paired libraries and restricted procfs fallback, the monitor
showed eight changing CPU meters, memory, load, uptime and visible tasks.
`q` exited with status 0. A separate PTY test exposed a fixed 80x24
layout even when `stty size` reported the right dimensions. glibc 2.43
used `TCGETS2` in `isatty` independently of `tcgetattr`. With `TCGETS`
in both, htop redrew after a resize from 90x30 to 160x28 using the updated
APK libraries on the Xiaomi. These meters are estimates, not a comparison
against privileged system counters.

To reproduce, install `htop` from Packages and start Core. Select the
debug device with `ANDROID_SERIAL` and run `tools/check-htop`. It uses
`run-as` with the installed supervisor, library links and Bash in a
separate PTY. It checks that the task header redraws after resize and `q` exits
successfully; it does not exercise WebView input or screen rendering.

### Native console packages

The phone ran `dnf5 --version` (5.4.9.0), `dnf list --installed coreutils`
(9.10-5.fc44.aarch64), `curl` over HTTPS, `dnf makecache` (34.6 MiB for
Fedora and 9.1 MiB for updates) and `dnf info tree`. The original RPM
directory walk failed on search-only Android ancestors; the logical
`/data/user/0` alias still failed even with search-only descriptors.
Using the physical prefix and the RPM directory helper installed
`tree-2.2.1-4.fc44.aarch64`. `rpm -q tree`, `dnf list --installed tree`
and `tree --version` succeeded under Core's UID without an APK change
between download and launch.

An interactive `dnf install fastfetch` originally waited with no visible
confirmation after verification. With the explicit prompt, answering `y`
installed both `fastfetch-2.68.1-1.fc44.aarch64` and its dependency
`yyjson-0.12.0-2.fc44.aarch64`. `fastfetch --version` and the kernel,
uptime and memory modules ran on the phone.

### Development packages

On this phone, `dnf install -y python3 make` initially left the Python
executable installed without its library. RPM could not create hard links
in `tzdata` and `python3-libs`; `dnf check` reported two missing requirements.
After adding the RPM staging fallback, installing `python3-libs tzdata`
completed and `dnf check` exited 0. The installed Accra time zone file
matched the SHA-256 in the `tzdata-2026f-1.fc44` RPM. In a disposable
x86-64 transaction, forcing `linkat` to return EPERM produced distinct
inodes and identical expected digests for Accra and Abidjan.

GNU Make 4.4.1 ran a recipe invoking Python 3.14.10 on ARM64. Python
imported `ssl`, read Fedora's `/etc/os-release` and ran `arch` through
`subprocess.check_output`, returning `aarch64`. The host also ran Python
from Make with a Fedora `TMPDIR`. No pip, venv, GCC, Node or Neovim
workflow was validated. On x86-64, `dnf install --assumeno` rejected
`git-core` and a `nano` dependency for relative parent links, and `tmux`
for RPM scriptlets. These checks did not install those packages.

### User services and wheel

On the ARM64 phone `sudo -n -l` reported the profile's `wheel` membership.
`id -u` and `sudo -n id -u` both returned 10549; a command exiting 37
preserved its status. `sudo -n rpm -q bash` and `sudo -n dnf --version`
worked. The unmodified Fedora `systemctl` 259.5 client started, queried,
restarted and stopped a user service. The original offline enable operation
exited 159. The default-target adapter subsequently enabled and disabled
a test unit with `--now`. Services displayed it running and Restart changed
its PID. After an APK update left the journal marked online, the new
manager rotated it and continued logging. A temporary Python HTTP service
bound to 127.0.0.1 returned HTTP 200, `journalctl -u` showed its output,
and `journalctl --verify` passed on both generations. Test services were
disabled, stopped and removed.

### Android integration

With the ARM64 path library enabled, `fastfetch -l none -s os:kernel`
reported Fedora Linux 44 (Container Image) aarch64 and the Android kernel.
The default Fastfetch invocation exited 0, `grep ^NAME /etc/os-release`
read Fedora's release, `tree -L 1 /opt/linoid` listed the installed prefix,
Bash redirected to `/tmp` inside Fedora and `dnf check` returned 0.
The host PTY test also verifies redirection, absolute paths from `gawk`,
and refusal to translate a parent escape.

In a live console on the phone, `cd /mnt/android/internal` reached
Core's app-specific external files directory. A test file written by Bash
was visible in Filesystem; the Android file preview showed the same text.
The separate ADB `run-as` context could not read that external path.
No all-files grant was required for Core. The `SharedDocumentsTest` Android
instrumentation test passed on the device: create and write via the
ContentResolver, read via the Fedora path, write back via the Fedora path,
read through the content URI, and reject symlinks and parent traversal.
This exercises the provider under Core's UID, not a third-party editor's UI.

The updated APK reopened the existing profile with no optional access
required. After the user enabled notifications and all-files access in
Android, Core exposed `/mnt/android/storage` pointing to `/storage/emulated/0`.
The same Bash PID created a unique temporary file in
`/mnt/android/storage/Download`, wrote and read a test string, then removed
that file. No session restart or ADB permission grant was needed. The
environment variable is still a launch-time snapshot. The two-step setup
from an empty installation, permission revocation, removable storage, external
picker interactions and full reconnect smoke test remain unverified on this build.

To repeat the provider test, prepare Fedora, stop the runtime, select an
idle device and run:

```sh
./gradlew :core:assembleDebugAndroidTest
adb install -r -t core/build/outputs/apk/androidTest/debug/core-debug-androidTest.apk
adb shell am instrument -w -e class dev.linoid.core.SharedDocumentsTest dev.linoid.core.test/android.test.InstrumentationTestRunner
```

### Foreground smoke test

To reproduce, select the intended device with `ANDROID_SERIAL`, run
`tools/device install`, complete setup in Automatic mode, press Stop and
keep Overview visible. The updated smoke test expects the default keyboard.
Run `tools/check-device` without interacting with the screen. It uses ADB
input and UI Automator, which may need device approval. For a manual
negative check, enable **Require isolation** before starting on a device
without user/PID namespaces. Disable it again to restore Automatic.

### Platform limits

No app permission can add missing kernel features. Host root would not add
them either. A plain chroot or changing SELinux enforcement would not meet
the boundary. Use a kernel/platform integration supporting the required
namespaces and a reviewed SELinux/exec policy; a privileged provisioning
broker would still need a safe non-host-root identity and process isolation.
Virtualization changes the kernel model; pathname translation alone does not
provide these security properties.

## Linux reference

`tools/test-runtime` passed on Fedora x86-64, kernel 6.19.14, without host
root. Fedora 44 Bash ran as the calling UID in console mode and as guest UID
0 mapped to UID 1000 in isolated mode. `CapEff` was zero, an absolute link
to a host executable was unreachable, and the RPM database returned
`bash-5.3.9-3.fc44.x86_64`. DNF5 reported 5.4.9.0. The console test also
rejects malformed local RPMs. Separate online checks in a disposable host
tree verified and installed `jq` with `oniguruma` and ran `jq --version`
(1.8.1). An offline test with signed `fastfetch` and `yyjson` RPMs
cancelled once, then installed both and ran `fastfetch --version` (2.68.1).
The host DNF alias files produced warnings for unavailable host plugins.

`tools/test-runtime` also exercised wheel membership and refusal in both
backends, and tested nested execution, shebangs, argv and spawn exit codes
in console mode. `tools/test-services` passed on x86-64 with Fedora clients
and the production supervisor. It covers autostart, lifecycle, failure,
unsupported settings, `READY=1`, restart after failure, shutdown, journal
verification and reopening after an interrupted write.
