import ctypes
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1] / "protocol"))
from wayland import download, generate

ndk, abi, output = sys.argv[1:]
arch = "aarch64" if abi == "arm64-v8a" else "x86_64"
tools = Path(ndk) / "toolchains/llvm/prebuilt/linux-x86_64/bin"
cc = tools / f"{arch}-linux-android29-clang"
work = Path(output)
assets = work / "assets"
lib = work / "lib" / abi
lib.mkdir(parents=True, exist_ok=True)
src = generate(work, assets, "server")
# Serialize a complete keymap so clients need no host include paths.
xkb = ctypes.CDLL("libxkbcommon.so.0")
xkb.xkb_context_new.restype = ctypes.c_void_p
xkb.xkb_keymap_new_from_names.restype = ctypes.c_void_p
xkb.xkb_keymap_get_as_string.restype = ctypes.c_char_p
ctx = ctypes.c_void_p(xkb.xkb_context_new(2))  # XKB_CONTEXT_NO_ENVIRONMENT_NAMES
names = (ctypes.c_char_p * 5)(b"evdev", b"pc105", b"us", None, None)
keymap = ctypes.c_void_p(xkb.xkb_keymap_new_from_names(ctx, names, 0))
if not keymap:
    raise RuntimeError("Install xkeyboard-config and libxkbcommon")
layout = xkb.xkb_keymap_get_as_string(keymap, 1).decode("ascii")
(src / "keymap.h").write_text("static const char layout[] = " + json.dumps(layout) + ";\n")
xkb.xkb_keymap_unref(keymap)
xkb.xkb_context_unref(ctx)
archive = download("https://github.com/libffi/libffi/releases/download/v3.4.8/libffi-3.4.8.tar.gz",
                   "bc9842a18898bfacb0ed1252c4febcc7e78fa139fd27fdc7a3e30d9d9356119b")
ffi = work / "libffi-3.4.8"
if not (ffi / "Makefile").exists():
    with tarfile.open(archive) as tar:
        tar.extractall(work, filter="data")
    env = dict(os.environ, CC=str(cc), AR=str(tools / "llvm-ar"), RANLIB=str(tools / "llvm-ranlib"),
               CFLAGS="-O2 -fPIC", CXX=str(cc) + "++")
    subprocess.run(["./configure", f"--host={arch}-linux-android", "--disable-shared", "--disable-docs",
                    "--disable-multi-os-directory", "--disable-builddir"], env=env, cwd=ffi, check=True)
shutil.copyfile(ffi / "LICENSE", assets / "libffi.LICENSE")
subprocess.run(["make", "-j4"], cwd=ffi, check=True)
(src.parent / "config.h").write_text("#define HAVE_ACCEPT4 1\n#define HAVE_MREMAP 1\n#define HAVE_STRNDUP 1\n#define HAVE_MEMFD_CREATE 1\n")
sources = ["connection", "wayland-util", "wayland-protocol", "wayland-os", "wayland-server", "wayland-shm",
           "event-loop", "xdg-shell-protocol", "xdg-decoration-protocol"]
subprocess.run([cc, "-std=gnu17", "-fPIC", "-fvisibility=hidden", "-shared", "-O2",
                "-Wall", "-Werror=implicit-function-declaration", "-I", src, "-I", src.parent, "-I", ffi / "include",
                *(src / (name + ".c") for name in sources), *sorted(HERE.glob("*.c")), ffi / ".libs/libffi.a",
                "-Wl,--no-undefined,-z,max-page-size=16384", "-landroid", "-llog", "-ldl", "-lm",
                "-o", lib / "libdisplay.so"], check=True)
