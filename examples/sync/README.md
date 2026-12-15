# Synchronize a workflow and a diagram

A workflow stores a successor as `activity.next`. A diagram draws an arrow between two
vertices. Renaming a step should update the selected vertex without moving it. Drawing
two outgoing arrows should ask the user to resolve the ambiguity before either editor
receives any changes.

This example uses the optional **0.5.1-SNAPSHOT** synchronization libraries. The
[workflow](src/main/vmf/probe/workflow/vmfmodel/Workflow.java) and
[diagram](src/main/vmf/probe/diagram/vmfmodel/Diagram.java) are independent VMF models.
The [Java](java/WorkflowDemo.java) and [C#](csharp/WorkflowDemo.cs) applications
supply the mapping. Each model can be edited, saved and loaded on its own.

## Run the editors

From the repository root, use `gradlew.bat` on Windows or `./gradlew` on Linux.
The Java consumer targets Java 11. The C# consumer uses .NET 10.

```sh
./gradlew :vmf:runJavaSyncDemo
./gradlew :vmf:runCSharpSyncDemo
./gradlew :vmf:verifySync
```

Both console programs export three vertices and one arrow. They also open a second
diagram with a selected vertex at (125, 64), apply edits from each side, reconnect an
arrow and retry after a conflict. The selection and coordinates survive.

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
It assumes both graphs are local. It provides no offline merge or distributed transport.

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
```

For Java, add `eu.mihosoft.vmf:vmf-sync:0.5.1-SNAPSHOT` from Maven local.
For .NET, restore `Mihosoft.Vmf.Sync` from `core/build/sync-packages` and
the matching runtime from `core/build/target-runtimes`. Generate the models
with the same snapshot. Each optional library depends only on its target's VMF runtime.
