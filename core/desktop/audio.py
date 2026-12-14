"""Small Fedora PulseAudio server, clients and ALSA compatibility plugin."""

from pathlib import Path
import shutil
import subprocess
import tempfile

from wayland import download


LIBRARIES = """
libpulse.so.0 libpulse-simple.so.0 pulseaudio/libpulsecommon-17.0.so
pulseaudio/libpulsecore-17.0.so pulseaudio/modules/libprotocol-native.so
pulseaudio/modules/module-native-protocol-unix.so pulseaudio/modules/module-pipe-sink.so
pulseaudio/modules/module-pipe-source.so libasound.so.2 alsa-lib/libasound_module_pcm_pulse.so
alsa-lib/libasound_module_ctl_pulse.so libFLAC.so.14 libX11-xcb.so.1 libX11.so.6
libXau.so.6 libasyncns.so.0 libgomp.so.1 libgsm.so.1 libmp3lame.so.0 libmpg123.so.0
libogg.so.0 libopus.so.0 liborc-0.4.so.0 libsndfile.so.1 libsoxr.so.0 libspeexdsp.so.1
libtdb.so.1 libvorbis.so.0 libvorbisenc.so.2 libxcb.so.1
""".split()


def build_audio(arch, cc, lib, assets):
    here = Path(__file__).resolve().parent
    base = f"https://dl.fedoraproject.org/pub/fedora/linux/releases/44/Everything/{arch}/os/Packages"
    with tempfile.TemporaryDirectory() as tmp:
        for line in (here / "audio.sha256").read_text().splitlines():
            sha, name = line.split()
            if not name.endswith(f".{arch}.rpm"):
                continue
            rpm = download(f"{base}/{name[0].lower()}/{name}", sha)
            subprocess.run(["bsdtar", "xf", rpm, "-C", tmp, "./usr"], check=True)
        usr = Path(tmp) / "usr"
        shutil.copytree(usr / "share/licenses", assets / "audio-licenses", dirs_exist_ok=True)
        for binary in ("pulseaudio", "pacat", "pactl", "aplay"):
            shutil.copyfile(usr / "bin" / binary, lib / f"libaudio-{binary}.so")
        for path in LIBRARIES:
            shutil.copyfile(usr / "lib64" / path, lib / f"libaudio-{Path(path).name}.so")
        (assets / "audio-libraries").write_text(" ".join(Path(path).name for path in LIBRARIES))
        subprocess.run([cc, "-std=gnu17", "-O2", "-Wall", "-Wextra", "-Werror", "-fPIE", "-pie",
                        "-Wl,-z,max-page-size=65536", "-Wl,--allow-shlib-undefined", "-I", usr / "include",
                        here / "source-watch.c", usr / "lib64/libpulse.so.0", "-o", lib / "libsource-watch.so"],
                       check=True)
