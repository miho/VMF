"""Pass the actual V1 journal between two independent processes. No runtime imports or field conversion."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import time

ROOT = Path(__file__).resolve().parent
JAVA = ["java", "-cp", os.pathsep.join(("java", "java/*")), "Exchange"]
CSHARP = ["dotnet", "csharp/Exchange.dll"]


def run(cmd, *args, data=None):
    result = subprocess.run([*cmd, *args], input=data, capture_output=True, timeout=20, cwd=ROOT)
    if result.returncode:
        raise RuntimeError(result.stderr.decode(errors="replace") or f"{cmd[0]} exited with {result.returncode}")
    return result


def exchange(writer, mode, existing, added, conflict=False):
    if writer not in ("java", "csharp") or mode not in ("model", "wire"):
        raise ValueError("Invalid runtime or key mode")
    if not (0 <= existing <= 5 and 0 <= added <= 5) or existing == 0.75:
        raise ValueError("Choose new levels between 0 and 5 mm. The existing gauge starts at 0.75 mm.")
    source, target = (JAVA, CSHARP) if writer == "java" else (CSHARP, JAVA)
    start = time.perf_counter()
    raw = run(source, "record", mode, str(existing), str(added)).stdout
    journal = json.loads(raw)
    frame, = journal["transactions"]
    attach, edit = frame["operations"]
    child, = attach["created"]
    key = "reading" if mode == "wire" else "levelMm"
    if (journal["version"] != 1 or (edit["kind"], edit["target"], edit["property"]) != ("SET", "gauge-0", key)
            or (attach["kind"], attach["target"], attach["property"]) != ("LIST_ADD", "panel", "gauges")
            or (child["type"], child["id"]) != ("gauge-record", "gauge-1") or set(child["properties"]) != {"id", key}):
        raise ValueError("Unexpected journal keys, type or object IDs")
    # V1 represents doubles as hexadecimal strings. Display the writer's actual values in the inspector.
    readings = [float.fromhex(field["text"]) for field in (child["properties"][key][0], edit["after"][0])]
    if readings != [added, existing]:
        raise ValueError("Journal readings differ from the requested edits")
    # Forward exactly what was recorded, including the writer's numeric representation.
    result = run(target, "conflict" if conflict else "replay", mode, data=raw)
    snapshot = json.loads(result.stdout)
    expected = {"id": "panel", "gauges": [{"id": "gauge-0", "level_mm": existing},
                                          {"id": "gauge-1", "level_mm": added}]}
    if conflict:
        expected = {"id": "panel", "gauges": [{"id": "gauge-0", "level_mm": 1.5}]}
    if snapshot != expected:
        raise ValueError(f"Replayed snapshot differs from the model: {snapshot}")
    return {"writer": writer, "mode": mode, "journal": journal, "snapshot": snapshot,
            "journalText": raw.decode("utf-8"), "snapshotText": result.stdout.decode("utf-8"),
            "createdReading": readings[0], "editedReading": readings[1],
            "conflict": conflict, "reason": result.stderr.decode(errors="replace").strip() if conflict else "",
            "bytes": len(raw), "version": (ROOT / "version.txt").read_text(encoding="utf-8"),
            "elapsed": round((time.perf_counter() - start) * 1000)}


def verify(both):
    for mode in (("model", "wire") if both else ("model",)):
        for writer in ("java", "csharp"):
            result = exchange(writer, mode, 2.5, 1.25)
            exchange(writer, mode, 2.5, 1.25, conflict=True)
            print(f"{writer} -> {'csharp' if writer == 'java' else 'java'} [{mode}] "
                  f"gauge-record + edit, conflict rejected, checkpoint unchanged: {json.dumps(result['snapshot'])}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model-only", action="store_true", help="Check a runtime predating the wire-name option")
    verify(not parser.parse_args().model_only)
