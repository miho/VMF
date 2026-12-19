"""Verify authenticated workflow recovery with only packaged VMF dependencies on each client path."""

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile


ROOT = Path(__file__).resolve().parents[3]
DEMO = ROOT / "examples/sync"
REFERENCE = ROOT / "advanced/sync"
TRANSPORT = REFERENCE / "transport"
GENERATED = REFERENCE / "build/generated"
PACKET = REFERENCE / "build/bridge/generated"
BUILD = ROOT / "core/build"
RUNTIMES = BUILD / "grpc/packages"
SYNC = BUILD / "staged-sync"
EXE = ".exe" if os.name == "nt" else ""
sys.path.insert(0, str(ROOT / "targets/python/runtime"))
sys.path.insert(0, str(ROOT / "scripts"))
from build_wheel import semver_to_pep440, verify_wheel
from verify_target_packages import build_dotnet_consumer, verify_npm


def dotnet(root, version, native):
    app = root / "transport/csharp"
    app.mkdir(parents=True)
    for source in [TRANSPORT / "csharp/WorkflowClient.csproj", *(TRANSPORT / "csharp").glob("*.cs")]:
        shutil.copy(source, app)
    shutil.copytree(GENERATED / "csharp/workflow", root / "build/generated/csharp/workflow")
    shutil.copytree(PACKET / "csharp", root / "build/bridge/generated/csharp")
    build_dotnet_consumer(root, app, version, RUNTIMES / "nuget",
                          {"Grpc": RUNTIMES / "nuget", "Sync": SYNC / "nuget"}, native=native)
    if native:
        return [root / "native" / ("WorkflowClient" + EXE), "--require-native"]
    return ["dotnet", app / "bin/Release/net10.0/WorkflowClient.dll"]


def node(root, version, offline):
    (root / "package.json").write_text('{"private":true,"type":"module"}', encoding="utf-8")
    tarballs = []
    for library in ("runtime", "grpc", "sync"):
        directory = SYNC if library == "sync" else RUNTIMES
        tarball = directory / "npm" / f"mihosoft-vmf-{library}-{version}.tgz"
        verify_npm(tarball, library, version)
        tarballs.append(tarball)
    adapter = ROOT / "advanced/grpc/typescript"
    locked = json.loads((adapter / "package-lock.json").read_text(encoding="utf-8"))["packages"]
    peers = [name + "@" + locked["node_modules/" + name]["version"] for name in ("@grpc/grpc-js", "@types/node")]
    subprocess.run(["npm.cmd" if os.name == "nt" else "npm", "install", "--no-audit", "--no-fund",
                    "--ignore-scripts", *(["--offline"] if offline else []), *tarballs, *peers],
                   cwd=root, check=True, timeout=180)
    src = root / "src"
    shutil.copytree(GENERATED / "typescript", src)
    shutil.copytree(DEMO / "build/local/typescript/diagram", src / "diagram")
    shutil.copytree(PACKET / "typescript", src, dirs_exist_ok=True)
    for path in [DEMO / "typescript/workflow-demo.ts", *TRANSPORT.glob("*.ts")]:
        shutil.copy(path, src)
    subprocess.run(["node", adapter / "node_modules/typescript/bin/tsc", "--module", "NodeNext", "--strict",
                    "--skipLibCheck", "--target", "ES2022", "--rootDir", "src", "--outDir", "js", "src/client.ts"],
                   cwd=root, check=True, timeout=120)
    return ["node", root / "js/client.js"]


def python(root, version):
    packages = root / "python"
    wheels = []
    for library in ("runtime", "grpc", "sync"):
        directory = SYNC if library == "sync" else RUNTIMES
        wheel = directory / "pypi" / f"mihosoft_vmf_{library}-{semver_to_pep440(version)}-py3-none-any.whl"
        verify_wheel(wheel, version, library=library)
        wheels.append(wheel)
    subprocess.run([sys.executable, "-m", "pip", "install", "--no-index", "--no-deps", "--no-compile",
                    "--target", packages, *wheels], cwd=root, check=True, timeout=120)
    for source in [GENERATED / "python/workflow", DEMO / "build/local/python/diagram", PACKET / "python"]:
        shutil.copytree(source, packages, dirs_exist_ok=True)
    for source in [DEMO / "python/workflow_demo.py", *TRANSPORT.glob("*.py")]:
        shutil.copy(source, packages)
    return [sys.executable, "-sS", packages / "workflow_client.py"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version")
    parser.add_argument("java")
    parser.add_argument("libs", type=Path)
    parser.add_argument("--native", type=Path)
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="vmf-sync-") as work:
        root = Path(work).resolve()
        if args.native:
            java = [args.native / ("workflow-java" + EXE), "-XX:MissingRegistrationReportingMode=Exit"]
        else:
            java = [args.java, "-cp", args.libs / "*", "WorkflowClient"]
        clients = {"Java": java, "C#": dotnet(root, args.version, args.native is not None),
                   "TypeScript": node(root, args.version, args.offline), "Python": python(root, args.version)}
        # Both the authority and Python subprocess use the wheels and isolated grpcio installation.
        env = dict(os.environ, PYTHONPATH=os.pathsep.join(map(str, (root / "python", BUILD / "grpc/python"))),
                   PYTHONOPTIMIZE="0", PYTHONDONTWRITEBYTECODE="1")
        for key in ("VMF_SYNC_TLS_DIR", "NODE_PATH", "CLASSPATH"):
            env.pop(key, None)
        subprocess.run([sys.executable, "-sS", Path(__file__).with_name("secure_writers.py"),
                        json.dumps(clients, default=str)], cwd=root, env=env, check=True, timeout=300)
        mode = "Native Image and NativeAOT" if args.native else "JVM and managed .NET"
        print(f"Verified packaged Sync and gRPC {args.version} with {mode}, Node and Python.")


if __name__ == "__main__":
    main()
