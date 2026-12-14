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
    if [[ $1 == -i ]]; then
        if [[ ! -f $PAYLOAD/librpm-path.so || ! -f $LINOID_PATHS || $__physical_root != /* || $__physical_root == / ]]; then
            echo 'Fedora package filesystem unavailable.' >&2
            return 1
        fi
        opts=(--preload "$PAYLOAD/librpm-path.so:$LINOID_PATHS")
    fi
    LINOID_PHYSICAL_ROOT=$__physical_root "$LOADER" --library-path "$LIBS" \
        "${opts[@]}" --argv0 rpm "$PAYLOAD/librpm.so" \
        --dbpath "$__physical_root/usr/lib/sysimage/rpm" --noplugins --nomanifest \
        --define '_pkgverify_level all' "$@"
}

__package_link() {
    local target=$2 base=${1%/*} dest resolved
    [[ -n $target ]] || return 1
    if [[ $target != /* ]]; then
        while [[ $target == ./* ]]; do target=${target#./}; done
        while [[ $target == ../* ]]; do
            [[ -n $base ]] || return 1
            base=${base%/*}
            target=${target#../}
        done
        target=$base/$target
    fi
    [[ $target == /* && $target != *//* && /$target/ != */../* && /$target/ != */./* ]] || return 1
    case "$target" in
        /usr/*|/etc/*|/var/*|/opt/*|/run/*|/bin/*|/sbin/*|/lib/*|/lib64/*) ;;
        *) return 1 ;;
    esac
    # A valid-looking destination can already be a link outside Fedora.
    # Resolve only when necessary: most RPMs have hundreds of library links.
    dest=$__physical_root$target
    while [[ $dest != "$__physical_root" ]]; do
        if [[ -L $dest ]]; then
            resolved=$(realpath -m -- "$__physical_root$target") || return 1
            [[ $resolved == "$__physical_root/"* ]] || return 1
            break
        fi
        dest=${dest%/*}
    done
}

__package_paths() {
    local mode path link flags digest extra dest actual dir
    while IFS='|' read -r mode path link flags digest extra; do
        [[ -n $mode ]] || continue
        if [[ -n $extra || $path == *//* || /$path/ == */../* || /$path/ == */./* ||
              $path != /@(usr|etc|var|opt|run)/* || $path == /usr/lib/sysimage/rpm?(/*) ]]; then
            printf 'Invalid Fedora package path: %s\n' "$path" >&2
            return 1
        fi
        # Ghost entries record ownership but have no payload to unpack.
        [[ $flags == *g* || $path == /usr/lib/.build-id?(/*) ]] && continue
        case ${mode:0:1} in
            l) __package_link "$path" "$link" || { printf 'Invalid package link: %s -> %s\n' "$path" "$link" >&2; return 1; } ;;
            d|-) ;;
            *) printf 'Unsupported file type: %s\n' "$path" >&2; return 1 ;;
        esac
        # Also check links declared earlier or later in the same transaction.
        if [[ $mode == l* ]]; then
            if [[ ${parents[$path]+set} ]]; then
                printf 'Package link conflicts with directory: %s\n' "$path" >&2
                return 1
            fi
            links[$path]=1
        fi
        dest=$__physical_root$path
        while [[ $dest != "$__physical_root" ]]; do
            if [[ -L $dest ]]; then
                printf 'Refusing to install through an existing link: %s\n' "${dest#"$__physical_root"}" >&2
                return 1
            fi
            dest=${dest%/*}
            if [[ $dest != "$__physical_root" ]]; then
                dir=${dest#"$__physical_root"}
                if [[ ${links[$dir]+set} ]]; then
                    printf 'Cannot install through package link: %s\n' "$dir" >&2
                    return 1
                fi
                parents[$dir]=1
            fi
        done
        dest=$__physical_root$path
        if [[ -e $dest ]]; then
            [[ $mode == d* && -d $dest ]] && continue
            # Multiple packages can own the same license or configuration.
            if [[ $mode == -* && -f $dest && ${#digest} == 64 ]]; then
                actual=$(sha256sum "$dest") || return 1
                [[ ${actual%% *} == "$digest" ]] && continue
            fi
            printf 'Existing Fedora file differs: %s\n' "$path" >&2
            return 1
        fi
    done
}

__package_check() {
    local file=$1 signature metadata name version paths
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
    metadata=$(__package_rpm -qp --qf '%{NAME}|%{EVR}.%{ARCH}\n[%{FILEMODES:perms}|%{FILENAMES}|%{FILELINKTOS}|%{FILEFLAGS:fflags}|%{FILEDIGESTS}\n]' "$file") || return 1
    IFS='|' read -r name version <<< "${metadata%%$'\n'*}" || return 1
    [[ -n $name && -n $version ]] || return 1
    if [[ -n ${installed[$name]:-} ]]; then
        # DNF may request an old relocated dependency again for a file
        # provide such as /usr/bin/python3. Only re-register the same build.
        if [[ ${installed[$name]} != "$version|/usr/"*"|/"*"/opt/linoid/"* ]]; then
            printf 'Cannot replace installed package: %s\n' "$name" >&2
            return 1
        fi
        replace=1
    fi
    if [[ $metadata == *$'\n'* ]]; then
        paths=${metadata#*$'\n'}
        __package_paths <<< "$paths" || return 1
    fi
    printf 'Verified Fedora 44: %s\n' "${file##*/}"
}

