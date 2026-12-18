"""Exercise the local TypeScript and Python sync packages away from their source trees."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

root = Path(__file__).resolve().parents[2]
demo = root / "examples/sync"
build = demo / "build"
generated = build / "generated"
tsc = root / "conformance/portable/typescript/node_modules/typescript/bin/tsc"
runtime_js, sync_js, runtime_py, sync_py = sys.argv[1:]


def run(*args, **kwargs):
    subprocess.run(args, cwd=consumer, check=True, **kwargs)


with tempfile.TemporaryDirectory(dir=root / "core/build") as temp:
    consumer = Path(temp)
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
    print("Verified local sync packages for TypeScript and Python.")
