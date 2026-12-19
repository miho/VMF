# Typed properties in Java, C#, TypeScript and Python

The 0.5.1 snapshot generates a property descriptor for each effective model property.
Use one descriptor to read a value, write it where allowed, observe changes and inspect
metadata. Generate the models and use the runtime from the same VMF snapshot.

## Observe a gauge

The [Panel model](../examples/journal-interop/src/main/vmf/probe/plant/vmfmodel/Panel.java)
contains gauges. A gauge's level has one logical identity, `probe.plant.Gauge.levelMm`.
The JSON key is `level_mm` and the journal key in wire-name mode is `reading`.

### Java

```java
var gauge = Gauge.newInstance();
var level = Gauge.Properties.levelMm;
var subscription = level.observe(gauge, change ->
        System.out.println(change.oldValue() + " -> " + change.newValue()));
try {
    double previous = level.get(gauge);
    level.set(gauge, previous + 1.0);
} finally {
    subscription.unsubscribe();
}
```

### C#

```csharp
var gauge = new Gauge();
var level = Gauge.Properties.LevelMm;
using var subscription = level.Observe(gauge, change =>
    Console.WriteLine($"{change.OldValue} -> {change.NewValue}"));
level.Set(gauge, level.Get(gauge) + 1.0);
```

Each example prints the transition from zero to one. The native setter, a typed write
and a dynamic write use the same event stream. Normal rules for rejected edits,
inverse links, undo and journal recording apply. A subscription does not start recording.

### TypeScript

```ts
import { Gauge, GaugeProperties } from "./probe/plant/model.g.js";

const gauge = new Gauge();
const level = GaugeProperties.levelMm;
const stop = level.subscribe(gauge, e => console.log(e.oldValue, e.newValue));
try {
    level.set(gauge, level.get(gauge) + 1);
} finally {
    stop();
}
```

### Python

```python
from probe.plant.model import Gauge, GaugeProperties

gauge = Gauge()
level = GaugeProperties.level_mm
stop = level.subscribe(gauge, lambda e: print(e.old_value, e.new_value))
try:
    level.set(gauge, level.get(gauge) + 1)
finally:
    stop()
```

These languages export descriptor groups alongside the model classes. If another
declaration occupies the group name, the generator appends underscores. Use
`ReadOnlyGaugeProperties` for live projections. Select an existing event with
`level.select(change)` or subscribe to compatible owners under a root with
`level.subscribeRecursive(panel, listener)` or `level.subscribe_recursive(panel, listener)`.
Both calls return a function that disconnects the subscription. Collection events
retain `values`, `replaced`, `indices` and `keys` from the native observer.

`level.declarationId` and `level.declaration_id` preserve the qualified logical name
even when the member has a different spelling. `level.bind(gauge)` returns the
effective reflection property. For an open generic group, use
`SeriesProperties<string>().latest` or `SeriesProperties[str]().latest`.
TypeScript and Python erase type arguments at runtime. Use a closed generated
owner such as `LabelsProperties.latest` to filter a tree with mixed specializations.

## Select changes across a tree

For live updates, call `level.observeRecursive(panel, listener)` in Java or
`level.ObserveRecursive(panel, listener)` in C#. The selector follows the containment
tree. Another model's `levelMm` is ignored unless its owner implements the selected
contract. A base descriptor also accepts a compatible narrowing in a descendant.
Use the more specific descriptor to restrict the owner and get the narrowed value type.