__package_install() (
    local confirm=yes arg path stage response records name value replace=0
    local -A installed=() links=() parents=()
    local -a specs=() files=() packages=() options=()
    if [[ $__physical_root != /* || $__physical_root == / || -L $__physical_root/tmp ||
          -L $__physical_root/usr || -L $__physical_root/usr/lib || -L $__physical_root/usr/lib/sysimage ||
          -L $__physical_root/usr/lib/sysimage/rpm || ! -d $__physical_root/usr/lib/sysimage/rpm ||
          -L $__physical_root/usr/lib/sysimage/rpm/rpmdb.sqlite ]]; then
        echo 'Unsafe Fedora package directory.' >&2
        return 1
    fi
    for arg in "$@"; do
        case "$arg" in
            -y|--assumeyes) confirm=no ;;
            --assumeno) confirm=test ;;
            -q|--refresh|--cacheonly) options+=("$arg") ;;
            ./*.rpm)
                if [[ ! $arg =~ ^\./[A-Za-z0-9_][A-Za-z0-9_.+~^-]*\.rpm$ || ! -f $arg || -L $arg ]]; then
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
    records=$(__package_rpm -qa --qf '%{NAME}|%{EVR}.%{ARCH}|%{ORIGDIRNAMES}|%{DIRNAMES}\n') || return 1
    while IFS='|' read -r name value; do installed[$name]=$value; done <<< "$records" || return 1
    for path in "${packages[@]}"; do
        __package_check "$path" || return 1
    done
    local -a flags=(-i --excludepath=/usr/lib/.build-id --noscripts --notriggers --nosysusers --nocaps --nocontexts)
    if (( replace )); then flags+=(--replacepkgs); fi
    echo 'Checking RPM transaction (no system scripts or triggers)...'
    __package_rpm "${flags[@]}" --test "${packages[@]}" || return 1
    if [[ $confirm == test ]]; then echo 'Transaction check passed. Nothing installed.'; return 0; fi
    if [[ $confirm == yes ]]; then
        printf 'Install %d verified package(s) in Fedora? [y/N]\n' "${#packages[@]}"
        if ! IFS= read -r response || [[ $response != [yY] && $response != [yY][eE][sS] ]]; then
            echo 'Cancelled. Nothing installed.'
            return 1
        fi
    fi
    echo 'Installing packages...'
    __package_rpm "${flags[@]}" "${packages[@]}" || return 1
    echo 'Installed in Fedora.'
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
