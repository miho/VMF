"""Generate the Workshop clients from an unlocked model and test the actual distribution files."""
from pathlib import Path
import json
import os
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[3]
EXAMPLE = Path("advanced/grpc/workshop")
DOCUMENTS = Path("eu/mihosoft/vmf/portable/documents")
BUILD = ROOT / "core/build"
sys.path.insert(0, str(ROOT / "targets/python/runtime"))
sys.path.insert(0, str(ROOT / "scripts"))
from build_wheel import semver_to_pep440, verify_wheel
from verify_target_packages import build_dotnet_consumer, verify_npm


def run(*command, **kwargs):
    subprocess.run(command, check=True, timeout=240, **kwargs)


def generate(root, java, generator):
    # The server uses the checked-in lock. Start the consumers with only the declarations.
    src = root / "model" / DOCUMENTS / "vmfmodel/Documents.java"
    src.parent.mkdir(parents=True)
    shutil.copyfile(ROOT / "conformance/portable/models" / DOCUMENTS / "vmfmodel/Documents.java", src)
    cli = [java, "-cp", generator, "eu.mihosoft.vmf.cli.GenerateModel"]
    run(*cli, "--update-wire-lock", src)
    lock = src.with_name("vmf-wire.lock")
    if not lock.is_file():
        raise RuntimeError("The generator did not create a wire lock")
    for language in ("csharp", "typescript", "python"):
        run(*cli, language, root / "conformance/portable/build/generated" / language, "--wire-lock", lock, src)


def dotnet(root, packages, version):
    app = root / EXAMPLE / "csharp"
    app.mkdir(parents=True)
    source = ROOT / EXAMPLE / "csharp"
    for path in [source / "Workshop.csproj", *source.glob("*.cs")]:
        shutil.copyfile(path, app / path.name)
    build_dotnet_consumer(root, app, version, packages / "nuget", {"Grpc": packages / "nuget"})


def node(root, packages, version, offline):
    (root / "package.json").write_text('{"private":true,"type":"module"}', encoding="utf-8")
    tarballs = []
    for library in ("runtime", "grpc"):
        tarball = packages / "npm" / f"mihosoft-vmf-{library}-{version}.tgz"
        verify_npm(tarball, library, version)
        tarballs.append(tarball)
    adapter = ROOT / "advanced/grpc/typescript"
    lock = json.loads((adapter / "package-lock.json").read_text(encoding="utf-8"))["packages"]
    # Match the tested grpc-js and Node types, including on an offline run after npm ci.
    peers = [name + "@" + lock["node_modules/" + name]["version"] for name in ("@grpc/grpc-js", "@types/node")]
    npm = "npm.cmd" if os.name == "nt" else "npm"
    run(npm, "install", "--no-save", "--ignore-scripts", "--no-audit", "--no-fund",
        *(["--offline"] if offline else []), *tarballs, *peers, cwd=root)
    generated = root / "conformance/portable/build/generated/typescript"
    run("node", adapter / "node_modules/typescript/bin/tsc", "--strict", "--target", "ES2022",
        "--module", "NodeNext", "--rootDir", generated,
        "--outDir", root / "conformance/portable/typescript/build/js/build/generated",
        generated / DOCUMENTS / "model.g.ts", cwd=root)
    shutil.copytree(adapter / "examples", root / "advanced/grpc/typescript/examples")


def python(root, packages, version):
    wheels = []
    for library in ("runtime", "grpc"):
        wheel = packages / "pypi" / f"mihosoft_vmf_{library}-{semver_to_pep440(version)}-py3-none-any.whl"
        verify_wheel(wheel, version, library=library)
        wheels.append(wheel)
    # grpcio is already installed in the isolated transport directory by installPythonGrpc.
    lib = root / "python"
    run(sys.executable, "-m", "pip", "install", "--no-index", "--no-deps", "--target", lib, *wheels)
    # Ignore all site-packages so a global VMF installation cannot mask a broken wheel.
    run(sys.executable, "-S", "-c",
        "import sys, vmf_runtime; sys.exit(vmf_runtime.__version__ != sys.argv[1])",
        semver_to_pep440(version), cwd=root, env=dict(os.environ, PYTHONPATH=str(lib)))
    shutil.copytree(ROOT / "advanced/grpc/python/examples", root / "advanced/grpc/python/examples")
    return os.pathsep.join(map(str, (lib, root / "conformance/portable/build/generated/python", BUILD / "grpc/python")))


def main():
    directory, version, java, generator, server = sys.argv[1:6]
    packages = Path(directory)
    with tempfile.TemporaryDirectory(dir=BUILD / "grpc") as temp:
        root = Path(temp)
        generate(root, java, generator)
        dotnet(root, packages, version)
        node(root, packages, version, "--offline" in sys.argv)
        python_path = python(root, packages, version)
        run(sys.executable, ROOT / EXAMPLE / "check.py", java, server, "--polyglot", cwd=root,
            env=dict(os.environ, PYTHONPATH=python_path, PYTHONNOUSERSITE="1"))
        print(f"Verified Workshop with staged Maven artifacts and the six NuGet, npm and PyPI packages for {version}.")


if __name__ == "__main__":
    main()
