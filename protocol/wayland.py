"""Pinned Wayland headers and xdg-shell protocol shared by both builds."""

import hashlib
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request

CACHE = Path(__file__).resolve().parents[1] / ".cache/graphics"


def download(url, sha):
    CACHE.mkdir(parents=True, exist_ok=True)
    path = CACHE / url.split("/")[-1]
    if not path.exists():
        with urllib.request.urlopen(url, timeout=90) as response, tempfile.NamedTemporaryFile(dir=CACHE, delete=False) as tmp:
            shutil.copyfileobj(response, tmp)
        Path(tmp.name).replace(path)
    if hashlib.sha256(path.read_bytes()).hexdigest() != sha:
        raise ValueError(f"Invalid checksum: {path.name}")
    return path


def generate(work, assets, side):
    assets.mkdir(parents=True, exist_ok=True)
    for name, version, sha in [
            ("wayland", "1.24.0", "82892487a01ad67b334eca83b54317a7c86a03a89cfadacfef5211f11a5d0536"),
            ("wayland-protocols", "1.45", "4d2b2a9e3e099d017dc8107bf1c334d27bb87d9e4aff19a0c8d856d17cd41ef0")]:
        url = f"https://gitlab.freedesktop.org/wayland/{name}/-/releases/{version}/downloads/{name}-{version}.tar.xz"
        with tarfile.open(download(url, sha)) as archive:
            archive.extractall(work, filter="data")
        shutil.copyfile(work / f"{name}-{version}/COPYING", assets / f"{name}.LICENSE")
    src = work / "wayland-1.24.0/src"
    version = (src / "wayland-version.h.in").read_text()
    for suffix, value in [("_MAJOR", "1"), ("_MINOR", "24"), ("_MICRO", "0"), ("", "1.24.0")]:
        version = version.replace(f"@WAYLAND_VERSION{suffix}@", value)
    (src / "wayland-version.h").write_text(version)
    protocols = work / "wayland-protocols-1.45"
    for name, xml in [("wayland", src.parent / "protocol/wayland.xml"),
                      ("xdg-shell", protocols / "stable/xdg-shell/xdg-shell.xml"),
                      ("xdg-decoration", protocols / "unstable/xdg-decoration/xdg-decoration-unstable-v1.xml")]:
        subprocess.run(["wayland-scanner", side + "-header", xml, src / f"{name}-{side}-protocol.h"], check=True)
        if name != "wayland" or side == "server":
            subprocess.run(["wayland-scanner", "private-code", xml, src / f"{name}-protocol.c"], check=True)
    return src
