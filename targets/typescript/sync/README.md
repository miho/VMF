# Local VMF synchronization for TypeScript

**Preview** · All Sync APIs and saved session formats can change, including
`SyncMapping`, `SyncSession` and `JournalSession`. Regenerate models and test
your mappings and saved sessions before upgrading.

## Installation

For the current stable release, use the [Sync installation table](https://github.com/miho/VMF/blob/main/examples/sync/README.md).
It installs the runtime from npm and Sync from the matching release archive.

For versions with both packages on npm, replace `X.Y.Z` with the version
matching your generator.

```sh
npm install --save-exact @mihosoft/vmf-runtime@X.Y.Z @mihosoft/vmf-sync@X.Y.Z
```

A session uses synchronous listeners.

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

## Journal sessions (preview)

Use `JournalSession.fromCheckpoint(journal, root, value)` to start from a
trusted checkpoint. Call `checkpoint()` to export a detached copy of committed
state. Use `recover(value)` to catch up after missed edits. Resolve any pending
proposal first. After a lost reply, retry the exact pending request.

Use `JournalSession.openClient(journal, root, saved, store)` for the initial
save. On restart, call `JournalSession.resumeClient` with the current
`JournalClientState<T>` and the same store. Resuming validates the saved edit
without writing it again. The synchronous `store(next, unresolved)` must
save the checkpoint and pending document together. If the retry window
expires, inspect the remote state before calling `resolvePending(newer)`.
The store must archive `unresolved` in the same transaction or abort.

The [gRPC example](https://github.com/miho/VMF/tree/main/advanced/sync/transport)
uses the synchronous `persist` hook on `receive` to save a checkpoint and the
last request and reply together. Both persistence hooks abort on an exception
or an explicit `false` result. Use synchronous functions for edits and storage.
An async function can start work before it returns a promise. Rejecting that
promise as a callback result cannot undo those external effects.
The session itself uses the runtime's V1
JSON journal preview and has no transport dependency.
