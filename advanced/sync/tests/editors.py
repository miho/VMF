"""Exercise the reference editors, their stores and their gRPC authority."""

from concurrent.futures import ThreadPoolExecutor
import os
from pathlib import Path
import subprocess
import sys

SYNC = Path(__file__).resolve().parents[1]
BRIDGE = SYNC / "build/bridge/app"
sys.path.insert(0, str(SYNC / "transport"))
from server import DiagramEditor, serve
from recovery import verify_recovery
from client_recovery import verify_client_recovery
from durable_clients import verify_durable_clients
from secure_writers import verify_secure_writers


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
