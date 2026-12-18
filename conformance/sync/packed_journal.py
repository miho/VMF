"""Send a cyclic creation to the installed TypeScript package and replay its list replacement."""
from dataclasses import replace
import json
import subprocess

from probe.workflow.model import Activity, Workflow, ModelSnapshot
from vmf_runtime import Journal
from vmf_sync import JournalSession

checkpoint = Workflow(id="workflow")
journal = Journal[Workflow](ModelSnapshot.registry, "Workflow", 1, "cycle")
for invalid, start in ((checkpoint, -1), (checkpoint, float("nan")), (checkpoint, 1.5),
                       (checkpoint, 2**53), (checkpoint, True), (Workflow(), 0)):
    try:
        JournalSession(journal, invalid, start)
    except ValueError:
        pass
    else:
        raise AssertionError("Accepted invalid initial checkpoint or sequence")
sender = JournalSession(journal, checkpoint, 40)
initial = sender.checkpoint()
retained = []


def create(workflow: Workflow) -> None:
    a = Activity(code="A", title="Pack")
    b = Activity(code="B", title="Ship", next=a)
    a.next = b
    workflow.steps.add(a)
    workflow.steps.add(b)
    retained.append(a)


proposal = sender.prepare(create)
retained[0].title = "changed after proposal"
assert sender.sequence == 40 and not sender.snapshot().steps and sender.pending == proposal
script = """import { receive } from './js/packed-journal.js';
import { readFileSync } from 'node:fs';
process.stdout.write(receive(readFileSync(0, "utf8")));"""
response = subprocess.check_output(["node", "--input-type=module", "-e", script],
                                   input=proposal.encode("utf-8"), timeout=30).decode("utf-8")
sender.confirm(response)
assert sender.sequence == 42 and sender.pending is None
combined = json.loads(proposal)
combined["transactions"].extend(json.loads(response)["transactions"])
both, sequence = journal.replay(checkpoint, 40, json.dumps(combined))
assert sequence == 42 and not checkpoint.steps
for result in (sender.snapshot(), both):
    a, c = result.steps
    assert a.code == "A" and c.code == "C" and a.next is c and c.next is a
latest = sender.checkpoint()
peer = JournalSession.from_checkpoint(journal, "workflow", initial)
assert peer.recover(latest) and not peer.recover(latest)
for changes in (dict(model="other"), dict(version=2), dict(version=True), dict(root="other"),
                dict(checkpoint="other"), dict(sequence=39), dict(sequence=2**53),
                dict(sequence=float("nan")), dict(state=Workflow(id="other")), dict(state=checkpoint)):
    try:
        peer.recover(replace(latest, **changes))
    except ValueError:
        pass
    else:
        raise AssertionError(f"Accepted invalid checkpoint {changes}")
latest.state.steps[0].title = "outside"
assert peer.sequence == 42 and peer.snapshot().steps[0].title == "Pack"
pending = sender.prepare(lambda w: setattr(w.steps[0], "title", "discard this"))
try:
    sender.recover(initial)
except RuntimeError:
    assert sender.pending == pending and sender.checkpoint().state.steps[0].title == "Pack"
else:
    raise AssertionError("Lost pending proposal")
sender.reject()
assert sender.snapshot().steps[0].title == "Pack" and sender.sequence == 42
print("Installed Python and TypeScript packages exchanged a cyclic creation and list replacement.")
