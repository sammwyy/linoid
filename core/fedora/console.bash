# Android can expose the same app data as both /data/data and /data/user/0.
__physical_root=$(builtin cd -- "$LINOID_ROOT" && builtin pwd -P)

# These are convenience paths, not a chroot. Only translate file operands.
__fedora() {
    local program=$1 arg
    shift
    local -a args=()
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
    "$LOADER" --library-path "$LIBS" --argv0 "$program" "$PAYLOAD/lib$program.so" "${args[@]}"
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
        -q|-qi|-ql)
            (( $# > 1 )) || return 2
            for package in "${@:2}"; do
                [[ $package =~ ^[A-Za-z0-9_][A-Za-z0-9_.+-]*$ ]] || return 2
            done
            ;;
        *) echo 'Compatibility console: rpm --version, -qa, -q, -qi or -ql only.' >&2; return 2 ;;
    esac
    RPM_CONFIGDIR="$LINOID_ROOT/usr/lib/rpm" __fedora rpm \
        --dbpath "$LINOID_ROOT/usr/lib/sysimage/rpm" "$@"
}
