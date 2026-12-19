"""Pass journal bytes between independent runtime processes, then synchronize two editors over gRPC."""
from concurrent.futures import ThreadPoolExecutor
from copy import deepcopy
import json
import os
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
SYNC = ROOT / "examples/sync"
PACKED = ROOT / "examples/journal-interop/build/packed"
BRIDGE = SYNC / "build/bridge/app"
sys.path.insert(0, str(SYNC / "transport"))
from server import DiagramEditor, serve
from recovery import verify_recovery
from client_recovery import verify_client_recovery
from durable_clients import verify_durable_clients
from secure_writers import verify_secure_writers
from stock_cases import stock_cases, verify_stock

WORKERS = {
    "java": ["java", "-cp", os.pathsep.join(("java", "java/*")), "Exchange"],
    "csharp": ["dotnet", "csharp/Exchange.dll"],
    "node": ["node", BRIDGE / "journal-worker.mjs"],
    "python": [sys.executable, "-B", Path(__file__).with_name("journal_worker.py")],
}


def run(worker, *args, data=None):
    return subprocess.run([*WORKERS[worker], *args], input=data, stdout=subprocess.PIPE,
                          cwd=PACKED, check=True, timeout=30).stdout


def rejected_documents(reference):
    """Run the same rejection cases through all four readers."""
    conflicts = []
    text = json.dumps(reference)
    documents = [text.replace('"version": 1', '"version": 1, "version": 1', 1)]
    documents.append(text.replace('"indices": [1]', '"indices": [-0]', 1))
    for token in ("-0", "0e0", "0.0", "NaN", "9007199254740992"):
        documents.append(text.replace('"sequence": 0', f'"sequence": {token}', 1))

    def change(path, value, *, conflict=False):
        doc = deepcopy(reference)
        current = doc
        for key in path[:-1]:
            current = current[key]
        current[path[-1]] = value
        (conflicts if conflict else documents).append(json.dumps(doc))

    for path, value in [(("format",), "snapshot"), (("version",), 2), (("version",), True),
                        (("model", "id"), 123), (("model", "id"), ""), (("model", "version"), True),
                        (("model", "version"), 0), (("model", "version"), 2**31), (("root",), ""),
                        (("base", "checkpoint"), None), (("base", "sequence"), "zero"),
                        (("transactions", 0, "sequence"), 2), (("transactions", 0, "operations"), [])]:
        change(path, value)
    for path, value in [(("model", "id"), "Other"), (("model", "version"), 2), (("root",), "other"),
                        (("base", "checkpoint"), "other")]:
        change(path, value, conflict=True)
    # A stale base is a conflict only when the journal is internally consecutive.
    change(("base", "sequence"), 1)
    stale = deepcopy(reference)
    stale["base"]["sequence"] = 1
    stale["transactions"][0]["sequence"] = 2
    conflicts.append(json.dumps(stale))
    operations = reference["transactions"][0]["operations"]
    attach, edit = operations
    creation = attach["created"][0]
    change(("transactions", 0, "operations", 0, "created", 0, "properties"),
           {"id": creation["properties"]["id"]})
    for path, value in [((0, "kind"), "PATCH"), ((0, "indices"), [-1]), ((0, "indices"), [2]),
                        ((0, "indices"), [1, 1]), ((0, "after"), []), ((0, "created", 0, "id"), "gauge-0"),
                        ((0, "created", 0, "type"), "unknown"), ((0, "created", 0, "properties"), {}),
                        ((0, "after", 0, "text"), "unknown"), ((0, "after", 0, "text"), "gauge-0"),
                        ((0, "created"), attach["created"] * 2), ((1, "target"), "unknown"),
                        ((1, "property"), "level_mm"), ((1, "after", 0, "kind"), "STRING"),
                        ((1, "after", 0, "text"), "3.45"), ((1, "before", 0), 42),
                        ((1, "before", 0), {"kind": "BOGUS", "text": 123}),
                        ((1, "before", 0, "kind"), "STRING"), ((1, "before", 0, "text"), "0.75")]:
        change(("transactions", 0, "operations") + path, value)
    repeated = dict(attach, created=[], after=[{"kind": "REFERENCE", "text": "gauge-0"}])
    change(("transactions", 0, "operations"), [repeated])
    change(("transactions", 0, "operations", 1, "before", 0, "text"), "0x0.0p0", conflict=True)
    change(("transactions",), [*reference["transactions"], {"sequence": 2, "operations": [edit]}], conflict=True)
    data = json.dumps(dict(malformed=documents, conflicts=conflicts)).encode()
    for reader in ("node", "python"):
        run(reader, "invalid", "model", data=data)
    # Keep the independent demo workers unchanged. The Java and C# sessions classify
    # header and replay conflicts at the public synchronization boundary.
    for reader in ([sys.argv[1], "-cp", sys.argv[3], "SyncScenarios"], ["dotnet", sys.argv[4]]):
        subprocess.run([*reader, "--rejections"], input=data, check=True, timeout=30)
    print(f"All four readers distinguished {len(documents)} malformed documents from {len(conflicts)} conflicts "
          "and preserved the checkpoint.")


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
    cases = stock_cases()
    peer = subprocess.check_output(["node", BRIDGE / "stock-worker.mjs"], input=json.dumps(cases).encode(), timeout=30)
    verify_stock(cases, peer)
    # Keep the existing Java and .NET demo workers unchanged as independent oracles.
    for mode in ("model", "wire"):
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


def run_editor(command, editor, *, expect_reply=True):
    with ThreadPoolExecutor(max_workers=2) as executor:
        server, address = serve(editor, executor)
        try:
            return subprocess.run([*command, address], check=expect_reply, timeout=40, capture_output=not expect_reply)
        finally:
            server.stop(0).wait(5)


def editors(command, expected, start=0):
    editor = DiagramEditor(initial_sequence=start)
    run_editor(command, editor)
    assert editor.replica.sequence == start + expected and editor.edits == expected - 1
    a, b = editor.replica.snapshot().steps
    assert a.next is b and b.next is a
    assert (a.title, b.title) == ("Wrap", "Dispatch")
    selected, other = editor.diagram.vertices
    assert (selected.x, selected.y, selected.caption) == (125, 64, "Wrap")
    assert other.caption == "Dispatch" and len(editor.diagram.arrows) == 2
    print(f"Server verified {editor.edits} committed proposals and exactly one reply edit.", flush=True)


if __name__ == "__main__":
    # Each test supplies its own credentials or uses the original plaintext loopback fixture.
    os.environ.pop("VMF_SYNC_TLS_DIR", None)
    journals()
    java = [sys.argv[1], "-cp", sys.argv[2], "WorkflowClient"]
    dotnet = ["dotnet", SYNC / "transport/csharp/bin/Release/net10.0/WorkflowClient.dll"]
    verify_recovery(java, dotnet)
    verify_client_recovery()
    clients = {"C#": dotnet, "Java": java, "TypeScript": ["node", BRIDGE / "js/client.js"],
               "Python": [sys.executable, "-B", SYNC / "transport/workflow_client.py"]}
    verify_secure_writers(clients)
    verify_durable_clients(clients)
    editors(["node", BRIDGE / "js/client.js"], 3)
    editors(java, 3, start=40)

    class EmptyEditor(DiagramEditor):
        def exchange(self, packets, context):
            next(packets)
            return iter(())

    empty = run_editor(java, EmptyEditor(), expect_reply=False)
    assert empty.returncode and b"Missing reply" in empty.stderr, empty.stderr
    print("Java diagnosed an empty reply stream.")
    editors(dotnet, 3, start=40)
