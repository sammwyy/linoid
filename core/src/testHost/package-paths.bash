#!/usr/bin/env bash
# Exercise preflight on the extracted image without network access or RPM writes.
set -eu
source "$1"
__physical_root=$2
declare -A links=() parents=()

reject() {
    if __package_paths <<< "$1" 2>/dev/null; then
        printf 'Unexpectedly accepted: %s\n' "$1" >&2
        exit 1
    fi
}

__package_paths <<< 'lrwxrwxrwx|/etc/fonts/conf.d/31-local.conf|../../../usr/share/fontconfig/31-local.conf|cn|'
__package_paths <<< 'lrwxrwxrwx|/etc/fonts/conf.d/32-local.conf|/usr/share/fontconfig/32-local.conf|cn|'
__package_paths <<< '-rw-r--r--|/var/lib/sample/state|||'
reject 'lrwxrwxrwx|/etc/bad|../../usr/file||'
reject 'lrwxrwxrwx|/usr/share/bad|/data/local/tmp||'
reject '-rw-r--r--|/etc/../data/outside|||'
reject '-rw-r--r--|/usr/lib/sysimage/rpm/rpmdb.sqlite|||'
reject 'brw-------|/var/disk|||'
reject '-rw-r--r--|/etc/fonts/conf.d/31-local.conf/child|||'
reject 'lrwxrwxrwx|/var/lib/sample|/etc||'
ln -s / "$2/etc/outside"
reject '-rw-r--r--|/etc/outside/child|||'
reject 'lrwxrwxrwx|/etc/bad|/etc/outside/child||'
unlink "$2/etc/outside"
digest=$(sha256sum "$2/etc/group")
__package_paths <<< "-rw-r--r--|/etc/group||c|${digest%% *}"
reject "-rw-r--r--|/etc/group||c|$(printf '%064d' 0)"
