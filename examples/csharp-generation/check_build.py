"""Verify the model-author and application workflows with separate, local-only NuGet caches."""
from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile


here = Path(__file__).resolve().parent
repo = here.parents[1]
workshop = here.parent / "csharp-workshop"
version, core = sys.argv[1], Path(sys.argv[2])
dotnet = Path(shutil.which("dotnet")).resolve()
start = "Generating VMF C# model"


def run(folder, env, *args, failure=None):
    # A JVM or compiler daemon may outlive dotnet and keep an inherited pipe open on Windows.
    with tempfile.TemporaryFile(dir=here / "build", mode="w+b") as output:
        result = subprocess.run([dotnet, *args], cwd=folder, env=env, stdout=output, stderr=subprocess.STDOUT)
        output.seek(0)
        log = output.read().decode("utf-8", errors="replace")
    if failure is None:
        if result.returncode or "CS2002" in log:
            raise RuntimeError(log)
    elif not result.returncode or failure not in log:
        raise RuntimeError(f"Expected failure containing {failure}:\n{log}")
    return log


def check(root):
    feed = root / "feed"
    feed.mkdir()
    runtime = f"Mihosoft.Vmf.Runtime.{version}.nupkg"
    tools = f"Mihosoft.Vmf.Generation.{version}.nupkg"
    shutil.copy2(core / "target-runtimes" / runtime, feed)
    shutil.copy2(core / "generation-tools" / tools, feed)
    # Reuse the dependencies that dotnet pack already restored for this runtime.
    assets = json.loads((repo / "targets/csharp/runtime/obj/project.assets.json").read_text(encoding="utf-8-sig"))
    for lib in assets["libraries"].values():
        if lib["type"] == "package":
            package = next(p for base in assets["packageFolders"]
                           for p in (Path(base) / lib["path"]).glob("*.nupkg"))
            shutil.copy2(package, feed)
    (root / "NuGet.Config").write_text("""<configuration>
      <packageSources><clear/><add key="local" value="feed"/></packageSources>
      <fallbackPackageFolders><clear/></fallbackPackageFolders>
    </configuration>""", encoding="utf-8")
    author = dict(os.environ, VmfGeneratorVersion=version, WorkshopVersion=version,
                  NUGET_PACKAGES=str(root / "packages"), DOTNET_NOLOGO="1",
                  NUGET_FALLBACK_PACKAGES="", DOTNET_CLI_UI_LANGUAGE="en-US")
    lib = root / "examples/csharp-generation/Workshop.Model"
    app = lib.parent / "Consumer"
    lib.mkdir(parents=True)
    app.mkdir()
    shutil.copy2(here / "Workshop.Model/Workshop.Model.csproj", lib)
    shutil.copy2(here / "Consumer/Consumer.csproj", app)
    shutil.copy2(here / "Consumer/Program.cs", app)
    java = root / "examples/csharp-workshop"
    shutil.copytree(workshop / "src", java / "src")
    shutil.copy2(workshop / "README.md", java)
    shutil.copytree(repo / "gradle/wrapper", root / "gradle/wrapper")
    for script in ("gradlew", "gradlew.bat"):
        shutil.copy2(repo / script, root)
    # Only touch our private copy of the declarations.
    extra = next(java.rglob("Workshop.java")).with_name("Extra.java")
    decl = "package eu.mihosoft.vmf.example.workshops.vmfmodel; interface Extra { String getLabel(); }"

    def build(*options, generate=True, config="Debug"):
        output = run(lib, author, "build", "-c", config, *options)
        if output.count(start) != int(generate):
            raise RuntimeError(f"Unexpected generation count:\n{output}")
        model, = (lib / "obj" / config / "net10.0/vmf/generated").rglob("Model.g.cs")
        return model.read_text(encoding="utf-8-sig")

    build()
    build("--no-restore", generate=False)
    # A stale file from a previous build is not the expected compiler input.
    model, = (lib / "obj/Debug/net10.0/vmf/generated").rglob("Model.g.cs")
    stale = model.rename(model.with_name("Obsolete.cs"))
    build("--no-restore")
    assert not stale.exists()
    extra.write_text(decl, encoding="utf-8")
    assert "class Extra" in build("--no-restore")
    extra.write_text(decl.replace("getLabel", "getCaption"), encoding="utf-8")
    assert "Caption" in build("--no-restore")
    extra = extra.rename(extra.with_name("Renamed.java"))
    build("--no-restore")
    assert "class Extra" not in build("--no-restore", f"-p:VmfModelExclude={extra}")
    assert "class Extra" in build("--no-restore")
    extra.unlink()
    assert "class Extra" not in build("--no-restore")
    build("--no-restore", "-p:VmfGeneratorRevision=next")
    run(lib, author, "build", "--no-restore", "-p:VmfGeneratorVersion=0.1.0", failure="Pin VmfGeneratorVersion")
    run(lib, author, "build", "--no-restore", "-p:VmfGradleWrapper=missing", failure="Missing Gradle wrapper")
    extra.write_text("invalid model", encoding="utf-8")
    run(lib, author, "build", "--no-restore", failure="VMF generation failed")
    extra.unlink()
    build("--no-restore")
    run(lib, author, "clean")
    assert not list((lib / "obj").rglob("Model.g.cs"))
    design = run(lib, author, "msbuild", "-t:VmfCompileModel", "-p:DesignTimeBuild=true")
    assert start not in design
    with ThreadPoolExecutor(max_workers=2) as pool:
        futures = [pool.submit(build, "--no-restore", config=c) for c in ("Debug", "Release")]
        for future in futures:
            future.result()
    build("--no-restore", "-t:Rebuild")
    print("Incremental generation, invalid inputs, design time and parallel configurations passed.")

    source = workshop / "build/snapshots/java/workshops.json"
    run(app, author, "run", "-p:UseProject=true", "--", str(source), str(root / "project.json"))
    run(lib, author, "pack", "-c", "Release", "--no-restore", "-o", str(feed))
    with zipfile.ZipFile(feed / f"Example.Workshop.Model.{version}.nupkg") as package:
        assert not any(n.endswith((".java", ".gradle", ".targets", ".props", ".cs")) for n in package.namelist())
        assert b"Mihosoft.Vmf.Generation" not in package.read("Example.Workshop.Model.nuspec")

    # Only the .NET SDK, model package, runtime and its dependencies are available here.
    (feed / tools).unlink()
    client = root / "client"
    client.mkdir()
    for name in ("Consumer.csproj", "Program.cs"):
        shutil.copy2(app / name, client)
    paths = [dotnet.parent]
    if os.name == "nt":
        paths.append(Path(os.environ["SystemRoot"]) / "System32")
    isolated = dict(author, NUGET_PACKAGES=str(client / "cache"), PATH=os.pathsep.join(map(str, paths)))
    for key in ("JAVA_HOME", "JDK_HOME", "GRADLE_HOME", "GRADLE_USER_HOME"):
        isolated.pop(key, None)
    isolated.pop("VmfGeneratorVersion")
    assert all(not shutil.which(name, path=isolated["PATH"]) for name in ("java", "javac", "gradle"))
    run(client, isolated, "restore", "--no-http-cache")
    run(client, isolated, "build", "--no-restore", "-c", "Release")
    assert "mihosoft.vmf.generation" not in (client / "obj/project.assets.json").read_text().lower()
    print(run(client, isolated, "run", "--no-build", "-c", "Release", "--",
              str(source), str(here / "build/workshops.json")))


(here / "build").mkdir(exist_ok=True)
with tempfile.TemporaryDirectory(dir=here / "build", prefix="vmf ") as temp:
    check(Path(temp))
