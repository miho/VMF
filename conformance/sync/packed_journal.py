"""Send a cyclic creation to the installed TypeScript package and replay its list replacement."""
from dataclasses import replace
import json
from pathlib import Path
import subprocess
from unittest import TestCase

from probe.workflow.model import Activity, Workflow, ModelSnapshot
from vmf_runtime import Journal, JournalConflict
from vmf_sync import JournalClientState, JournalSession


def verify_client(request: str, batch: str, preconditions: str) -> None:
    expect = TestCase().assertRaises
    active = archive = reenter = None
    fail = False

    def save(next_state, unresolved):
        nonlocal active, archive, reenter
        if reenter is not None:
            action, reenter = reenter, None
            next_state.checkpoint.state.steps[0].title = "external"
            unresolved.checkpoint.state.steps[0].title = "external"
            action()
        if fail:
            return False
        active = next_state
        if unresolved is not None:
            archive = unresolved

    plan = Journal[Workflow](ModelSnapshot.registry, "Workflow", 1, "plan")

    def open_client(value):
        return JournalSession.open_client(plan, "workflow", value, save)

    def resume():
        return JournalSession.resume_client(plan, "workflow", active, save)

    async def asynchronous(*_):
        raise AssertionError("Should never await a persistence callback")

    original = Workflow(id="workflow", steps=[Activity(code="A", title="Pack"), Activity(code="B", title="Ship")])
    authority = JournalSession(plan, original, 40)
    saved = JournalClientState(authority.checkpoint(), request)
    reply = authority.receive(request)
    latest = authority.checkpoint()
    ordinary = JournalSession.from_checkpoint(plan, "workflow", saved.checkpoint)
    document = json.loads(request)
    for test in json.loads(preconditions):
        document["transactions"][0]["operations"][0] = test["operation"]
        with expect(ValueError) as failure:
            ordinary.receive(json.dumps(document))
        assert isinstance(failure.exception, JournalConflict) == test["conflict"]
        assert ordinary.sequence == 40 and not ordinary.recover(saved.checkpoint)
    expect(RuntimeError, ordinary.receive, request, persist=lambda *_: False)
    expect(TypeError, ordinary.receive, request, persist=asynchronous)
    assert ordinary.sequence == 40 and ordinary.snapshot().steps[0].title == "Pack"
    ordinary.receive(batch)
    assert ordinary.sequence == 42
    ordinary.prepare(lambda w: setattr(w.steps[0], "title", "Next"))
    expect(RuntimeError, ordinary.resolve_pending, replace(latest, sequence=43))
    expect(ValueError, open_client, replace(saved, pending=batch))
    expect(ValueError, open_client, JournalClientState(latest, reply))
    expect(JournalConflict, open_client, JournalClientState(latest, request))
    expect(TypeError, JournalSession.open_client, plan, "workflow", saved, asynchronous)
    fail = True
    expect(RuntimeError, open_client, saved)
    assert active is None

    fail = False
    idle = open_client(replace(saved, pending=None))
    fail = True
    expect(RuntimeError, idle.recover, latest)
    assert idle.sequence == active.checkpoint.sequence == 40
    fail = False
    assert idle.recover(latest) and active.checkpoint.sequence == 41
    active.checkpoint.state.steps[0].title = "external"
    assert not idle.recover(latest)

    client = open_client(saved)
    assert client.pending == request and client.snapshot().steps[0].title == "Pack"
    expect(RuntimeError, client.recover, latest)
    expect(JournalConflict, client.resolve_pending, saved.checkpoint)
    reenter = client.reject
    expect(RuntimeError, client.resolve_pending, latest)
    assert reenter is None and client.snapshot().steps[0].title == "Pack" and latest.state.steps[0].title == "Wrap λ"
    fail = True
    expect(RuntimeError, client.confirm, reply)
    expect(RuntimeError, client.reject)
    expect(RuntimeError, client.resolve_pending, latest)
    assert client.sequence == 40 and client.pending == active.pending == request and archive is None
    resumed = resume()  # Must work even while writes are failing.
    fail = False
    resumed.confirm(authority.receive(resumed.pending))
    assert active.checkpoint.sequence == 41 and active.pending is None
    assert resumed.snapshot().steps[0].title == "Wrap λ"
    expect(RuntimeError, resumed.receive, request)
    fail = True
    expect(RuntimeError, resumed.prepare, lambda w: setattr(w.steps[0], "title", "Seal"))
    assert resumed.pending is None and active.pending is None
    fail = False
    new_request = resumed.prepare(lambda w: setattr(w.steps[0], "title", "Seal"))
    assert new_request == active.pending
    resume().reject()
    assert active.pending is None and archive is None
    open_client(saved).resolve_pending(latest)
    assert archive.pending == request and archive.checkpoint.sequence == 40
    assert archive.checkpoint.state.steps[0].title == "Pack"
    assert active.pending is None and active.checkpoint.sequence == 41


verify_client(Path("client-proposal.json").read_bytes().decode("utf-8"),
              Path("client-batch.json").read_bytes().decode("utf-8"),
              Path("client-preconditions.json").read_text(encoding="utf-8"))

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
script = """import { receive, verifyClient } from './js/packed-journal.js';
import { readFileSync } from 'node:fs';
verifyClient(readFileSync('client-proposal.json', 'utf8'), readFileSync('client-batch.json', 'utf8'),
             readFileSync('client-preconditions.json', 'utf8'));
process.stdout.write(receive(readFileSync(0, "utf8")));"""
response = subprocess.check_output(["node", "--unhandled-rejections=strict", "--input-type=module", "-e", script],
                                   input=proposal.encode("utf-8"), timeout=30).decode("utf-8")
sender.confirm(response)
print("Installed Python and TypeScript packages verified durable recovery and unresolved request archival.")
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
