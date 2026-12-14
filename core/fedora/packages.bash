# Console only. Isolated Fedora uses its own unmodified DNF and RPM.
__dnf() {
    local mirror=https://dl.fedoraproject.org/pub/fedora/linux
    # Read the selection per invocation so an open terminal sees UI changes.
    local selection=all
    local -a sources=()
    if [[ -n ${LINOID_REPOS:-} && -f $LINOID_REPOS && ! -L $LINOID_REPOS ]]; then
        IFS= read -r selection < "$LINOID_REPOS" || return 1
        case $selection in
            all|fedora|updates|none) ;;
            *) echo "Invalid repository selection." >&2; return 1 ;;
        esac
    fi
    # DNF5 applies --disable-repo before --repofrompath sources exist.
    if [[ $selection == all || $selection == fedora ]]; then
        sources+=(--repofrompath="fedora,$mirror/releases/44/Everything/\$basearch/os/")
    fi
    if [[ $selection == all || $selection == updates ]]; then
        sources+=(--repofrompath="updates,$mirror/updates/44/Everything/\$basearch/")
    fi
    __linux_elf "$LINOID_ROOT/usr/bin/dnf5" dnf5 --installroot="$LINOID_ROOT" \
        --releasever=44 --no-plugins --exclude='*.i686' --setopt=install_weak_deps=False --setopt=optional_metadata_types= \
        --setopt="cachedir=$LINOID_ROOT/var/cache/linoid" \
        --setopt="logdir=$LINOID_ROOT/var/log/linoid" \
        --setopt="reposdir=$LINOID_ROOT/var/empty" \
        --setopt="sslcacert=$CURL_CA_BUNDLE" \
        "${sources[@]}" "$@"
}

__package_rpm() {
    local -a opts=()
    if [[ -f $PAYLOAD/librpm-path.so ]]; then opts+=(--preload "$PAYLOAD/librpm-path.so"); fi
    "$LOADER" --library-path "$LIBS" "${opts[@]}" --argv0 rpm "$PAYLOAD/librpm.so" \
        --dbpath "$LINOID_ROOT/usr/lib/sysimage/rpm" --noplugins \
        --define '_pkgverify_level all' "$@"
}

