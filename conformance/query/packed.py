"""Install local query packages with a single matching runtime in a fresh consumer."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

checks = Path(__file__).resolve().parent
root = checks.parents[1]
journal = root / "examples/journal-interop/build/generated"
workshops = root / "examples/csharp-workshop"
tsc = root / "conformance/portable/typescript/node_modules/typescript/bin/tsc"
runtime_js, query_js, runtime_py, query_py = sys.argv[1:]


def run(*args, **kwargs):
    subprocess.run(args, cwd=consumer, check=True, **kwargs)


with tempfile.TemporaryDirectory(dir=root / "core/build") as temp:
    consumer = Path(temp)
    for name in ("package.json", "panel-query.ts", "panel_query.py", "retention.mjs"):
        shutil.copy(checks / name, consumer)
    run("npm.cmd" if os.name == "nt" else "npm", "install", "--no-audit", "--no-fund", "--offline",
        "--ignore-scripts", runtime_js, query_js)
    for folder in (journal / "typescript", workshops / "typescript/build/generated"):
        shutil.copytree(folder, consumer, dirs_exist_ok=True)
    run("node", tsc, "--module", "NodeNext", "--strict", "--target", "ES2022", "--outDir", "js", "panel-query.ts")
    run("node", "js/panel-query.js")
    run("node", "--expose-gc", "retention.mjs")

    packages = consumer / "packages"
    run(sys.executable, "-m", "pip", "install", "--disable-pip-version-check", "--no-index",
        "--target", packages, runtime_py, query_py)
    for folder in (journal / "python", workshops / "python/build/generated"):
        shutil.copytree(folder, packages, dirs_exist_ok=True)
    run(sys.executable, "-sSB", "panel_query.py",
        env={**os.environ, "PYTHONPATH": str(packages), "PYTHONOPTIMIZE": "0"})
    print("Verified local TypeScript and Python query packages.")