To redraw once after a group of edits, filter [completed edits](observing-models.md#explicit-edit-completion).
For example, count level changes while ignoring changes to the panel's own ID.

```java
var panel = Panel.newInstance();
Panel.Properties.gauges.get(panel).add(gauge);
var completion = panel.vmf().changes().afterEdit(batch -> {
    long count = batch.changes().stream().filter(level::matches).count();
    if (count > 0) System.out.println(count);
});
try {
    panel.vmf().edit(() -> {
        panel.setId("panel");
        level.set(gauge, 2.0);
    });
} finally {
    completion.unsubscribe();
}
```

```csharp
var panel = new Panel();
Panel.Properties.Gauges.Get(panel).Add(gauge);
using var completion = panel.VmfChanges.AfterEdit(batch =>
{
    int count = batch.Changes.Count(level.Matches);
    if (count > 0) Console.WriteLine(count);
});
panel.Edit(() =>
{
    panel.Id = "panel";
    level.Set(gauge, 2.0);
});
```

These snippets continue the first examples. The panel now owns the gauge. Every
matching change counts, including a second write that restores an earlier value.

For a live count or a warning maintained from a typed property, see
[incremental queries and validation](incremental-queries.md). The optional libraries
use these same descriptors to select which objects to reevaluate at edit completion.

## Which operations are available?

| Property | Access |
|---|---|
| Writable scalar or model reference | Get, set, inspect and observe the old and new values |
| Getter-only declaration | Get, inspect and observe. A concrete declaration can provide a writable refinement. |
| Managed list, set or map | Get the live collection and edit it through its own operations. Observe membership or entry deltas. |
| Immutable model | Get and inspect. Construct a new value with the native constructor or builder. |
| Read-only view | Get, inspect and observe with projected owners and payloads. Model references stay read-only. |

Add a gauge with `Panel.Properties.gauges.get(panel).add(gauge)` or
`Panel.Properties.Gauges.Get(panel).Add(gauge)`. The collection descriptor has no
replacement setter. Java list deltas expose `added()`, `removed()`, `addedIndices()` and
`removedIndices()`. Set deltas expose membership, with indices where the underlying
event has them. Java map deltas carry added and removed maps. C# `Added` and `Removed`
contain typed entries with `Value`, `Index` and `Key`. An unordered set has no position.
A replacement can contribute both a removal and an addition.

Use `ReadOnlyPanel.Properties.gauges` in Java and `Panel.ReadOnlyProperties.Gauges`
in C# with a projected panel. On Java, the projected list retains its native `VList`
API and rejects mutations at runtime. The projected gauge type has no setter.
For recursive observation of a read-only tree, use its read-only descriptor.

## Reflection, generics and names

- Java `level.declarationId()` and C# `level.DeclarationId` return the same string.
  An inherited declaration retains its origin. An explicit redeclaration has its
  own identity. The identity is a model name and can change when a model is renamed.
- `level.property(gauge)` and `level.Property(gauge)` return the existing reflection
  property bound to this owner. Metadata follows its effective declaration and
  [wire names](stable-ids-and-reflection.md). Java `metadata(gauge)` exposes a detached
  description. C# `Metadata` refers to the generated type catalog. String-based
  property lookup and listeners remain available for dynamic consumers.
- On the [generic Workshop model](../examples/csharp-workshop/src/main/vmf/eu/mihosoft/vmf/example/workshops/vmfmodel/Catalog.java),
  select `Catalog.Properties.featured` or `Catalog.Properties.Featured` on the concrete
  type. For the generic declaration, use `Shelf.Properties.featured(Instrument.class)`
  or `Shelf<Instrument>.Properties.Featured`. Keep the Java result to reuse it.
  Its class tokens distinguish closed applications during recursive observation.
  A covariant .NET read-only interface can expose only a type parameter's upper
  bound. When the compiler cannot distinguish specializations, a mismatched direct
  access throws `ArgumentException` and recursive observation excludes that owner.
- Where `Properties` would hide a model name, a type parameter or a C# member, look
  for `VmfProperties` in completion. Additional collisions are escaped. A Java
  keyword gains an underscore prefix. The logical name stays unchanged.

## Verification and cost

Run `./gradlew :vmf:verifyTypeScriptProperties :vmf:verifyPythonProperties :vmf:verifySync`
for inheritance, generics, projected events and the workflow example. The TypeScript
compiler also checks negative call sites. The Python examples contain corresponding
[static checks](../conformance/sync/properties.py). With mypy installed, run the following
from the repository root after generation. On Windows, separate entries in
`MYPYPATH` with a semicolon.

```sh
export MYPYPATH=targets/python/runtime/src:targets/python/sync/src:examples/sync/python:examples/sync/build/local/python/workflow:examples/sync/build/local/python/diagram:conformance/portable/build/generated/python
python -m mypy --explicit-package-bases --follow-imports=silent --warn-unused-ignores \
  conformance/portable/python/properties.py conformance/sync/properties.py
```

Run `./gradlew :vmf:verifyPropertyDescriptors` from the repository root with the Java
toolchains and .NET 10 SDK. The [Java](../conformance/descriptors/PanelAccess.java)
and [C#](../conformance/descriptors/PanelAccess.cs) consumers run first. A second
compilation enables the marked invalid statements and checks for a compiler error
on every marked line. The [extended contract](../conformance/portable/CONTRACT.md#typed-properties-extended-preview)
links the paired runtime tests. The full command is `./gradlew :vmf:verifyCSharpConformance`.

Static descriptors hold getter and setter functions and type metadata. They never
bind a model until the caller supplies one. A subscription or a bound reflection
property can retain an owner. Dispose of subscriptions when the observer is finished.

The table reports bytes for two Windows builds of the same declarations, before
and after enabling descriptors in the 0.5.1 snapshot. Java counts all generated
source and uncompressed class files compiled with JDK 11. C# counts generated source
and the .NET 10 Release model DLL. Both exclude runtime libraries.

| Example | Java source | Java classes | C# source | C# DLL |
|---|---:|---:|---:|---:|
| Panel | 159,843 → 162,350 | 117,169 → 125,559 | 34,807 → 38,198 | 25,600 → 27,648 |
| Workshop | 683,601 → 698,062 | 535,758 → 582,157 | 111,561 → 129,457 | 59,392 → 70,144 |

After warmup, three runs of 50,000 new gauges each showed the same allocation
before and after the change, about 80 bytes per Java instance and 112 bytes per
.NET instance. The probe used per-thread allocation counters and a volatile sink.
It measures construction only. It excludes first use of the descriptor holder,
generic Java factory calls, subscriptions and event delivery.
