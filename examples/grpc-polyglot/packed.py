"""Generate the Workshop clients from an unlocked model and test the actual distribution files."""
from pathlib import Path
import json
import os
import shutil
import subprocess
import sys
import tarfile
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[2]
EXAMPLE = Path("examples/grpc-polyglot")
DOCUMENTS = Path("eu/mihosoft/vmf/portable/documents")
BUILD = ROOT / "core/build"
sys.path.insert(0, str(ROOT / "python-runtime"))
from build_wheel import semver_to_pep440, verify_wheel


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
    shutil.copytree(packages / "nuget", root / "feed")
    config = root / "NuGet.Config"
    config.write_text("""<configuration>
  <packageSources><clear/><add key="packed" value="feed"/>
    <add key="public" value="https://api.nuget.org/v3/index.json"/></packageSources>
  <fallbackPackageFolders><clear/></fallbackPackageFolders>
  <packageSourceMapping>
    <packageSource key="packed"><package pattern="Mihosoft.Vmf.*"/></packageSource>
    <packageSource key="public"><package pattern="*"/></packageSource>
  </packageSourceMapping>
</configuration>""", encoding="utf-8")
    cache = root / "packages"
    env = dict(os.environ, NUGET_PACKAGES=str(cache), NUGET_FALLBACK_PACKAGES="", DOTNET_NOLOGO="1")
    prop = f"-p:VmfPackageVersion={version}"
    run("dotnet", "restore", "--configfile", config, prop, cwd=app, env=env)
    for library in ("Runtime", "Grpc"):
        name = f"Mihosoft.Vmf.{library}"
        restored, = (cache / name.lower()).glob("*/*.nupkg")
        if restored.read_bytes() != (packages / "nuget" / f"{name}.{version}.nupkg").read_bytes():
            raise RuntimeError(f"Unexpected NuGet artifact for {name}")
        with zipfile.ZipFile(packages / "nuget" / f"{name}.{version}.snupkg") as symbols:
            if symbols.testzip() or not any(p.endswith(f"/{name}.pdb") for p in symbols.namelist()):
                raise RuntimeError(f"Missing or corrupt symbols for {name}")
    run("dotnet", "build", "--no-restore", "-c", "Release", "--warnaserror", prop, cwd=app, env=env)


def node(root, packages, version, offline):
    (root / "package.json").write_text('{"private":true,"type":"module"}', encoding="utf-8")
    tarballs = []
    for library in ("runtime", "grpc"):
        tarball = packages / "npm" / f"mihosoft-vmf-{library}-{version}.tgz"
        with tarfile.open(tarball) as archive:
            meta = json.load(archive.extractfile("package/package.json"))
            if meta["name"] != f"@mihosoft/vmf-{library}" or meta["version"] != version:
                raise RuntimeError(f"Wrong npm identity in {tarball}")
            if library == "grpc" and meta["peerDependencies"]["@mihosoft/vmf-runtime"] != version:
                raise RuntimeError(f"Wrong VMF peer in {tarball}")
        tarballs.append(tarball)
    adapter = ROOT / "typescript-grpc"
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
    shutil.copytree(adapter / "examples", root / "typescript-grpc/examples")


def python(root, packages, version):
    wheels = []
    for library in ("runtime", "grpc"):
        wheel = packages / "pypi" / f"mihosoft_vmf_{library}-{semver_to_pep440(version)}-py3-none-any.whl"
        verify_wheel(wheel, version, grpc=library == "grpc")
        wheels.append(wheel)
    # grpcio is already installed in the isolated transport directory by installPythonGrpc.
    lib = root / "python"
    run(sys.executable, "-m", "pip", "install", "--no-index", "--no-deps", "--target", lib, *wheels)
    # Ignore all site-packages so a global VMF installation cannot mask a broken wheel.
    run(sys.executable, "-S", "-c",
        "import sys, vmf_runtime; sys.exit(vmf_runtime.__version__ != sys.argv[1])",
        semver_to_pep440(version), cwd=root, env=dict(os.environ, PYTHONPATH=str(lib)))
    shutil.copytree(ROOT / "python-grpc/examples", root / "python-grpc/examples")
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
        (root / "core/build/grpc").mkdir(parents=True)
        run(sys.executable, ROOT / EXAMPLE / "check.py", java, server, "--polyglot", cwd=root,
            env=dict(os.environ, PYTHONPATH=python_path, PYTHONNOUSERSITE="1"))
        print(f"Verified the six staged VMF runtime and gRPC packages for {version}.")


if __name__ == "__main__":
    main()
