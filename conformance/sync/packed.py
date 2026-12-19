"""Exercise the staged .NET, TypeScript and Python Sync packages away from their source trees."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

root = Path(__file__).resolve().parents[2]
demo = root / "examples/sync"
build = demo / "build"
generated = build / "local"
tsc = root / "conformance/portable/typescript/node_modules/typescript/bin/tsc"
sys.path.insert(0, str(root / "targets/python/runtime"))
sys.path.insert(0, str(root / "scripts"))
from build_wheel import semver_to_pep440, verify_wheel
from verify_target_packages import build_dotnet_consumer, verify_npm

staged, runtimes, version = Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3]
pep440 = semver_to_pep440(version)
runtime_js = runtimes / f"mihosoft-vmf-runtime-{version}.tgz"
sync_js = staged / "npm" / f"mihosoft-vmf-sync-{version}.tgz"
runtime_py = runtimes / f"mihosoft_vmf_runtime-{pep440}-py3-none-any.whl"
sync_py = staged / "pypi" / f"mihosoft_vmf_sync-{pep440}-py3-none-any.whl"

# A publisher consumes the entire wheel directory. Reject mixed packages or leftover versions.
expected = {sync_js, sync_py, *(staged / "nuget" / f"Mihosoft.Vmf.Sync.{version}.{ext}"
                               for ext in ("nupkg", "snupkg"))}
actual = {file for file in staged.rglob("*") if file.is_file()}
if actual != expected:
    raise RuntimeError(f"Unexpected Sync staging contents: {actual ^ expected}")
verify_npm(runtime_js, "runtime", version)
verify_npm(sync_js, "sync", version)
verify_wheel(runtime_py, version)
verify_wheel(sync_py, version, library="sync")


def run(*args, **kwargs):
    subprocess.run(args, cwd=consumer, check=True, **kwargs)


with tempfile.TemporaryDirectory(dir=root / "core/build") as temp:
    consumer = Path(temp)
    app = consumer / "csharp"
    app.mkdir()
    for source in [demo / "csharp/WorkflowDemo.csproj", *(demo / "csharp").glob("*.cs")]:
        shutil.copy(source, app)
    shutil.copytree(generated / "csharp", consumer / "build/local/csharp")
    build_dotnet_consumer(consumer, app, version, runtimes, {"Sync": staged / "nuget"})
    run("dotnet", app / "bin/Release/net10.0/WorkflowDemo.dll")

    (consumer / "package.json").write_text('{"private":true,"type":"module"}', encoding="utf-8")
    run("npm.cmd" if os.name == "nt" else "npm", "install", "--no-audit", "--no-fund", "--offline",
        "--ignore-scripts", runtime_js, sync_js)
    shutil.copytree(generated / "typescript", consumer / "src")
    for source in (demo / "typescript").glob("*.ts"):
        shutil.copy(source, consumer / "src")
    shutil.copy(Path(__file__).with_name("packed-journal.ts"), consumer / "src")
    for name in ("client-proposal.json", "client-batch.json", "client-preconditions.json"):
        shutil.copy(Path(__file__).with_name(name), consumer)
    run("node", tsc, "--module", "NodeNext", "--strict", "--target", "ES2022", "--outDir", "js", "src/demo.ts",
        "src/packed-journal.ts")
    run("node", "js/demo.js")

    run(sys.executable, "-m", "pip", "install", "--disable-pip-version-check", "--no-index",
        "--target", "packages", runtime_py, sync_py)
    for model in ("workflow", "diagram"):
        shutil.copytree(generated / "python" / model, consumer / "packages", dirs_exist_ok=True)
    shutil.copy(demo / "python/workflow_demo.py", consumer)
    shutil.copy(Path(__file__).with_name("packed_journal.py"), consumer)
    for script in ("workflow_demo.py", "packed_journal.py"):
        run(sys.executable, "-sS", script, env={**os.environ, "PYTHONPATH": str(consumer / "packages"),
                                               "PYTHONOPTIMIZE": "0"})
    print(f"Verified staged Sync packages for .NET, TypeScript and Python at {version}.")
