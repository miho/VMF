# Local VMF synchronization for Python

This optional snapshot library maps two independent generated Python models. Install
the matching `mihosoft-vmf-runtime` and `mihosoft-vmf-sync` wheels. Both are local
development builds. Generate your models with the same VMF snapshot.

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
