# Incremental queries and validation

The optional 0.5.1 snapshot libraries maintain a filtered selection and one application
warning over a containment tree. They use VMF's typed properties and edit completion.
An application using only the model runtime creates no query, cache or subscription.
The scope is one observed property per rule (`where` or `warnWhen`). Joins,
multi-hop dependencies and expression evaluation belong in the application.

The [Panel declarations](https://github.com/miho/VMF/blob/main/examples/journal-interop/src/main/vmf/probe/plant/vmfmodel/Panel.java)
contain gauges. The following code tracks readings above 80 millimeters. The limit belongs
to this application. Neither the model nor the generator needs a threshold annotation.

## Java

```java
import eu.mihosoft.vmf.query.VMFQuery;
import probe.plant.Gauge;
import probe.plant.Panel;

// Inside the application
var first = Gauge.newBuilder().withLevelMm(70).build();
var second = Gauge.newBuilder().withLevelMm(90).build();
var panel = Panel.newBuilder().withGauges(first, second).build();
var level = Gauge.Properties.levelMm;

try (var high = VMFQuery.from(panel, Gauge.class)
        .where(level, v -> v > 80)
        .warnWhen(level, v -> v > 80, "gauge.high", "Above 80 mm")
        .observe()) {
    System.out.println(high.count());
    high.onChanged(delta -> System.out.printf("%d high, %d added, %d removed%n",
            high.count(), delta.added().size(), delta.removed().size()));
    panel.vmf().edit(() -> {
        first.setLevelMm(90);
        second.setLevelMm(60);
    });
    high.issues().forEach(System.out::println);
}
```

## C#

```csharp
using Mihosoft.Vmf.Query;
using Mihosoft.Vmf.Runtime;
using Probe.Plant;

var first = new Gauge { LevelMm = 70 };
var second = new Gauge { LevelMm = 90 };
var panel = new Panel();
panel.Gauges.AddRange([first, second]);
var level = Gauge.Properties.LevelMm;

using var high = ModelQuery.From<Gauge>(panel, ModelSnapshot.Reflection)
    .Where(level, v => v > 80)
    .WarnWhen(level, v => v > 80, "gauge.high", "Above 80 mm")
    .Observe();
Console.WriteLine(high.Count);
using var subscription = high.OnChanged(delta =>
    Console.WriteLine($"{high.Count} high, {delta.Added.Count} added, {delta.Removed.Count} removed"));
panel.Edit(() =>
{
    first.LevelMm = 90;
    second.LevelMm = 60;
});
foreach (var issue in high.Issues) Console.WriteLine($"{issue.Path} {issue.Message}");
```

## TypeScript

```ts
import { ModelQuery } from "@mihosoft/vmf-query";
import { Gauge, GaugeProperties, ModelSnapshot, Panel } from "./probe/plant/model.g.js";

const panel = new Panel();
const first = new Gauge(), second = new Gauge();
first.levelMm = 70;
second.levelMm = 90;
panel.gauges.add(first);
panel.gauges.add(second);
const level = GaugeProperties.levelMm;
const high = ModelQuery.from(panel, Gauge, ModelSnapshot.registry)
    .where(level, value => value > 80)
    .warnWhen(level, value => value > 80, "gauge.high", "Above 80 mm")
    .observe();
try {
    console.log(high.count);
    high.onChanged(delta => console.log(high.count, delta.added, delta.removed));
    panel.vmfChanges.edit(() => {
        first.levelMm = 90;
        second.levelMm = 60;
    });
    for (const issue of high.issues) console.log(issue.modelPath, issue.message);
} finally {
    high.close();
}
```

## Python

```python
from vmf_query import ModelQuery
from probe.plant.model import Gauge, GaugeProperties, ModelSnapshot, Panel

first, second = Gauge(level_mm=70), Gauge(level_mm=90)
panel = Panel(gauges=[first, second])
level = GaugeProperties.level_mm
definition = (
    ModelQuery(panel, Gauge, ModelSnapshot.registry)
    .where(level, lambda value: value > 80)
    .warn_when(level, lambda value: value > 80, "gauge.high", "Above 80 mm")
)
with definition.observe() as high:
    print(high.count)
    high.on_changed(lambda delta: print(high.count, delta.added, delta.removed))
    with panel.vmf_changes.edit():
        first.level_mm = 90
        second.level_mm = 60
    for issue in high.issues:
        print(issue.model_path, issue.message)
```

## Reading the result

All four examples start with one high gauge. The edit adds the first gauge and removes
the second from the result. The count stays at one. The new warning points to
`/gauges/0/levelMm`. It uses the model name even though the JSON key is `level_mm`. The TypeScript and Python
examples expose this logical pointer as `modelPath` and `model_path`. The native `path` is
`gauges[0].levelMm` in TypeScript and `gauges[0].level_mm` in Python.

## What the observer promises

- Select an original model root and a model type. The root itself is eligible.
  Only containment edges extend the scope. Equal-valued instances remain distinct.
  Read-only projections are outside this first version.
- Read `items()` (Java), `Items` (C#) or `items` (TypeScript and Python) for a snapshot of
  matching identities in containment order. The objects themselves remain live.
  Use `count()`, `Count` or `count` respectively to read the cached count.
  Observation computes the initial result. Registering a callback delivers future deltas only.
- An optional filter and an optional warning each declare one typed dependency. A warning
  checks all candidates, even candidates outside the filtered result. The predicates are
  pure functions of their input values. A predicate that throws closes the observation
  and propagates the exception. A throwing result listener leaves the updated query
  available. Other listeners receive the delta before the exception propagates.
- Ordinary setters update the query synchronously. An insertion can initialize the
  new child inside a model listener. The query processes the attachment once recursive
  observation covers that child. Separate operations during reparenting can produce
  several notifications. Group the changes on the observed root for one settled result.
- During an explicit edit on that root, the last completed result stays visible. At
  completion, each affected dependency is evaluated on the final state. A reading
  going from 70 to 90 and back to 70 produces no net membership or diagnostic change.
  Immediate VMF observers and history still see both writes. A failed edit leaves
  applied writes in place. The query updates for those writes before the failure escapes.
- A delta contains additions in current order and removals in previous order.
  `issuesChanged()` (Java), `IssuesChanged` (C#), `issuesChanged` (TypeScript) or
  `issues_changed` (Python) tells callers to reread diagnostics. Moving
  a warning can produce a notification with empty membership lists. A pure reorder
  with unchanged membership and diagnostics produces no membership notification.
- Start observation outside an edit on the selected root. Use a single writer.
  In TypeScript and Python, also start outside any atomic `vmf.edit` block. An existing query
  sees committed writes when the block returns. Rollback leaves the previous result intact.
- Unsubscribe one listener with `unsubscribe()` or `Dispose()` in Java or C#. Call the function
  returned by `onChanged` or `on_changed` in TypeScript or Python. Closing the query
  disconnects all listeners and clears its cached objects and diagnostics. Previously
  returned snapshots and a separately retained query definition can still hold models.

## Choosing the right validation scope

Use the query's warnings for feedback that depends on one declared property. They use
the same `ValidationIssue` in Java and `ValidationDiagnostic` in C# as VMF validation.
In TypeScript and Python, `QueryIssue` extends the native `ValidationIssue` with `object` and
`property`. The caller's application code (such as `gauge.high`) is also the portable issue code.
Each issue contains the current object, property metadata, severity, code, message and
logical JSON Pointer. Obsolete findings disappear when a value changes or an owner leaves.

For a rule that reads another gauge, compares two fields, follows a reference, or reads
a changing external limit, run the full application rule at the required boundary. Java
and C# support configured `ModelValidator` rules. TypeScript and Python applications can
traverse the model and run their own checks alongside `validate()` for declared constraints.
Run full validation before accepting a document. The optional query reports only the rule registered on it.
There is no expression analysis, implicit dependency discovery or join operation.

## Native .NET binding

For a WPF list view, bind to the VMF list directly. For a live LINQ selection over a
list, the optional [NMF Expressions example](https://github.com/miho/VMF/tree/main/examples/csharp-binding/Linq)
uses `WithUpdates().Where(...)`. The mutable and read-only views each report `Add`
and `Remove` when a station switches on and off inside a single edit. Choose that
behavior for immediate UI updates. Choose the VMF query for one net delta at edit
completion, containment scope and property diagnostics. The VMF query depends only
on the matching VMF runtime.

## Build and verification

From the checkout, use `gradlew.bat` on Windows or `./gradlew` on Linux.

```sh
./gradlew :vmf:verifyIncrementalQueries :vmf:verifyPackedQueries
./gradlew :vmf-runtime:publishToMavenLocal :vmf-query:publishToMavenLocal
./gradlew :vmf:packCSharpRuntime :vmf:packCSharpQuery
```

For Java, add `eu.mihosoft.vmf:vmf-query:0.5.1-SNAPSHOT` from Maven local.
For .NET 10, add a project reference to `targets/csharp/query/Mihosoft.Vmf.Query.csproj`
or restore `Mihosoft.Vmf.Query` from `core/build/query-packages` with its runtime
from `core/build/target-runtimes`. Generate models using the same snapshot.
These commands produce local packages.

`:vmf:verifyPackedQueries` installs the local npm and Python artifacts into a fresh consumer.
Use `@mihosoft/vmf-query` and `mihosoft-vmf-query` from `core/build/query-packages` with
the matching `@mihosoft/vmf-runtime` or `mihosoft-vmf-runtime` from `core/build/target-runtimes`.
The npm package uses the application's runtime as a peer dependency. For packaging alone,
run `./gradlew :vmf:packTypeScriptQuery :vmf:packPythonQuery`.

The [TypeScript](../conformance/query/panel-query.ts) and [Python](../conformance/query/panel_query.py)
consumers compare settled results with a fresh filter and a full scan for the warning rule.
Java and C# use configured validators for that comparison.

At 1, 64 and 4,096 gauges, one reading change evaluated one filter and
one rule. An unrelated ID change evaluated neither. Three writes to the same
reading in one edit evaluated each once. Inserting a gauge evaluated only the
new child. Removing it and changing its reading afterward ran neither predicate.
These are counts of predicate calls.
Initial observation traverses the tree. Containment changes rebuild paths and
reuse unaffected rule results. Reading all results can require a scan. The cost
probes also check that closed handles release model instances and subscriptions.
