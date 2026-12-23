"""Run identical editor operations against the isolated portable journal builds."""
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import platform
import shutil
import statistics
import subprocess
import sys

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
JAVA = Path(sys.argv[1])
PACKED = ROOT / "examples/journal-interop/build/packed"
SMOKE = "--check" in sys.argv
OPS = ("write", "edit", "undo-redo", "edit-journal")


def workers():
    # The caller installed the wheel and npm tarball and compiled the generated TypeScript model.
    shutil.copy(HERE / "editor.mjs", Path.cwd())
    cp = os.pathsep.join((".", str(PACKED / "java"), str(PACKED / "java/*")))
    subprocess.run([JAVA.with_name("javac" + JAVA.suffix), "-cp", cp, "-d", ".", HERE / "Editor.java"], check=True)
    subprocess.run(["dotnet", "build", HERE / "Editor.csproj", "-c", "Release", "--artifacts-path",
                    Path.cwd() / "artifacts", "-o", "bin", "--nologo"], check=True)
    return {
        "Java": [JAVA, "-cp", cp, "Editor"],
        "C#": ["dotnet", "bin/Editor.dll"],
        "TypeScript": ["node", "editor.mjs"],
        "Python": [sys.executable, "-sS", HERE / "editor.py"],
    }


def main():
    journal_counts = {16: 128, 1024: 32, 10_000: 12}
    cases = [(op, size, 4 if SMOKE else (journal_counts[size] if op == "edit-journal" else 10_000))
             for size in journal_counts for op in OPS]
    results = []
    for language, command in workers().items():
        samples = {case: [] for case in cases}
        for fork in range(1 if SMOKE else 3):
            order = cases[3 * fork:] + cases[:3 * fork]
            args = [f"{op}:{size}:{count}" for op, size, count in order]
            output = subprocess.check_output([*command, *args], text=True, timeout=180).splitlines()
            if len(output) != len(order):
                raise ValueError(f"{language} returned unexpected samples {output}")
            for case, elapsed in zip(order, output):
                samples[case].append(int(elapsed) / case[2])
        for (op, size, count), values in samples.items():
            median = statistics.median(values)
            results.append(dict(language=language, operation=op, gauges=size, iterations=count,
                                samples_ns=values, median_ns=median))
            if not SMOKE:
                print(f"{language:11} {op:14} {size:4} gauges {median:12,.0f} ns/op", flush=True)
    if SMOKE:
        print(f"Checked all {len(results)} editor scenarios with live history and journal assertions.")
        return
    report = ROOT / "build/reports/performance/editor"
    report.mkdir(parents=True, exist_ok=True)
    path = report / (datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ") + ".json")
    versions = {name: subprocess.check_output([exe, "--version"], text=True).splitlines()[0]
                for name, exe in (("java", JAVA), ("dotnet", "dotnet"), ("node", "node"), ("python", sys.executable))}
    path.write_text(json.dumps(dict(system=platform.platform(), versions=versions, results=results), indent=2) + "\n")
    print(f"Editor measurements saved to {path}")


if __name__ == "__main__":
    main()
