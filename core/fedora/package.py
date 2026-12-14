"""Build Core's root image and executable console payload from Fedora Minimal 44."""

import hashlib
import os
from pathlib import Path, PurePosixPath
import shutil
import sys
import tarfile
import tempfile
import urllib.request
import zipfile


LAYERS = {
    "arm64": "2942733641483926b666b33ab46a531b56ca9551f199b8823d1980978bb80d6a",
    "amd64": "3e497a8dd4de86a7e255f57ba2833d4ed5b37c1e3f39ec4afd59bca16ceccb95",
}
COMMANDS = ("ls cat sleep uname id head tail grep wc date mkdir touch cp mv rm stat sort cut tr printenv "
            "basename dirname ln readlink realpath df du nproc seq chmod uniq paste sed tee rmdir tac")
LIBS = ("libc.so.6 libtinfo.so.6 libcap.so.2 libselinux.so.1 libpcre2-8.so.0 "
        "libattr.so.1 libacl.so.1 libgcc_s.so.1")


def layer(arch):
    cache = Path(__file__).resolve().parents[2] / ".cache"
    cache.mkdir(exist_ok=True)
    expected = LAYERS[arch]
    path = cache / f"{arch}.tar.gz"
    if not path.exists():
        url = "https://registry.fedoraproject.org/v2/fedora-minimal/blobs/sha256:" + expected
        with tempfile.NamedTemporaryFile(dir=cache, delete=False) as tmp:
            with urllib.request.urlopen(url, timeout=90) as response:
                shutil.copyfileobj(response, tmp)
        os.replace(tmp.name, path)
    with path.open("rb") as data:
        if hashlib.file_digest(data, "sha256").hexdigest() != expected:
            raise ValueError(f"Fedora layer digest mismatch: remove {path} and retry")
    return path


def package(arch, output, android):
    assets = output / "assets"
    libs = output / "lib" / ("arm64-v8a" if arch == "arm64" else "x86_64")
    assets.mkdir(exist_ok=True, parents=True)
    libs.mkdir(exist_ok=True, parents=True)
    loader = "usr/lib/ld-linux-aarch64.so.1" if arch == "arm64" else "usr/lib64/ld-linux-x86-64.so.2"
    with tarfile.open(layer(arch)) as image, zipfile.ZipFile(
            assets / "fedora.zip", "w", zipfile.ZIP_DEFLATED, compresslevel=3) as root:
        # Delay all links until extraction has finished. Never materialize a
        # guest absolute symlink on the build host.
        for entry in image:
            path = PurePosixPath(entry.name)
            if path.is_absolute() or ".." in path.parts or path.name.startswith(".wh."):
                raise ValueError(entry.name)
            if entry.isdir():
                root.writestr(zipfile.ZipInfo("d/" + entry.name), b"")
            elif entry.issym():
                root.writestr(zipfile.ZipInfo("s/" + entry.name), entry.linkname)
            elif entry.islnk():
                root.writestr(zipfile.ZipInfo("h/" + entry.name), entry.linkname)
            elif entry.isfile():
                kind = "x/" if entry.mode & 0o111 else "f/"
                with image.extractfile(entry) as src, root.open(kind + entry.name, "w") as dst:
                    shutil.copyfileobj(src, dst)
            else:
                raise ValueError(f"Unexpected special file: {path}")

        def executable(name, source):
            data = image.extractfile(source).read()
            machine = 183 if arch == "arm64" else 62
            if data[:5] != b"\x7fELF\x02" or int.from_bytes(data[18:20], "little") != machine:
                raise ValueError(f"Unexpected ELF: {source}")
            target = libs / f"lib{name}.so"
            target.write_bytes(data)
            target.chmod(0o755)

        if not android:
            executable("loader", loader)
        executable("bash", "usr/bin/bash")
        for name in LIBS.split():
            if android and name == "libc.so.6":
                continue
            executable(name, "usr/lib64/" + name)
        (assets / "libraries").write_text(LIBS + "\n")
        with (assets / "console.rc").open("w") as rc:
            rc.write('whoami() { if [[ -n $USER ]]; then printf "%s\\n" "$USER"; else id -u; fi; }\n')
            rc.write('hostname() { if (( $# )); then echo "hostname is read-only" >&2; return 1; fi; uname -n; }\n')
            for name in COMMANDS.split():
                executable(name, "usr/bin/" + name)
                rc.write(f'{name}() {{ "$LOADER" --library-path "$LIBS" '
                         f'--argv0 {name} "$PAYLOAD/lib{name}.so" "$@"; }}\n')
        (assets / "release").write_bytes(image.extractfile("usr/lib/os-release").read())


if __name__ == "__main__":
    package(sys.argv[1], Path(sys.argv[2]), sys.argv[3:] == ["android"])
