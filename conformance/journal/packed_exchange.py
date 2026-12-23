"""Verify the runtime-only feed and run the four-language journal checks in isolation."""

import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / "targets/python/runtime"))
sys.path.insert(0, str(ROOT / "scripts"))
from build_wheel import semver_to_pep440, verify_wheel
from verify_target_packages import verify_npm


def verify_feed(staged, version):
    tarball = staged / "npm" / f"mihosoft-vmf-runtime-{version}.tgz"
    wheel = staged / "pypi" / f"mihosoft_vmf_runtime-{semver_to_pep440(version)}-py3-none-any.whl"
    nuget = staged / "nuget" / f"Mihosoft.Vmf.Runtime.{version}.nupkg"
    symbols = nuget.with_suffix(".snupkg")
    expected = {tarball, wheel, nuget, symbols}
    actual = {p for p in staged.rglob("*") if p.is_file()}
    if expected != actual:
        raise RuntimeError(f"Unexpected runtime staging contents: {actual ^ expected}")
    # verifyPackedCSharpRuntime separately installs and runs this exact NuGet package.
    if nuget.read_bytes() != (staged.parent / "target-runtimes" / nuget.name).read_bytes():
        raise RuntimeError("The staged NuGet runtime differs from the tested package")
    with zipfile.ZipFile(symbols) as archive:
        if archive.testzip() or not any(p.endswith("/Mihosoft.Vmf.Runtime.pdb") for p in archive.namelist()):
            raise RuntimeError(f"Missing or corrupt symbols in {symbols}")
    verify_npm(tarball, "runtime", version)
    verify_wheel(wheel, version, library="runtime")
    return tarball, wheel


def main():
    staged, version, java, *options = sys.argv[1:]
    tarball, wheel = verify_feed(Path(staged), version)
    generated = ROOT / "examples/journal-interop/build/generated"
    fixtures = ROOT / "conformance/build/journal"
    models = [generated, fixtures / "scalars", fixtures / "stock"]
    with tempfile.TemporaryDirectory(prefix="vmf-journal-") as work:
        directory = Path(work).resolve()
        env = dict(os.environ, PYTHONPATH=os.pathsep.join(map(str, [
            directory / "python", *(model / "python" for model in models)])))
        env.pop("NODE_PATH", None)
        env.pop("CLASSPATH", None)

        def run(*cmd):
            subprocess.run(cmd, cwd=directory, env=env, check=True, timeout=180)

        (directory / "package.json").write_text('{"private":true,"type":"module"}', encoding="utf-8")
        run("npm.cmd" if os.name == "nt" else "npm", "install", "--offline", "--ignore-scripts",
            "--no-audit", "--no-fund", tarball)
        run(sys.executable, "-m", "pip", "install", "--no-index", "--no-deps", "--no-compile",
            "--target", directory / "python", wheel)
        for model in models:
            shutil.copytree(model / "typescript", directory / "src", dirs_exist_ok=True)
        for worker in ("journal-worker.mjs", "stock-worker.mjs"):
            shutil.copy(HERE / worker, directory)
        tsc = ROOT / "conformance/portable/typescript/node_modules/typescript/bin/tsc"
        run("node", tsc, "--module", "NodeNext", "--strict", "--target", "ES2022", "--rootDir", "src",
            "--outDir", "js", *sorted((directory / "src").rglob("*.ts")))
        editor = ROOT / "test-suite/src/performance/editor/run.py"
        if options == ["measure"]:
            run(sys.executable, "-sS", editor, java)
        else:
            run(sys.executable, "-sS", HERE / "exchange.py", java)
            run(sys.executable, "-sS", HERE / "verification/check.py", java)
            run(sys.executable, "-sS", editor, java, "--check")


if __name__ == "__main__":
    main()
