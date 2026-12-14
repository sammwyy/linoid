"""Package the offline xterm.js renderer and its MIT license files."""

import base64
import hashlib
import io
from pathlib import Path
import sys
import tarfile
import urllib.request


def unpack(name, version, checksum, files):
    cache = Path(__file__).resolve().parents[2] / ".cache"
    cache.mkdir(exist_ok=True)
    path = cache / f"{name}-{version}.tgz"
    if not path.exists():
        url = f"https://registry.npmjs.org/@xterm/{name}/-/{path.name}"
        with urllib.request.urlopen(url, timeout=60) as response:
            data = response.read()
    else:
        data = path.read_bytes()
    if hashlib.sha512(data).digest() != base64.b64decode(checksum):
        raise ValueError(f"Invalid package: {name}")
    if not path.exists():
        path.write_bytes(data)
    with tarfile.open(fileobj=io.BytesIO(data)) as archive:
        for file in files:
            (output / Path(file).name).write_bytes(archive.extractfile("package/" + file).read())
        (output / f"{name}.LICENSE").write_bytes(archive.extractfile("package/LICENSE").read())


output = Path(sys.argv[1]) / "terminal"
output.mkdir(parents=True, exist_ok=True)
unpack("xterm", "5.5.0",
       "hqJHYaQb5OptNunnyAnkHyM8aCjZ1MEIDTQu1iIbbTD/xops91NB5yq1ZK/dC2JDbVWtF23zUtl9JE2NqwT87A==",
       ["lib/xterm.js", "css/xterm.css"])
unpack("addon-fit", "0.10.0",
       "UFYkDm4HUahf2lnEyHvio51TNGiLK66mqP2JoATy7hRZeXaGMRDr00JiSF7m63vR5WKATF605yEggJKsw0JpMQ==",
       ["lib/addon-fit.js"])
