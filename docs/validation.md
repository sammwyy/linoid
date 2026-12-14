# Runtime validation

## Physical target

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
