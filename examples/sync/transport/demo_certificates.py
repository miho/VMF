"""Generate one-day, local test credentials. Never use these for a deployed service."""

import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile


def create(directory: Path, writers: tuple[str, ...] = ("alice", "bob")) -> None:
    directory.mkdir(mode=0o700)

    def openssl(*args) -> None:
        result = subprocess.run(["openssl", *args], capture_output=True, timeout=30)
        if result.returncode:
            raise RuntimeError(result.stderr.decode(errors="replace"))

    with tempfile.TemporaryDirectory(dir=directory) as work:
        ca = Path(work) / "ca.pem"
        key = Path(work) / "ca.key"
        request = Path(work) / "request.pem"
        extensions = Path(work) / "extensions.cnf"
        generate = ["req", "-newkey", "rsa:2048", "-nodes", "-batch"]
        openssl(*generate, "-x509", "-days", "1", "-subj", "/CN=VMF loopback test CA",
                "-addext", "basicConstraints=critical,CA:TRUE", "-addext", "keyUsage=critical,keyCertSign,cRLSign",
                "-keyout", key, "-out", ca)
        for serial, name in enumerate(("server", *writers), 1):
            folder = directory / name
            folder.mkdir(mode=0o700)
            shutil.copyfile(ca, folder / "ca.pem")
            role = "server" if name == "server" else "client"
            san = "DNS:localhost" if role == "server" else f"URI:urn:vmf:writer:{name}"
            extensions.write_text(f"subjectAltName={san}\nextendedKeyUsage={role}Auth\n"
                                  "basicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature\n",
                                  encoding="ascii")
            openssl(*generate, "-subj", f"/CN=VMF {role}", "-keyout", folder / f"{role}.key", "-out", request)
            openssl("x509", "-req", "-in", request, "-days", "1", "-CA", ca, "-CAkey", key,
                    "-set_serial", str(serial), "-extfile", extensions, "-out", folder / f"{role}.pem")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="New private directory for the server, alice and bob")
    create(parser.parse_args().directory)
