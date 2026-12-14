"""Fedora 44 session bus and a native Linux Wayland client, not Android UI."""

from pathlib import Path
import subprocess
import sys
import tempfile

from PIL import Image, ImageDraw

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1] / "protocol"))
from wayland import download, generate
from audio import build_audio

arch, cc, target, abi = sys.argv[1:]
output = Path(target)
lib = output / "lib" / abi
lib.mkdir(parents=True, exist_ok=True)
assets = output / "assets"
src = generate(output, assets, "client")
build_audio(arch, cc, lib, assets)

# GTK 3 aborts if it cannot decode even its fallback icon. Fedora's image
# decoder needs a nested namespace; embed pixels for trusted window controls
# at build time instead of relaxing the decoder sandbox on Android.
with tempfile.TemporaryDirectory() as tmp:
    theme = Path(tmp)
    icons = theme / "16x16/ui"
    icons.mkdir(parents=True)
    index = ("[Icon Theme]\nName=Adwaita\nComment=Linoid window controls\n"
             "Directories=16x16/ui\n[16x16/ui]\nSize=16\nType=Fixed\nContext=UI\n")
    (theme / "index.theme").write_text(index)
    strokes = {
        "window-close": [[(3, 3), (12, 12)], [(12, 3), (3, 12)]],
        "window-minimize": [[(2, 12), (13, 12)]],
        "window-maximize": [[(2, 2), (13, 2), (13, 13), (2, 13), (2, 2)]],
        "window-restore": [[(2, 5), (10, 5), (10, 13), (2, 13), (2, 5)], [(5, 4), (5, 2), (13, 2), (13, 10), (11, 10)]],
        "image-missing": [[(1, 2), (14, 2), (14, 13), (1, 13), (1, 2)], [(2, 11), (6, 7), (9, 10), (12, 8), (14, 10)]],
        "application-x-executable": [[(1, 2), (14, 2), (14, 13), (1, 13), (1, 2)], [(2, 5), (13, 5)]],
    }
    for name, lines in strokes.items():
        image = Image.new("RGBA", (16, 16))
        for line in lines:
            ImageDraw.Draw(image).line(line, fill="#343a40", width=2)
        for suffix in ("", "-symbolic"):
            image.save(icons / f"{name}{suffix}.png")
    subprocess.run(["gtk-update-icon-cache", "--include-image-data", "-f", theme], check=True)
    (assets / "index.theme").write_text(index)
    (assets / "icon-theme.cache").write_bytes((theme / "icon-theme.cache").read_bytes())

packages = [
    ("libwayland-client", "1.24.0-3.fc44", "lib64/libwayland-client.so.0.24.0", "libwayland-client.so",
     "3bdca4766964b46e87d8201dfe999e21e14c1a85ba801be0d49e91ba857dd558",
     "72ef68ea3fa598aae7ae4e0d020d4f3c45464a95eceb937f89d0879ac3bfc479"),
    ("dbus-daemon", "1.16.2-1.fc44", "bin/dbus-daemon", "libdbus-daemon.so",
     "898d05b54bf4e76ea77ed2294f5f92aa1b4c998e2271c5638ee69b2f8534b059",
     "1b5671b58f987ff8dde9b88840ef9163905abf91135f10689099bb6df3148289"),
    ("dbus-libs", "1.16.2-1.fc44", "lib64/libdbus-1.so.3.38.3", "libdbus.so",
     "efd62f2d1dc00b6c5c61a57d2d6cdd7d919dcdb825f583d883a2c557ebb79e87",
     "7feb93ce981ee35dc4a2d7f960a1077bf7656bc439335ff49bf51dfa0ddbd236"),
    ("expat", "2.7.3-2.fc44", "lib64/libexpat.so.1.11.1", "libexpat.so",
     "ee6d8facf6287cd5b274de72a98ba7a28b3aecd28e2268dd7829a7809dca9b94",
     "ff5544dbe56e48b95d6f8bc39dc35b624fc39e1dfe70c486a225ef7c5fdfa211"),
]
for name, version, path, dest, arm, x86 in packages:
    base = f"https://dl.fedoraproject.org/pub/fedora/linux/releases/44/Everything/{arch}/os/Packages"
    rpm = download(f"{base}/{name[0]}/{name}-{version}.{arch}.rpm", arm if arch == "aarch64" else x86)
    for member, file in [(path, lib / dest), (f"share/licenses/{name}/COPYING", assets / f"{name}.LICENSE")]:
        file.write_bytes(subprocess.check_output(["bsdtar", "xOf", rpm, "./usr/" + member]))
        if not file.stat().st_size:
            raise ValueError(member)

subprocess.run([cc, "-std=gnu17", "-O2", "-Wall", "-Wextra", "-Werror", "-fPIE", "-pie",
                "-Wl,-z,max-page-size=65536", "-Wl,--allow-shlib-undefined", "-I", src,
                HERE / "window.c", src / "xdg-shell-protocol.c", src / "xdg-decoration-protocol.c", lib / "libwayland-client.so",
                "-o", lib / "liblinoid-window.so"], check=True)
