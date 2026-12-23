"""Exchange V1 journals between independently built readers without a transport."""

from copy import deepcopy
import json
import os
from pathlib import Path
import subprocess
import sys

from rejections import rejection_cases
from stock_cases import stock_cases, verify_stock

ROOT = Path(__file__).resolve().parents[2]
PACKED = ROOT / "examples/journal-interop/build/packed"
WORKSPACE = Path.cwd()

WORKERS = {
    "java": [sys.argv[1], "-cp", os.pathsep.join(("java", "java/*")), "Exchange"],
    "csharp": ["dotnet", "csharp/Exchange.dll"],
    "node": ["node", WORKSPACE / "journal-worker.mjs"],
    "python": [sys.executable, "-sS", Path(__file__).with_name("journal_worker.py")],
}


def run(worker, *args, data=None):
    return subprocess.run([*WORKERS[worker], *args], input=data, stdout=subprocess.PIPE,
                          cwd=PACKED, check=True, timeout=30).stdout


def rejected_documents(reference):
    cases = rejection_cases(reference)
    for reader in ("node", "python"):
        run(reader, "invalid", "model", data=json.dumps(cases).encode())
    print(f"Node and Python distinguished {len(cases['malformed'])} malformed documents from "
          f"{len(cases['conflicts'])} conflicts and preserved the checkpoint.")


def scalar_fixture():
    fixtures = ROOT / "conformance/fixtures"
    checkpoint = fixtures / "scalar-journal-checkpoint.json"
    document = (fixtures / "scalar-journal.json").read_bytes()
    reference = json.loads(document)
    for worker in ("node", "python"):
        frames = json.loads(run(worker, "scalars", "wire", checkpoint, data=document))
        assert len(frames) == len(reference["transactions"])
        for index, frame in enumerate(frames):
            base = dict(reference["base"], sequence=40 + index)
            assert frame == dict(reference, base=base, transactions=[reference["transactions"][index]]), worker
    print("Both readers replayed and reproduced the Java and C# scalar journal at sequences 40 to 42.")


def archived_panel():
    # Keep the original .NET 0.5.0 bytes as a reader test independent of today's writers.
    document = (Path(__file__).parent / "fixtures/panel-0.5.0.json").read_bytes()
    archive = json.loads(document)
    frames = archive["transactions"]
    assert [frame["sequence"] for frame in frames] == [41, 42, 43]
    expected = {"id": "panel", "gauges": [{"id": "gauge-0", "level_mm": 3.45},
                                          {"id": "gauge-1", "level_mm": 1.25}]}
    for reader in ("java", "csharp"):
        assert json.loads(run(reader, "replay", "wire", data=document)) == expected, reader

    # An idle tick consumes no sequence. A transient reading and its restoration both survive.
    for writer in ("node", "python"):
        result = json.loads(run(writer, "ticks", "wire", data=document))
        assert result["replayed"] == expected, writer
        ticks = result["ticks"]
        boundaries = [(40, frames[:1]), (41, []), (41, frames[1:2]), (42, frames[2:])]
        assert len(ticks) == len(boundaries)
        for tick, (start, transactions) in zip(ticks, boundaries):
            assert tick == dict(archive, base=dict(archive["base"], sequence=start), transactions=transactions), writer
    print("All four readers replayed the 0.5.0 Panel archive. Node and Python reproduced all four ticks.")


def swap_gauges(reference):
    document = deepcopy(reference)
    before = [{"kind": "REFERENCE", "text": key} for key in ("gauge-0", "gauge-1")]
    document["transactions"][0]["operations"].append(
        dict(kind="LIST_SET", target="panel", property="gauges", indices=[0, 1],
             before=before, after=before[::-1], created=[]))
    for reader in WORKERS:
        result = json.loads(run(reader, "replay", "model", data=json.dumps(document).encode()))
        assert result["gauges"] == [{"id": "gauge-1", "level_mm": 4.15}, {"id": "gauge-0", "level_mm": 3.45}], reader
    print("All four readers replayed the same two-index containment swap.")


def journals():
    scalar_fixture()
    archived_panel()
    cases = stock_cases()
    peer = subprocess.check_output(["node", WORKSPACE / "stock-worker.mjs"], input=json.dumps(cases).encode(), timeout=30)
    verify_stock(cases, peer)
    # Keep the existing Java and .NET demo workers unchanged as independent oracles.
    for mode in ("model", "wire"):
        live = [run(writer, "live", mode) for writer in ("node", "python")]
        assert json.loads(live[0]) == json.loads(live[1])
        for document in live:
            for reader in ("java", "csharp"):
                result = json.loads(run(reader, "replay", mode, data=document))
                assert [g["level_mm"] for g in result["gauges"]] == [3, 4]
        records = {writer: run(writer, "record", mode, "3.45", "4.15") for writer in WORKERS}
        reference = json.loads(records["java"])
        if mode == "model":
            rejected_documents(reference)
            swap_gauges(reference)
        for writer, document in records.items():
            assert json.loads(document) == reference, (writer, mode)
            for reader in WORKERS:
                result = json.loads(run(reader, "replay", mode, data=document))
                assert result == {"id": "panel", "gauges": [{"id": "gauge-0", "level_mm": 3.45},
                                                            {"id": "gauge-1", "level_mm": 4.15}]}, (writer, reader)
        for reader in WORKERS:
            other = "node" if reader in ("java", "python") else "python"
            result = json.loads(run(reader, "conflict", mode, data=records[other]))
            assert result == {"id": "panel", "gauges": [{"id": "gauge-0", "level_mm": 1.5}]}
    print("V1 journals passed 16 writer/reader pairs in both name modes and eight conflict checks.", flush=True)


if __name__ == "__main__":
    journals()