__package_check() {
    local file=$1 signature paths path link scripts dest
    local key=36f612dcf27f7d1a48a835e4dbfcf71c6d9f90a6
    signature=$(LC_ALL=C __linux_elf "$LINOID_ROOT/usr/bin/rpmkeys" rpmkeys --checksig -v \
        --dbpath "$LINOID_ROOT/usr/lib/sysimage/rpm" --define '_pkgverify_level all' "$file") || {
        printf 'RPM verification failed: %s\n' "${file##*/}" >&2
        return 1
    }
    if [[ $signature != *"key fingerprint: $key: OK"* ]]; then
        printf 'Missing Fedora 44 signature: %s\n' "${file##*/}" >&2
        return 1
    fi
    printf 'Verified Fedora 44: %s\n' "${file##*/}"
    paths=$(__package_rpm -qp --qf '[%{FILENAMES}\t%{FILELINKTOS}\n]' "$file") || return 1
    while IFS=$'\t' read -r path link; do
        if [[ $path != /usr/* || /$path/ == */../* || $link == /* ]]; then
            printf 'Unsupported package path: %s (only /usr payloads can be relocated)\n' "$path" >&2
            return 1
        fi
        [[ $path == /usr/lib/.build-id/* ]] && continue
        if [[ /$link/ == */../* ]]; then
            printf 'Unsupported package link: %s\n' "$path" >&2
            return 1
        fi
        dest="$prefix/${path#/usr/}"
        while [[ $dest != "$prefix" ]]; do
            if [[ -L $dest ]]; then
                printf 'Refusing to install through an existing link: %s\n' "$dest" >&2
                return 1
            fi
            dest=${dest%/*}
        done
    done <<< "$paths"
    scripts=$(__package_rpm -qp --scripts "$file") || return 1
    if [[ -n $scripts ]]; then
        printf '%s requires system scriptlets, unavailable in compatibility mode.\n' "${file##*/}" >&2
        return 1
    fi
}

__package_install() (
    # Android's logical /data/user/0 alias is not a traversable RPM prefix.
    local prefix="$__physical_root/opt/linoid" confirm=yes arg path stage response
    local -a specs=() files=() packages=() options=()
    if [[ -z $__physical_root || -L $__physical_root/opt || -L $prefix || -L $__physical_root/tmp ]]; then
        echo 'Unsafe Fedora package directory.' >&2
        return 1
    fi
    for arg in "$@"; do
        case "$arg" in
            -y|--assumeyes) confirm=no ;;
            --assumeno) confirm=test ;;
            -q|--refresh|--cacheonly) options+=("$arg") ;;
            ./*.rpm)
                if [[ ! $arg =~ ^\./[A-Za-z0-9_][A-Za-z0-9_.+-]*\.rpm$ || ! -f $arg || -L $arg ]]; then
                    echo 'Expected a regular RPM file in the current directory.' >&2
                    return 2
                fi
                files+=("$arg") ;;
            *)
                if [[ ! $arg =~ ^[a-zA-Z0-9_][a-zA-Z0-9_.+-]*$ ]]; then
                    echo 'Expected a Fedora package name, not a path or option.' >&2
                    return 2
                fi
                if rpm -q "$arg" >/dev/null 2>&1; then
                    printf '%s is already installed.\n' "$arg"
                else
                    specs+=("$arg")
                fi
                ;;
        esac
    done
    if (( ! $# )) || [[ $# == 1 && $confirm != yes ]]; then
        echo 'Usage: dnf install [-y|--assumeno] NAME... or ./FILE.rpm...' >&2
        return 2
    fi
    if (( ${#specs[@]} && ${#files[@]} )); then
        echo 'Install either repository packages or local RPMs, not both.' >&2
        return 2
    fi
    (( ${#specs[@]} || ${#files[@]} )) || return 0
    stage=$(run mktemp -d "$LINOID_ROOT/tmp/linoid-dnf.XXXXXXXX") || return 1
    trap 'rm -f -- "$stage"/*; rmdir -- "$stage"' EXIT
    if (( ${#files[@]} )); then
        cp -- "${files[@]}" "$stage/" || return 1
    else
        __dnf "${options[@]}" download --resolve --together --destdir="$stage" "${specs[@]}" || return 1
    fi
    shopt -s nullglob
    packages=("$stage"/*.rpm)
    if (( ! ${#packages[@]} )); then echo 'No RPMs downloaded.' >&2; return 1; fi
    for path in "${packages[@]}"; do
        __package_check "$path" || return 1
    done
    local -a flags=(-i --badreloc --relocate "/usr=$prefix" --excludepath="$prefix/lib/.build-id"
        --noscripts --notriggers --nocaps --nocontexts --nodocs)
    echo 'Checking RPM transaction...'
    __package_rpm "${flags[@]}" --test "${packages[@]}" || return 1
    if [[ $confirm == test ]]; then echo 'Transaction check passed. Nothing installed.'; return 0; fi
    if [[ $confirm == yes ]]; then
        printf 'Install %d verified package(s) into /opt/linoid? [y/N]\n' "${#packages[@]}"
        if ! IFS= read -r response || [[ $response != [yY] && $response != [yY][eE][sS] ]]; then
            echo 'Cancelled. Nothing installed.'
            return 1
        fi
    fi
    echo 'Installing packages...'
    __package_rpm "${flags[@]}" "${packages[@]}" || return 1
    printf 'Installed in /opt/linoid. Use the command name or run PROGRAM.\n'
)

dnf5() {
    local -a global=()
    while [[ $1 == -y || $1 == --assumeyes || $1 == --assumeno || $1 == --refresh || $1 == --cacheonly || $1 == -q ]]; do
        global+=("$1")
        shift
    done
    case ${1:-} in
        repolist) shift; __dnf "${global[@]}" repo list "$@" ;;
        install|in) shift; __package_install "${global[@]}" "$@" ;;
        ''|--version|--help|-h|list|info|search|check|repo|repoquery|provides|makecache|download|clean|leaves|check-upgrade)
            __dnf "${global[@]}" "$@" ;;
        *) echo 'Compatibility mode supports DNF queries, downloads and additive installs only.' >&2; return 2 ;;
    esac
}
dnf() { dnf5 "$@"; }
