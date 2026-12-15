"""Cross-read portable JSON and Protobuf using the local scenario assertions."""

import json
import sys
from pathlib import Path

TARGETS = ("java", "csharp", "typescript", "python")
PROTOBUF = ("java", "csharp")
ROOT = Path(__file__).resolve().parent
BUILD = ROOT / "build"
EXCHANGE = BUILD / "exchange"


def load(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def scenarios(pattern):
    for path in sorted((ROOT / "scenarios").glob("*.json")):
        suite = load(path)
        for case in suite["scenarios"]:
            name = f"{path.stem}/{case['id']}"
            if pattern in name:
                yield name, {"model": suite["model"], **case}


def check_results(root, target, cases):
    rows = load(root / "results" / f"{target}.json")
    results = {row["id"]: row for row in rows}
    if len(rows) != len(results) or results.keys() != cases.keys():
        raise ValueError(f"{target}: missing, extra or duplicate results {results.keys() ^ cases.keys()}")
    # Only the host language's native equality operator has mutually exclusive contracts.
    excluded = {"equality-modes" if target == "typescript" else "identity-equality"}
    # Protobuf is an extended, draft module. Require its tests on each implemented target.
    if target not in PROTOBUF:
        excluded.add("protobuf")
    for name, row in results.items():
        expected = "skipped" if excluded.intersection(cases[name].get("requires", [])) else "passed"
        if row["status"] != expected:
            raise ValueError(f"{target} {name}: expected {expected}, got {row['status']} {row['message']}")
    return results


def prepare(pattern):
    cases = dict(scenarios(pattern))
    if not cases:
        raise ValueError(f"No portable scenarios match {pattern!r}")
    outputs = {target: check_results(BUILD, target, cases) for target in TARGETS}
    for reader in TARGETS:
        copies = []
        for name, case in cases.items():
            if "protobuf" in case.get("requires", []):
                labels = {s["as"] for s in case["steps"] if "writeProto" in s and not s.get("fails")}
                if reader not in PROTOBUF or not any(s.get("readProto") in labels for s in case["steps"]):
                    continue
                for writer in PROTOBUF:
                    if writer == reader:
                        continue
                    documents = outputs[writer][name]["documents"]
                    steps = [
                        {**s, "readProto": documents[s["readProto"]], "peer": writer}
                        if s.get("readProto") in labels else s for s in case["steps"]
                    ]
                    copies.append({**case, "id": f"{writer}/{name}", "steps": steps})
                continue
            reads = [s["read"] for s in case["steps"] if isinstance(s.get("read"), str)]
            if not reads:
                continue
            writes = [s["as"] for s in case["steps"] if "write" in s and not s.get("fails")]
            if len(set(writes)) != len(writes):
                raise ValueError(f"{name}: use distinct labels for exchanged writes")
            for writer in TARGETS:
                if writer == reader:
                    continue
                documents = outputs[writer][name]["documents"]
                # Keep the writer's exact text, including large integer tokens and reference IDs.
                steps = [
                    {**s, "read": {"text": documents[s["read"]]}} if isinstance(s.get("read"), str) else s
                    for s in case["steps"]
                ]
                copies.append({**case, "id": f"{writer}/{name}", "steps": steps})
        if not pattern and not copies:
            raise ValueError("No portable JSON exchanges")
        folder = EXCHANGE / reader
        folder.mkdir(parents=True, exist_ok=True)
        (folder / "peers.json").write_text(json.dumps({"model": "", "scenarios": copies}), encoding="utf-8")


def verify():
    total = 0
    binary = 0
    for reader in TARGETS:
        cases = load(EXCHANGE / reader / "peers.json")["scenarios"]
        check_results(EXCHANGE, reader, {"peers/" + c["id"]: c for c in cases})
        reads = sum(isinstance(s.get("read"), dict) and "text" in s["read"] for c in cases for s in c["steps"])
        print(f"{reader}: {len(cases)} peer scenarios, {reads} JSON reads")
        total += reads
        binary += sum("readProto" in s and "peer" in s for c in cases for s in c["steps"])
    print(f"Verified {total} cross-language JSON reads")
    print(f"Verified {binary} cross-language Protobuf reads")


if __name__ == "__main__":
    if sys.argv[1] == "prepare":
        prepare(sys.argv[2] if len(sys.argv) > 2 else "")
    else:
        verify()
