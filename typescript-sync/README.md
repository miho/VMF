# Local VMF synchronization for TypeScript

Use the optional `@mihosoft/vmf-sync` package with the same snapshot of
`@mihosoft/vmf-runtime` and generated models. Both packages are available as
local development builds. A session uses synchronous listeners and has no
dependency on a network transport.

```ts
import { SyncMapping } from "@mihosoft/vmf-sync";
import { Activity, ActivityProperties, Workflow } from "./workflow/probe/workflow/model.g.js";
import { Diagram, Vertex, VertexProperties } from "./diagram/probe/diagram/model.g.js";

const workflow = new Workflow(), diagram = new Diagram();
workflow.steps.add(Object.assign(new Activity(), { code: "A", title: "Plan" }));
const rules = new SyncMapping(
    { root: workflow, items: workflow.steps, key: ActivityProperties.code,
      create: code => Object.assign(new Activity(), { code }) },
    { root: diagram, items: diagram.vertices, key: VertexProperties.key,
      create: key => Object.assign(new Vertex(), { key }) },
).field("title", ActivityProperties.title, VertexProperties.caption);
if (!rules.transform("left-to-right").ok) throw new Error("Initial conflict");
const session = rules.open("both", "reject");
try {
    diagram.vertices.at(0).caption = "Build";
    const result = session.flush();
    if (result.ok) console.log(workflow.steps.at(0).title);
} finally {
    session.close();
}
```

A conflict returns issues without propagating edits. Repair the input and flush
again. If a writer throws, check the models and reconcile before opening a fresh
session. See the [complete workflow example](https://github.com/miho/VMF/tree/main/examples/sync)
for connection adapters, cycles, conversions and explicit deletion policy.

For two processes starting from the same checkpoint, `JournalSession` stages
a proposal, checks replies and handles a retry of the last request. It uses
the runtime's V1 JSON journal preview and has no transport dependency.
The [gRPC example](https://github.com/miho/VMF/tree/main/examples/sync/transport)
connects a workflow editor to a separate diagram editor.
