"""Package unmodified Fedora clients and build the session manager against their exact ABI."""

import hashlib
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import urllib.request


HERE = Path(__file__).resolve().parent
CACHE = HERE.parents[1] / ".cache"
VERSION = "259.5-1.fc44"
HASHES = {
    "aarch64": ("28064415a513d85f06823e813c2bc193b55d3148b6ef0d2b6ea812e9276a5d7a",
                "849e9e19e2a8f21304acfd00d160614c99f148d3687535d417788d3c85ca924c"),
    "x86_64": ("7e34df0b5f65a61a6000088b9a3b1b40bda7ccd0dcc82e0dfcecd68b1dde86cf",
               "5d6513561599f9d19b94f4c195f9d7554a7df5de197224abc3245edb0b4e73cf"),
}


def package(arch, name, checksum):
    filename = f"{name}-{VERSION}.{arch}.rpm"
    rpm = CACHE / filename
    if not rpm.exists():
        url = f"https://dl.fedoraproject.org/pub/fedora/linux/releases/44/Everything/{arch}/os/Packages/s/{filename}"
        with urllib.request.urlopen(url, timeout=90) as response:
            data = response.read()
        if hashlib.sha256(data).hexdigest() != checksum:
            raise ValueError(f"Invalid checksum: {filename}")
        with tempfile.NamedTemporaryFile(dir=CACHE, delete=False) as tmp:
            tmp.write(data)
        Path(tmp.name).replace(rpm)
    with rpm.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != checksum:
            raise ValueError(f"Invalid checksum: {rpm}")
    return rpm


def extract(rpm, path, output):
    output.write_bytes(subprocess.check_output(["bsdtar", "xOf", rpm, "./usr/" + path]))
    if not output.stat().st_size:
        raise ValueError(f"Missing {path}")


def build(arch, compiler, output):
    CACHE.mkdir(exist_ok=True)
    output.mkdir(parents=True, exist_ok=True)
    clients, shared = [package(arch, name, digest)
                       for name, digest in zip(("systemd", "systemd-shared"), HASHES[arch])]
    for binary in ("systemctl", "journalctl", "systemd-notify"):
        extract(clients, "bin/" + binary, output / f"lib{binary}.so")
        (output / f"lib{binary}.so").chmod(0o755)
    assets = output.parent.parent / "assets"
    assets.mkdir(exist_ok=True)
    shutil.copyfile(HERE / "systemctl", assets / "systemctl")
    for rpm, license_name in ((clients, "LICENSE.GPL2"), (shared, "LICENSE.LGPL2.1")):
        extract(rpm, "share/licenses/systemd/" + license_name, assets / license_name)
    library = f"libsystemd-shared-{VERSION}.so"
    extract(shared, "lib64/systemd/" + library, output / library)
    subprocess.run([compiler, "-std=c++17", "-Wall", "-Wextra", "-Werror", "-O2", "-fPIE", "-pie",
                    "-Wl,-z,max-page-size=65536", "-Wl,--allow-shlib-undefined", *sorted(HERE.glob("*.cc")),
                    output / library, "-o", output / "libuser-manager.so"], check=True)


if __name__ == "__main__":
    build(sys.argv[1], sys.argv[2], Path(sys.argv[3]))
