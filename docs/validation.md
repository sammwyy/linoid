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
`bash-5.3.9-3.fc44.x86_64`. DNF5 reported 5.4.9.0. This verifies neither
package installation nor Android namespace support.
