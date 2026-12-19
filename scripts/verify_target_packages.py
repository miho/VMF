"""Verify the actual VMF packages used by the gRPC and Sync example consumers."""

import json
import os
import shutil
import subprocess
import tarfile
import zipfile


def verify_npm(tarball, library, version):
    with tarfile.open(tarball) as archive:
        meta = json.load(archive.extractfile("package/package.json"))
    if meta["name"] != f"@mihosoft/vmf-{library}" or meta["version"] != version:
        raise RuntimeError(f"Wrong npm identity in {tarball}")
    if library != "runtime" and meta["peerDependencies"]["@mihosoft/vmf-runtime"] != version:
        raise RuntimeError(f"Wrong VMF peer in {tarball}")
    if meta["repository"]["url"] != "https://github.com/miho/VMF.git":
        raise RuntimeError(f"Wrong publishing repository in {tarball}")


def build_dotnet_consumer(root, app, version, runtime_dir, libraries, *, native=False):
    """Allow only the selected runtime and libraries in the local feed, even after repeated builds."""
    feed = root / "feed"
    feed.mkdir()
    packages = {"Mihosoft.Vmf.Runtime": runtime_dir}
    packages.update({f"Mihosoft.Vmf.{name}": directory for name, directory in libraries.items()})
    for name, directory in packages.items():
        shutil.copyfile(directory / f"{name}.{version}.nupkg", feed / f"{name}.{version}.nupkg")
        with zipfile.ZipFile(directory / f"{name}.{version}.snupkg") as symbols:
            if symbols.testzip() or not any(p.endswith(f"/{name}.pdb") for p in symbols.namelist()):
                raise RuntimeError(f"Missing or corrupt symbols for {name}")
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
    cache = root / "nuget-cache"
    env = dict(os.environ, NUGET_PACKAGES=str(cache), NUGET_FALLBACK_PACKAGES="", DOTNET_NOLOGO="1")
    prop = f"-p:VmfPackageVersion={version}"
    if native:
        # A reusable MSBuild worker can keep ILCompiler.Build.Tasks.dll locked in the temporary feed.
        tools = ["-p:IlcUseEnvironmentalTools=true"] if os.name == "nt" and os.getenv("VCToolsInstallDir") else []
        subprocess.run(["dotnet", "publish", "-c", "Release", "--nologo", "--disable-build-servers", "-nr:false",
                        "-o", root / "native", prop, *tools,
                        f"-p:RestoreConfigFile={config}", "-p:PublishAot=true", "-p:EnableAotAnalyzer=true",
                        "-p:EnableTrimAnalyzer=true", "-p:TrimmerSingleWarn=false", "-p:ILLinkTreatWarningsAsErrors=true",
                        "-p:IlcTreatWarningsAsErrors=true", "-p:TreatWarningsAsErrors=true"],
                       cwd=app, env=env, check=True, timeout=600)
    else:
        subprocess.run(["dotnet", "restore", "--configfile", config, prop], cwd=app, env=env, check=True, timeout=240)
    for name, directory in packages.items():
        restored, = (cache / name.lower()).glob("*/*.nupkg")
        if restored.read_bytes() != (directory / f"{name}.{version}.nupkg").read_bytes():
            raise RuntimeError(f"Unexpected NuGet artifact for {name}")
    if not native:
        subprocess.run(["dotnet", "build", "--no-restore", "-c", "Release", "--warnaserror", prop],
                       cwd=app, env=env, check=True, timeout=240)
