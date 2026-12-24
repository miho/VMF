# Synchronize a workflow and a diagram

**API status: Preview.** This applies to the entire Sync API, including
`SyncMapping`, `SyncSession` and `JournalSession`. The Sync package version
matches the VMF runtime. Sync APIs and saved session formats may change
in later releases. Pin matching versions, regenerate models and test your
mappings and saved sessions before upgrading.

A workflow stores a successor as `activity.next`. A diagram draws an arrow between two
vertices. Renaming a step should update the selected vertex without moving it. Drawing
two outgoing arrows should ask the user to resolve the ambiguity before either editor
receives any changes.

## Choose a matching build

This checkout tests the 0.7 snapshot. Use the runtime and Sync packages
from the same build and regenerate the models. Keep the 0.6.0 commands
below with the [0.6.0 example sources](https://github.com/miho/VMF/tree/v0.6.0/examples/sync).
See [0.7 migration](../../docs/0.7.md) for changes to edit calls.

## Install VMF Sync 0.6.0

The table is for the published 0.6 release. For a 0.7 development build,
use the runtime and Sync packages from the same local build. Regenerate
both models and [check how failed edits should behave](../../docs/undo-history.md#migration).

| Target | Dependency |
|---|---|
| Java | `implementation("eu.mihosoft.vmf:vmf-sync:0.6.0")` |
| C# | `dotnet add package Mihosoft.Vmf.Sync --version 0.6.0` |
| TypeScript | `npm install --save-exact @mihosoft/vmf-runtime@0.6.0 @mihosoft/vmf-sync@0.6.0` |
| Python | `python -m pip install mihosoft-vmf-sync==0.6.0` |

The
[workflow](src/main/vmf/probe/workflow/vmfmodel/Workflow.java) and
[diagram](src/main/vmf/probe/diagram/vmfmodel/Diagram.java) are independent VMF models.
The [Java](java/WorkflowDemo.java), [C#](csharp/WorkflowDemo.cs), [TypeScript](typescript/workflow-demo.ts)
and [Python](python/workflow_demo.py) applications
supply the mapping. Each model can be edited, saved and loaded on its own.

Use `SyncMapping` and `SyncSession` when the two models have different shapes.
For recording a single model, start with the [change journal](../../docs/change-journal.md).
The Sync package also offers a separate [preview journal session](../../conformance/portable/CONTRACT.md#journal-sessions-preview)
for coordinating edits to copies of the same model.

## Run the editors

From the repository root, use `gradlew.bat` on Windows or `./gradlew` on Linux.
The Java consumer targets Java 11. The C# consumer uses .NET 10. The other
checks use Node 24 with npm and Python 3.12 with pip.

```sh
./gradlew :vmf:runJavaSyncDemo
./gradlew :vmf:runCSharpSyncDemo
./gradlew :vmf:runTypeScriptSyncDemo
./gradlew :vmf:runPythonSyncDemo
./gradlew :vmf:verifySync
```

The Java and C# programs export three vertices and one arrow. They also open a second
diagram with a selected vertex at (125, 64), apply edits from each side, reconnect an
arrow and retry after a conflict. The TypeScript and Python programs rename a
step from the diagram. All four run the same [editor scenarios](../../conformance/sync/scenarios.json)
in `verifySync`, including conflict repair, identity reuse and preserved layout.

## What agrees

| Workflow | Diagram | Agreement |
|---|---|---|
| `steps` | `vertices` | Match by `code` and `key`. Each key identifies one item per side. |
| `title` | `caption` | Equal text. Either editor can rename an item. |
| `next` | `arrows` | Zero or one outgoing arrow with the corresponding target. |
| | `x`, `y` | The diagram owns the layout. |
| List position | List position | Each editor owns its order. |

A mapping binds two roots, their containment lists, typed key descriptors and factories.
The factories return fresh unattached items with the requested key. A field rule uses two
writable scalar descriptors. A link rule enumerates endpoints and the connection object
to highlight in diagnostics. Its writer receives the source and a target, or a null
target to remove the connection. In this example the diagram writer retargets the
existing arrow by identity. Keys are compared exactly, so `A`, `a` and ` A ` are distinct.
A missing, empty or entirely whitespace key (including nonbreaking spaces) blocks
the plan before any writes. Duplicate keys identify the conflicting objects in
the affected editor. Changing a key is a removal and an addition. To rename an
item, edit its label.

## Four operations

| Operation | Effect |
|---|---|
| `transform` | Populate a new empty destination in the chosen direction. Establish corresponding items before wiring links. |
| `check` | Compare the existing graphs without writing. Return differences and offending objects. |
| `reconcile` | Update the chosen destination in place, keeping matched objects and unmapped fields. |
| `open` and `flush` | Track two initially consistent models. Propagate pending edits at a boundary chosen by the application. |

For a new diagram, pass an empty `Diagram` to the mapping and call `transform`. For an
existing diagram, start with `check` or `reconcile`. The following excerpts use
the example's mapping function. The application supplies `workflow` and `diagram`.

### Java

```java
var rules = WorkflowDemo.mapping(workflow, diagram);
var initial = rules.reconcile(Direction.LEFT_TO_RIGHT, Deletion.REJECT);
if (!initial.ok()) throw new IllegalStateException(initial.issues().toString());
try (var session = rules.open(Propagation.BOTH, Deletion.REJECT)) {
    workflow.getSteps().get(0).setTitle("Prepare");
    var result = session.flush();
    for (var issue : result.issues()) System.out.println(issue.code() + " " + issue.key());
}
```

### C#

```csharp
var rules = WorkflowDemo.Mapping(workflow, diagram);
var initial = rules.Reconcile(Direction.LeftToRight, Deletion.Reject);
if (!initial.Ok) throw new InvalidOperationException(initial.Issues[0].Code);
using var session = rules.Open(Propagation.Both, Deletion.Reject);
workflow.Steps[0]!.Title = "Prepare";
var result = session.Flush();
foreach (var issue in result.Issues) Console.WriteLine($"{issue.Code} {issue.Key}");
```

### TypeScript

```ts
const rules = mapping(workflow, diagram);
const initial = rules.reconcile("left-to-right", "reject");
if (!initial.ok) throw new Error(initial.issues[0].code);
const session = rules.open("both", "reject");
try {
    workflow.steps.at(0).title = "Prepare";
    for (const issue of session.flush().issues) console.log(issue.code, issue.key);
} finally {
    session.close();
}
```

### Python

```python
rules = mapping(workflow, diagram)
initial = rules.reconcile("left-to-right", "reject")
if not initial.ok:
    raise ValueError(initial.issues)
with rules.open("both", "reject") as session:
    workflow.steps[0].title = "Prepare"
    for issue in session.flush().issues:
        print(issue.code, issue.key)
```

## Editing and recovery

- Choose the initial reconciliation direction and the session direction independently.
  In a one-way session the source is authoritative. The next flush repairs destination
  drift, subject to the deletion policy. A two-way session compares both edits with
  the last successful agreement. Independent edits combine. Identical results agree.
- Choose `Reject` to block propagated deletions or `Propagate` to allow them.
  This covers unmatched items and removal of an existing connection. An editor
  deleting an item must also remove or redirect its connections. A plan with a
  dangling endpoint or an ambiguous branch cannot apply.
- Use `field` with explicit forward and reverse conversions when value representations
  differ. A reverse conversion must reproduce its input when converted forward.
  Use `forward` for a lossy operation such as uppercasing. In a two-way session an
  incompatible reverse edit to this field returns `one-way`.
- Use a single writer. Finish the user operation on both graphs before calling
  `flush`. A VMF edit on a single root can group several changes. It does not
  automatically flush the other editor. Use pure conversions. Link readers describe
  structural connections independently of mapped scalar values.
- A reported conflict leaves **all** proposed writes pending. Inspect the issue's
  code, rule, key, objects and logical properties. Correct the model and flush the
  same session again. A check or failed plan writes nothing. The application can
  keep the user's changes visible throughout.
- Application code can throw while creating an object or applying a write. The
  exception escapes and a failing flush closes the session. Applied writes may remain.
  Fix the callback, inspect both models with `check`, choose a repair direction,
  reconcile, then open a fresh session. Closing without flushing discards tracking
  and leaves both graphs as they are.

## Cost and scope

The initial comparison and structural edits scan the two graphs. A flush that only
changes a mapped scalar examines its affected keys. Unrecognized edits, including a
layout change, can trigger a full comparison. The first version covers one pair of
keyed lists per mapping with scalar fields and directed, single-successor link rules.
Each mapping works with two local graphs. The optional journal session exchanges
edits to one of them with a peer. Offline merge remains outside this preview.

The [shared tests](../../conformance/sync/scenarios.json) check graph outcomes,
diagnostics and observed property changes. With 1, 64 and 4,096 pairs, renaming
one item examined one key, ran one conversion, scanned no connections and produced
one caption write in each language. A fresh comparison ran 1, 64 and 4,096 conversions
respectively. These counts measure work in the mapping. A write count reports applied
mapping operations, while a native setter may emit extra VMF events.

## Use the local packages

```sh
./gradlew :vmf-runtime:publishToMavenLocal :vmf-sync:publishToMavenLocal
./gradlew :vmf:packCSharpRuntime :vmf:packCSharpSync
./gradlew :vmf:packTypeScriptSync :vmf:packPythonSync :vmf:verifyPackedSync
```

For Java, add `eu.mihosoft.vmf:vmf-sync:0.7.0-SNAPSHOT` from Maven local.
For .NET, restore `Mihosoft.Vmf.Sync` from `core/build/sync-packages` and
the matching runtime from `core/build/target-runtimes`. Generate the models
with the same version. Install [`@mihosoft/vmf-sync`](../../targets/typescript/sync/README.md)
or [`mihosoft-vmf-sync`](../../targets/python/sync/README.md) from `core/build/sync-packages`
with its matching runtime from `core/build/target-runtimes`. The `verifyPackedSync`
task [stages Sync separately](../../docs/RELEASING.md#sync-packages), installs
the .NET, TypeScript and Python packages in a temporary directory and runs the editors.
Each optional library depends only on its target's VMF runtime.

For an application that sends edits between processes, see the
[advanced transport example](../../advanced/sync/transport/README.md).
