# Local VMF synchronization for Python

**API status: Preview.** This applies to the entire Sync API, including
`SyncMapping`, `SyncSession` and `JournalSession`. The 0.6.0 package version
matches the VMF runtime. Sync APIs and saved session formats may change
in later releases. Pin matching versions, regenerate models and test your
mappings and saved sessions before upgrading.

This optional library maps two independent generated Python models.

```sh
python -m pip install mihosoft-vmf-sync==0.6.0
```

```python
from vmf_sync import SyncMapping
from probe.workflow.model import Activity, ActivityProperties, Workflow
from probe.diagram.model import Diagram, Vertex, VertexProperties

workflow, diagram = Workflow(), Diagram()
workflow.steps.add(Activity(code="A", title="Plan"))
rules = SyncMapping(
    workflow, workflow.steps, ActivityProperties.code, lambda code: Activity(code=code),
    diagram, diagram.vertices, VertexProperties.key, lambda key: Vertex(key=key),
).field("title", ActivityProperties.title, VertexProperties.caption)

assert rules.transform("left-to-right").ok
with rules.open("both", "reject") as session:
    diagram.vertices[0].caption = "Build"
    result = session.flush()
    assert result.ok and workflow.steps[0].title == "Build"
```

A conflict returns issues without propagating edits. Repair the input and flush
again. If a writer raises, check the models and reconcile before opening a fresh
session. See the [complete workflow example](https://github.com/miho/VMF/tree/main/examples/sync)
for connection adapters, cycles, conversions and explicit deletion policy.

## Journal sessions (preview)

Use `JournalSession.from_checkpoint(journal, root, value)` to start from a
trusted checkpoint. Call `checkpoint()` to export a detached copy of committed
state. Use `recover(value)` to catch up after missed edits. Resolve any pending
proposal first. After a lost reply, retry the exact pending request.

Use `JournalSession.open_client(journal, root, saved, store)` for the initial
save. On restart, call `JournalSession.resume_client` with the current
`JournalClientState` and the same store. Resuming validates the saved edit
without writing it again. The synchronous `store(next_state, unresolved)` must
save the checkpoint and pending document together. If the retry window
expires, inspect the remote state before calling `resolve_pending(newer)`.
The store must archive `unresolved` in the same transaction or abort.

The [gRPC example](https://github.com/miho/VMF/tree/main/advanced/sync/transport)
uses the synchronous `persist` hook on `receive` to save a checkpoint and the
last request and reply together. Both persistence hooks abort on an exception
or an explicit `False` result. The session itself uses the runtime's V1
JSON journal preview and has no transport dependency.
