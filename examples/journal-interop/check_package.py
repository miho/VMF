"""Build the consumer in a fresh directory, without access to VMF through project references."""
from pathlib import Path
import os
import shutil
import subprocess
import sys
import tempfile


def build(source, destination, version, package=None):
    wire = package is not None or version not in ("0.5.0-preview.1", "0.5.0-preview.2")
    with tempfile.TemporaryDirectory(dir=source.parent) as temp:
        root = Path(temp)
        app = root / "consumer"
        shutil.copytree(source / "csharp", app)
        cache = root / "packages"
        env = dict(os.environ, NUGET_PACKAGES=str(cache), NUGET_HTTP_CACHE_PATH=str(root / "http"),
                   NUGET_FALLBACK_PACKAGES="", DOTNET_NOLOGO="1")
        local = mapping = ""
        if package:
            # Give this feed exactly one VMF package. Transitive dependencies still come from nuget.org.
            (root / "feed").mkdir()
            shutil.copy2(package, root / "feed")
            local = '<add key="packed" value="feed"/>'
            mapping = '<packageSource key="packed"><package pattern="Mihosoft.Vmf.Runtime"/></packageSource>'
        config = root / "NuGet.Config"
        config.write_text(f"""<configuration>
  <packageSources><clear/>{local}<add key="public" value="https://api.nuget.org/v3/index.json"/></packageSources>
  <fallbackPackageFolders><clear/></fallbackPackageFolders>
  <packageSourceMapping>{mapping}<packageSource key="public"><package pattern="*"/></packageSource></packageSourceMapping>
</configuration>""", encoding="utf-8")
        props = [f"-p:RuntimeVersion={version}", f"-p:WireKeys={str(wire).lower()}"]
        # Earlier published runtimes predate the optional descriptor types.
        if package is None and (version == "0.5.0" or version.startswith("0.5.0-")):
            props.append("-p:LegacyRuntime=true")
        subprocess.run(["dotnet", "restore", "--no-http-cache", "--configfile", str(config), *props],
                       cwd=app, env=env, check=True)
        if package:
            restored, = (cache / "mihosoft.vmf.runtime").glob("*/*.nupkg")
            if restored.read_bytes() != package.read_bytes():
                raise RuntimeError("The restored VMF runtime differs from the packed artifact")
        demo = root / "demo"
        shutil.copytree(source, demo, ignore=shutil.ignore_patterns("csharp"))
        subprocess.run(["dotnet", "publish", "-c", "Release", "--no-restore", "-o", str(demo / "csharp"), *props],
                       cwd=app, env=env, check=True)
        (demo / "version.txt").write_text(version, encoding="utf-8")
        options = [] if wire else ["--model-only"]
        subprocess.run([sys.executable, "interop.py", *options], cwd=demo, check=True)
        shutil.copytree(demo, destination, dirs_exist_ok=True)


if __name__ == "__main__":
    build(Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3], Path(sys.argv[4]) if len(sys.argv) > 4 else None)
