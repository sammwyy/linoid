# Android can expose the same app data as both /data/data and /data/user/0.
__physical_root=$(builtin cd -- "$LINOID_ROOT" && builtin pwd -P)
export LINOID_PHYSICAL_ROOT="$__physical_root"
export RPM_CONFIGDIR="$LINOID_ROOT/usr/lib/rpm"
export DNF5_PLUGINS_DIR="$LINOID_ROOT/usr/lib64/dnf5/plugins"
export CURL_CA_BUNDLE="$LINOID_ROOT/etc/pki/ca-trust/extracted/pem/tls-ca-bundle.pem"
export SSL_CERT_FILE="$CURL_CA_BUNDLE"
export BASH_ENV="$CONSOLE_RC"
if [[ -n ${LINOID_PATHS:-} && -z ${LINOID_PATH_READY:-} ]]; then
    export PATH="$LIBS/bin:$LINOID_ROOT/usr/local/bin:$LINOID_ROOT/usr/bin:$LINOID_ROOT/opt/linoid/bin"
    export LINOID_PATH_READY=1
fi
export LS_COLORS='di=01;34:ln=01;36:ex=01;32:or=01;31:*.rpm=01;35:*.gz=01;33:*.zip=01;33'

# Keep the Android-compatible libc and terminfo first. Newly installed
# applications can bring additional libraries without replacing Core's ABI.
__linux_elf() {
    local binary=$1 name=$2
    shift 2
    local -a opts=()
    local preload=${LINOID_NSS:-}
    # Package managers already receive an explicit installroot or DB path.
    if [[ -n ${LINOID_PATHS:-} && $name != dnf5 && $name != rpmkeys ]]; then
        preload="${preload:+$preload:}$LINOID_PATHS"
    fi
    if [[ -n $preload ]]; then opts+=(--preload "$preload"); fi
    "$LOADER" --library-path "${LINOID_LIBRARIES:-$LIBS:$LINOID_ROOT/usr/lib64:$LINOID_ROOT/opt/linoid/lib64:$LINOID_ROOT/opt/linoid/lib}" \
        "${opts[@]}" --argv0 "$name" "$binary" "$@"
}

run() {
    local name=${1:-} binary magic
    if [[ -z $name ]]; then echo 'Usage: run PROGRAM [ARG...]' >&2; return 2; fi
    shift
    case "$name" in
        "$LINOID_ROOT"/*|"$__physical_root"/*|./*|../*) binary=$name ;;
        /*) binary="$LINOID_ROOT$name" ;;
        */*) binary="$PWD/$name" ;;
        *)
            binary="$LINOID_ROOT/usr/bin/$name"
            [[ -f $binary ]] || binary="$LINOID_ROOT/opt/linoid/bin/$name"
            ;;
    esac
    if [[ ! -f $binary ]]; then
        printf 'Fedora: program not found: %s\n' "$name" >&2
        return 127
    fi
    LC_ALL=C IFS= read -r -N4 magic < "$binary" || [[ -n $magic ]] || return 126
    case "$magic" in
        $'\177ELF') __linux_elf "$binary" "$name" "$@" ;;
        '#!'*)
            local interpreter
            IFS= read -r interpreter < "$binary" || :
            case "$interpreter" in
                '#!/bin/bash'|'#!/bin/sh'|'#!/usr/bin/bash'|'#!/usr/bin/env bash') bash "$binary" "$@" ;;
                *) printf 'Unsupported script interpreter: %s\n' "$interpreter" >&2; return 126 ;;
            esac
            ;;
        *) printf 'Not a supported Linux executable: %s\n' "$name" >&2; return 126 ;;
    esac
}

command_not_found_handle() { run "$@"; }
bash() { __linux_elf "$PAYLOAD/libbash.so" bash --noprofile --rcfile "$CONSOLE_RC" "$@"; }
sh() { bash "$@"; }

curl() { run curl "$@"; }
awk() { run gawk "$@"; }

# These are convenience paths, not a chroot. Only translate file operands.
__fedora() {
    local program=$1 arg
    shift
    local -a args=()
    if [[ $program == ls || $program == grep ]]; then args+=(--color=auto); fi
    # Some coreutils use direct syscalls or link/rename variants that do
    # not cross the compatibility library. Keep translating their operands.
    for arg in "$@"; do
        case "$program" in
            cat|ls|head|tail|wc|mkdir|touch|cp|mv|rm|stat|ln|readlink|realpath|df|du|chmod|tee|rmdir|tac|find|sha256sum|md5sum)
                case "$arg" in
                    "$LINOID_ROOT"|"$LINOID_ROOT"/*|"$__physical_root"|"$__physical_root"/*|/proc|/proc/*|/dev|/dev/*|/sys|/sys/*) ;;
                    /*) arg="$LINOID_ROOT$arg" ;;
                esac
                ;;
        esac
        args+=("$arg")
    done
    if [[ -n ${LINOID_PATHS:-} && $program != rpm ]]; then
        __linux_elf "$PAYLOAD/lib$program.so" "$program" "${args[@]}"
    else
        "$LOADER" --library-path "$LIBS" --argv0 "$program" "$PAYLOAD/lib$program.so" "${args[@]}"
    fi
}

cd() {
    local path=${1:-$HOME}
    case "$path" in
        -) path=$OLDPWD ;;
        "$LINOID_ROOT"|"$LINOID_ROOT"/*|"$__physical_root"|"$__physical_root"/*) ;;
        /*) path="$LINOID_ROOT$path" ;;
        ..) [[ $PWD != "$LINOID_ROOT" && $PWD != "$__physical_root" ]] || return 0 ;;
    esac
    builtin cd -- "$path"
}

pwd() {
    local path=${PWD#"$LINOID_ROOT"}
    path=${path#"$__physical_root"}
    printf '%s\n' "${path:-/}"
}

whoami() { if [[ -n $USER ]]; then printf '%s\n' "$USER"; else id -u; fi; }
hostname() { if (( $# )); then echo "hostname is read-only" >&2; return 1; fi; uname -n; }
clear() { printf '\033[H\033[2J'; }

rpm() {
    local flag=$1 package
    case "$flag" in
        --version|-qa) [[ $# == 1 ]] || return 2 ;;
        -qf)
            (( $# > 1 )) || return 2
            for package in "${@:2}"; do
                [[ $package == /* ]] || return 2
            done ;;
        -q|-qi|-ql)
            (( $# > 1 )) || return 2
            for package in "${@:2}"; do
                [[ $package =~ ^[A-Za-z0-9_][A-Za-z0-9_.+-]*$ ]] || return 2
            done
            ;;
        *) echo 'Compatibility console: rpm --version, -qa, -q, -qf, -qi or -ql only.' >&2; return 2 ;;
    esac
    __fedora rpm --dbpath "$LINOID_ROOT/usr/lib/sysimage/rpm" "$@"
}
