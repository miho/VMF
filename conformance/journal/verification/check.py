"""Run one seeded workload against both verification paths, then compare the four writers."""
import json
import os
from pathlib import Path
import random
import shutil
import subprocess
import sys

HERE = Path(__file__).resolve().parent
JAVA = Path(sys.argv[1])
PACKED = HERE.parents[2] / "examples/journal-interop/build/packed"
cp = os.pathsep.join((".", str(PACKED / "java"), str(PACKED / "java/*")))
subprocess.run([JAVA.with_name("javac" + JAVA.suffix), "-cp", cp, "-d", ".", HERE / "Verification.java"], check=True)
subprocess.run(["dotnet", "build", HERE / "Verification.csproj", "-c", "Release", "--artifacts-path",
                "verification-artifacts", "-o", "verification-bin", "--nologo"], check=True)
shutil.copy(HERE / "verification.mjs", Path.cwd())

rng = random.Random(20261223)
targets = "".join(str(rng.randrange(8)) for _ in range(256))
reference = None
for name, worker in [
    ("Java", [JAVA, "-cp", cp, "Verification"]),
    ("C#", ["dotnet", "verification-bin/Verification.dll"]),
    ("TypeScript", ["node", "verification.mjs"]),
    ("Python", [sys.executable, "-sS", HERE / "verification.py"]),
]:
    def run(mode):
        return json.loads(subprocess.check_output([*worker, mode, targets], timeout=60))

    # An equivalent custom ID binding necessarily uses full verification.
    actual = run("auto")
    assert actual == run("full"), (name, "different journal under full verification")
    frames = actual["transactions"]
    assert len(frames) == 1 + len(targets) + 2 * (len(targets) // 17 + len(targets) // 31)
    assert [f["sequence"] for f in frames] == list(range(1, len(frames) + 1))
    assert len(frames[0]["operations"]) == 2, (name, "missed listener edit")
    if reference is None:
        reference = actual
    assert actual == reference, (name, "different operations across runtimes")
    print(f"{name}: {len(frames)} frames matched full verification and replay. Silent writes rejected.")
