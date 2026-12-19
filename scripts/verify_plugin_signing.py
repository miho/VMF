"""Rehearse the Central scripts' mixed Gradle invocation in file repositories only."""

import os
from pathlib import Path
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
LOCAL = ":gradle-plugin:publishToMavenLocal"
STAGE = ":gradle-plugin:publishAllPublicationsToBuildDirRepository"


def verify(work: Path) -> None:
    gpg = shutil.which("gpg")
    if not gpg:
        raise SystemExit("Install GnuPG 2.2+ and put gpg on PATH")
    home = work / "gnupg"
    home.mkdir(mode=0o700)

    def run_gpg(*args: str) -> bytes:
        return subprocess.check_output([gpg, "--homedir", home.name, "--batch", *args], cwd=work)

    # Keep both the signing outputs and Maven local separate from the developer's build.
    init = work / "isolate.gradle"
    init.write_text("""beforeProject { p ->
    if (p.path == ':gradle-plugin') p.layout.buildDirectory.set(new File(System.getProperty('test.build')))
}
""", encoding="utf-8")
    wrapper = [str(ROOT / "gradlew.bat")] if os.name == "nt" else ["sh", "./gradlew"]

    def build(name: str, *tasks: str, sign: bool) -> Path:
        dest = work / name
        subprocess.run([*wrapper, "--console=plain", "--warning-mode=fail", "-I", str(init),
                        f"-Dtest.build={dest}", f"-Dmaven.repo.local={dest / 'local'}",
                        f"-Psigning.keyId={key_id if sign else ''}",
                        f"-Psigning.secretKeyRingFile={ring if sign else ''}",
                        f"-Psigning.password={password if sign else ''}", *tasks], cwd=ROOT, check=True)
        return dest

    password = "disposable-fixture"
    unlock = ["--pinentry-mode", "loopback", "--passphrase", password]
    ring = work / "fixture.gpg"
    try:
        run_gpg(*unlock, "--quick-generate-key", "VMF test <signing@example.invalid>", "rsa2048", "sign", "1d")
        listings = run_gpg("--with-colons", "--list-secret-keys").decode().splitlines()
        key_id = next(line.split(":")[4][-8:] for line in listings if line.startswith("sec:"))
        ring.write_bytes(run_gpg(*unlock, "--export-secret-keys", key_id))
        repo = build("mixed", LOCAL, STAGE, sign=True) / "artifacts/eu/mihosoft/vmf"
        # Derive the timestamped snapshot filenames from the corresponding POMs.
        plugin, = (repo / "vmf-gradle-plugin").rglob("*.pom")
        marker, = (repo / "eu.mihosoft.vmf.gradle.plugin").rglob("*.pom")
        jars = [plugin.with_name(plugin.stem + suffix) for suffix in (".jar", "-sources.jar", "-javadoc.jar")]
        for artifact in (plugin, marker, *jars):
            path = artifact.relative_to(work).as_posix()
            run_gpg("--verify", path + ".asc", path)
        for dest in (build("local", LOCAL, sign=True), build("unsigned", LOCAL, STAGE, sign=False)):
            if any(dest.rglob("*.asc")):
                raise RuntimeError(f"Unexpected signature in {dest}")
    finally:
        subprocess.run([str(Path(gpg).with_name("gpgconf")), "--homedir", home.name, "--kill", "gpg-agent"],
                       cwd=work, check=False)
    print("Verified plugin and marker signatures, local-only publishing and unsigned staging.")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="vmf-signing-") as directory:
        verify(Path(directory))
