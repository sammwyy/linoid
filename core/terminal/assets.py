"""Package the offline xterm.js renderer and its MIT license files."""

import base64
import hashlib
import io
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
import urllib.request


def archive(scope, name, version, checksum):
    cache = Path(__file__).resolve().parents[2] / ".cache"
    cache.mkdir(exist_ok=True)
    path = cache / f"{name}-{version}.tgz"
    if not path.exists():
        url = f"https://registry.npmjs.org/@{scope}/{name}/-/{path.name}"
        with urllib.request.urlopen(url, timeout=60) as response:
            data = response.read()
    else:
        data = path.read_bytes()
    if hashlib.sha512(data).digest() != base64.b64decode(checksum):
        raise ValueError(f"Invalid package: {name}")
    if not path.exists():
        path.write_bytes(data)
    return tarfile.open(fileobj=io.BytesIO(data))


def unpack(name, version, checksum, files):
    with archive("xterm", name, version, checksum) as package:
        for file in files:
            (output / Path(file).name).write_bytes(package.extractfile("package/" + file).read())
        (output / f"{name}.LICENSE").write_bytes(package.extractfile("package/LICENSE").read())


output = Path(sys.argv[1]) / "terminal"
output.mkdir(parents=True, exist_ok=True)
unpack("xterm", "5.5.0",
       "hqJHYaQb5OptNunnyAnkHyM8aCjZ1MEIDTQu1iIbbTD/xops91NB5yq1ZK/dC2JDbVWtF23zUtl9JE2NqwT87A==",
       ["lib/xterm.js", "css/xterm.css"])
unpack("addon-fit", "0.10.0",
       "UFYkDm4HUahf2lnEyHvio51TNGiLK66mqP2JoATy7hRZeXaGMRDr00JiSF7m63vR5WKATF605yEggJKsw0JpMQ==",
       ["lib/addon-fit.js"])

# Android 10's stock WebView 74 predates optional chaining and nullish coalescing.
with archive("esbuild", "linux-x64", "0.25.12",
             "uqZMTLr/zR/ed4jIGnwSLkaHmPjOjJvnm6TVVitAa08SLS9Z0VM8wIRx7gWbJB5/J54YuIMInDquWyYvQLZkgw==") as package:
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        compiler = Path(tmp).resolve() / "esbuild"
        compiler.write_bytes(package.extractfile("package/bin/esbuild").read())
        compiler.chmod(0o700)
        script = output / "xterm.js"
        script.write_bytes(subprocess.check_output(
            [compiler, "--target=chrome74", "--minify-whitespace"], input=script.read_bytes()))
