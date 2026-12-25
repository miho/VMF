# C# language mapping

This guide describes the [0.7 development build](../0.7.md).
Use the matching generator and runtime for all examples. Commands explicitly
marked 0.6.0 install the current stable release.

How the rules of the [portable contract](../../conformance/portable/CONTRACT.md) appear in the generated C#
API. Rule ids (T1, C2, ...) refer to the contract.

Generated models must also pass the [.NET NativeAOT and trimming checks](../../conformance/aot/README.md).

Portable modules include core, views, events, history, reflection, equality-modes, json, validation, collections,
externals, behavior, traversal.

All four targets implement [Protobuf v1 snapshots](../protobuf-and-grpc.md) (P),
[portable journals](../../conformance/portable/CONTRACT.md#portable-journal-profile)
(JP1–JP6, JSON and typed Protobuf) and the [modeling extensions](../../conformance/portable/CONTRACT.md#modules)
for edits, incoming references, typed properties, queries and local sync.
Java and C# also implement XML and YAML snapshots (M, Y) and the
[extended journal profile](../../conformance/portable/CONTRACT.md#extended-journal-profile)
(D1–D12, JSON, YAML and XML). Both journal profiles are previews.
Use `JournalJson`, `JournalYaml` and `JournalXml` for text documents and
`JournalProtobuf` for portable binary records in `Mihosoft.Vmf.Runtime`.

## Generating

The Gradle plugin generates C# with `vmf { targets = ['csharp'] }` (into
`build/generated-src/vmf-main-csharp`), the Maven plugin with `<targets><target>csharp</target></targets>`
(into `target/generated-sources/csharp-vmf`); from code, `VMF.generate(GenerationTarget.CSHARP, outputDir,
sourceFiles...)` does the same. Each model namespace becomes one `Model.g.cs`: `eu.mihosoft.vmf.portable.tree`
becomes the namespace `Eu.Mihosoft.Vmf.Portable.Tree` in `Eu/Mihosoft/Vmf/Portable/Tree/Model.g.cs`. Each
namespace has a static `ModelSnapshot` class for documents, reflection and copies.

### Build a model library during dotnet build

The [MSBuild example](../../examples/csharp-generation/README.md) uses the private
[`Mihosoft.Vmf.Generation` build package](../../targets/csharp/generation/README.md) to compile the
shared Java declarations directly into a C# library. Run `dotnet build` and `dotnet pack` in
the library project. Applications consuming its NuGet package need only .NET.

<a id="install-the-published-preview"></a>

### Install the published runtime

These commands target the published 0.6 release. For the 0.7 candidate,
use the matching local NuGet package, [regenerate the model](../undo-history.md#migration)
and keep the generator and runtime versions identical.

Use the .NET 10 SDK with the [VMF 0.6.0 generator](https://github.com/miho/VMF/tree/v0.6.0)
and [Mihosoft.Vmf.Runtime 0.6.0](https://www.nuget.org/packages/Mihosoft.Vmf.Runtime/0.6.0).

```sh
dotnet new console -n PanelDemo --no-restore --framework net10.0
cd PanelDemo
dotnet add package Mihosoft.Vmf.Runtime --version 0.6.0
```

For manual integration, link the generated file from the Java project's output in the application project.
Adjust the path to the model project and run its generation task before compiling.

```xml
<ItemGroup>
  <Compile Include="../Model/build/generated-src/vmf-main-csharp/**/*.cs" />
</ItemGroup>
```

With the
[Panel declarations](../../examples/journal-interop/src/main/vmf/probe/plant/vmfmodel/Panel.java),
replace `Program.cs` with the following and run `dotnet run`.

```csharp
using Probe.Plant;
var gauge = new Gauge { Id = "gauge-1", LevelMm = 1.25 };
Console.WriteLine(ModelSnapshot.WritePlain(gauge));
// {"id":"gauge-1","level_mm":1.25}
```

### Use a development build

Regenerate `Model.g.cs` after changing the declarations or generator and use the runtime from the same
revision. From the VMF checkout, `./gradlew :vmf:packCSharpRuntime` writes the package to
`core/build/target-runtimes/`. In a .NET project, register that directory as a local NuGet source alongside
nuget.org and install the exact package version. Use a fresh cache or a unique prerelease version when
repacking a snapshot. The [isolated consumer](../../examples/journal-interop/README.md) does this automatically
with `./gradlew :vmf:verifyPackedCSharpRuntime`. See the [release instructions](../RELEASING.md).

## Types and values (T)

| Model | C# |
|---|---|
| model type `X` | `sealed class X` |
| create an object | `new X()`, an object initializer, or `X.NewBuilder().WithName("a").Build()` |
| `@InterfaceOnly` type | `abstract class`; with several supertypes, an `I<Name>` interface |
| property declared again (T7) | one property; a narrowed getter or relationship end is a `new` property of the subtype |
| generic type (T8) | a generic class (`Series<T>`, `NumericSeries<N>` for `Number` bounds); a subtype binds the arguments (`Temperatures : NumericSeries<double>`) |
| property `name` | property `Name` |
| `int`, `long`, `double`, `boolean` | `int`, `long`, `double`, `bool`; boxed Java types become nullable (`int?`) |
| `byte`, `short`, `float`, `char` | `sbyte`, `short`, `float`, `char` (T6) |
| `String` | `string?` |
| list property (`T[]`) | `ScalarList<T>`, `ContainmentList<TOwner, TChild>` or a reference list, each with `Add`, `Insert`, `RemoveAt`, `Clear` and an indexer |
| `@DefaultValue` | the initial value of new objects |

Generated classes also implement `INotifyPropertyChanged`.

## Typed properties (A, preview)

`Gauge.Properties.LevelMm` exposes typed access to a mutable gauge.
`Gauge.ReadOnlyProperties.LevelMm` accepts its read-only view. Either descriptor
can select changes in a completed edit. See [typed properties](../typed-properties.md)
for collection deltas and native subscriptions.

## Incremental queries (W, preview)

The optional `Mihosoft.Vmf.Query` library offers `ModelQuery.From<Gauge>(panel, ModelSnapshot.Reflection)`.
Use `using` to dispose the observation. See the [C# example](../incremental-queries.md#c)
and [comparison with LINQ](../incremental-queries.md#native-net-binding).

## Model synchronization (S, preview)

Use `Mihosoft.Vmf.Sync` for two independent VMF models. The
[workflow demo](../../examples/sync/csharp/WorkflowDemo.cs) uses typed descriptors,
connection delegates and a disposable session. See the [guide](../../examples/sync/README.md).

For V1 journal exchange, `JournalSession<T>.FromCheckpoint` starts a private
replica using the generated registry and journal binding. Use `Checkpoint()`
to export committed state and `Recover(value)` to catch up after missing frames.
Use `JournalSession<T>.OpenClient` for the initial save and
`JournalSession<T>.ResumeClient` with a stored `JournalClientState<T>` and a synchronous
`ClientStore<T>` to [restore an outstanding request](../../advanced/sync/transport/README.md#restart-a-client).
The [gRPC client](../../advanced/sync/transport/csharp/Program.cs) demonstrates the transport.

## Collections (K)

| Model | C# |
|---|---|
| `Set<T>` of scalars | `ScalarSet<T>` with `Add`, `AddRange`, `Remove`, `Clear`, `Contains` and `Count` |
| `@Multiplicity(kind = ORDERED_SET)` list | `ScalarList<T>` or `OrderedReferenceSet<T>` that holds each element once |
| `@Multiplicity(upper = n)` list of scalars | `ScalarList<T>` that rejects edits beyond `n` |
| `VMap<K, V>` | `ScalarMap<TKey, TValue?>`: `Put` (inserts or replaces in place), `Add` (rejects a present key), `PutAll`, `Remove`, `Clear`, the indexer and `TryGetValue`; an `IReadOnlyDictionary` in insertion order |
| `Set<T>` of model objects | `ReferenceSet<T>`, also with an opposite; `@Contains Set<T>` is a `ContainmentSet<TOwner, TChild>` |
| `@Contains @Keyed(by = "sku")` | a keyed `ContainmentList` (or `ContainmentSet`) and `owner.FindItemsBySku(key)` returning the entry or `null` |
| in a read-only view or an `@Immutable` type | `IReadOnlyScalarSet<T>`, `IReadOnlyScalarList<T>` and `IReadOnlyDictionary<TKey, TValue>` |
| `@DefaultValue` of a collection (K12) | the content of a new object's collection, applied after the construction hook |

### Native collection binding

VMF 0.6.0 exposes `INotifyCollectionChanged` and `INotifyPropertyChanged` on live ordered
collections and their read-only projections. This covers scalar and reference lists, containment
lists, keyed lists and ordered sets. Bind WPF directly to `workshop.Stations` or
`workshop.AsReadOnly().Stations`. To observe a read-only list in application code, use its native
interface even when the generated getter returns `IReadOnlyList<T>`.

```csharp
using System.Collections.Specialized;
using Eu.Mihosoft.Vmf.Example.Workshops;

var workshop = new Workshop();
var stations = (INotifyCollectionChanged)workshop.AsReadOnly().Stations;
NotifyCollectionChangedEventHandler log = (_, change) => Console.WriteLine(change.Action);
stations.CollectionChanged += log;
workshop.Stations.Add(new Station { Name = "Inspection" }); // Add
stations.CollectionChanged -= log;
```

Each committed list edit raises `Count` if its size changed, then `Item[]`, then one collection event.
Single-item edits use indexed `Add`, `Remove` or `Replace`. An explicit `Move` reports the original
and final index, including on native undo and redo. Other multi-item edits use `Reset` so WPF can
refresh without range support. Use `list.AddListener(...)` for the indexed VMF entries of a bulk edit.
Rejections, duplicate set insertions and unchanged slots produce no binding events. Model elements
are compared by identity. The read-only event sender is the subscribed view and its model payloads
are read-only. Unordered sets and maps keep their own VMF observation APIs.

Binding callbacks run synchronously on the writer thread after existing VMF callbacks and recording
for that list edit. They need no edit scope. An old owner's removal can still precede assignment of the
new parent. Reentrant writes notify immediately, so later handlers can see a newer state. A throwing
handler leaves the edit applied. Delivery continues and the first error propagates, with later errors
available through `ModelChanges.GetSuppressedObserverExceptions`. The last handler removal disconnects
the binding. Keep UI-bound writes on the UI thread.

See the [WPF smoke test and incremental LINQ example](../../examples/csharp-binding/README.md).

## Containment and references (C, R)

Setting a containment property or adding to a containment list moves the child: it leaves its previous owner,
and its container property changes with it. Opposite references are kept consistent on both sides. An edit
the contract rejects throws an exception and leaves the model unchanged; the exception type is not part of the
contract.

Use `ModelSnapshot.Reflection.FindUsages(root, target)` to check incoming references once or
`ModelSnapshot.Reflection.IndexReferences(root)` in a `using` block for repeated lookups (I1–I3).

## Equality and copies (Q, N)

| Rule | C# |
|---|---|
| content equality (Q1) | `x.ContentEquals(y)`, `x.ContentHashCode()` |
| deep copy (Q3) | `ModelSnapshot.Reflection.DeepCopy(x)` |
| language equality (N2) | `Equals` and `GetHashCode` follow the equality mode |

Without `@VMFEquals` or `@VMFModel(equality = ...)`, `Equals` is reference equality (`INSTANCE`). With
`CONTAINMENT_AND_EXTERNAL` or `ALL`, the class overrides `Equals` and `GetHashCode` with content equality and
implements `IEquatable<X>`. `HashSet` and `Dictionary` then treat content-equal objects of such types as one
key, and an object of such a type must not change while it is a key. The `==` operator is not overloaded; it
stays reference equality for every mode.

## Views (V)

`x.AsReadOnly()` returns an `IReadOnlyX`: get-only properties, read-only list views whose model elements are
read-only views too, and `VmfChanges` for listeners only. `@Immutable` types are classes with get-only
properties, created through the constructor: `new ImmutableType(name: "a")`.

## Events and history (E, H)

| Rule | C# |
|---|---|
| listen | `x.VmfChanges.AddListener(change => ..., ModelChangeScope.Local)` (or `Recursive`, the default) returns an `IDisposable` that removes the listener |
| a change | `ModelChange` with `Source`, `PropertyName`, `Kind`, `OldValue`, `NewValue`; collection changes list the added and removed elements with their indices |
| [group live changes](../undo-history.md#migration) | `x.Edit(action)` keeps applied writes if the action throws |
| [group with rollback](../observing-models.md#edit-and-rollback) | `x.AtomicEdit(action)` silently restores a supported tree if the action throws |
| [validate before commit](../model-validation.md#check-an-edit) | Call `x.RequireValid()` last in the atomic body and catch failures outside it |
| [maintain a dependent value](../observing-models.md#maintain-dependent-properties) | `x.VmfChanges.Maintain("name", rule)` registers one synchronous rule on this instance |
| [read a delegated query](../observing-models.md#read-a-delegated-query) | `x.HasApproval()` reads the tentative state when the model declares `hasApproval` with `query = true` |
| save a transaction | `ChangeRecorder.Capture(x, action)` captures the writes for inspection or checked replay |
| undo, redo | `change.Undo()`, `change.Redo()` |
| [live history](../undo-history.md#c) | `UndoHistory.Open(x, 100)` retains up to 100 steps. Close the session when the editor closes. |
| replay flag | `change.IsReplay` includes inverse notifications caused by native replay |

[Delegated queries](../observing-models.md#read-a-delegated-query) can read tentative values.
Register [maintenance rules](../observing-models.md#maintain-dependent-properties) before editing
to update dependent properties in the same operation. For a single `@Contains`
property, register on the owner. The rule receives `change.NewValue`
after the parent links settle. Clearing the property supplies a null value.

For [edit completion (U1–U11, preview)](../observing-models.md#explicit-edit-completion),
use `x.VmfChanges.AfterEdit(listener)`. Both edit methods take a synchronous action.
One nonempty outer edit gives one completion batch and one step with history open.
An atomic rollback gives neither. A listener failure after commit leaves the writes in place.

`Local` and `Recursive` listeners of one object run in the order they were added (E7). A change reaches the
changed object's listeners first, then the recursive listeners of its container, nearest first, whatever the
order in which they were added (E8). A listener may edit the model: the edit is delivered at once, before the
remaining listeners receive the current change, so a listener called later can receive a change whose new value
is no longer current (E9). Such an edit is recorded after the edit that triggered it, so undoing all recorded
changes restores the starting state (H4). Listeners added or removed during a delivery, exceptions thrown by
listeners and recordings started inside a listener are not specified.

Direct property listeners (`AddDirectPropertyListener`) and raw collection observers (`list.AddListener`)
run in their own registration order around the model listeners, and edits they make can be recorded before the
edit that triggered them.

## Reflection (F)

Use `ModelSnapshot.TypeCatalog.TypeOf(value)!.FindMethod("sum")` to look up a [delegated method](../reflective-methods.md#c) by logical name (F6–F7).

For [dynamic construction](../reflective-construction.md#c), use `ModelSnapshot.TypeCatalog.TypeOf(x)`
or `Find(typeof(Station))`. A concrete declaration exposes `CanInstantiate`, `NewInstance()` and
`NewBuilder().With("name", "a").Build()`.

`ModelSnapshot.Reflection.Reflect(x)` returns the reflection of an object: `Properties` in VMF property order (`F1`),
each with `Name` and `Annotations`, and the type's `Annotations` — including both user `@Annotation` pairs (`F2`) and
reserved `vmf:*` metadata (`F3`, such as `vmf:type:id-property`, `vmf:property:id`, `vmf:wire:type`, `vmf:wire:name`,
`vmf:wire:*:<format>`, `vmf:property:default`, `vmf:constraint:*`). See [Stable IDs, wire names, and reflection](../stable-ids-and-reflection.md).

## Documents (J)

| Document | C# |
|---|---|
| with `@Id` / `@vmf-id` and `@vmf-type` | `ModelSnapshot.Write(x)`, `ModelSnapshot.Read<X>(json)` |
| plain (J5) | `ModelSnapshot.WritePlain(x)`, `ModelSnapshot.ReadPlain<X>(json)` |
| plain, references left out | `ModelSnapshot.WritePlain(x, ReferenceMode.Omit)` |

Mutable types declaring `@Id` (`string` or `Guid`) use their declared `@Id` value directly as the reference target ID
and omit synthetic `@vmf-id` (`J7`, also in XML/YAML and Draft-07 schema); types without `@Id` fall back to synthetic
`@vmf-id`. `Mihosoft.Vmf.Runtime.ReferenceMode` is `Ids`, `Reject` or `Omit`; documents without ids reject references
to mutable objects unless `Omit` is given. Reference-aware snapshots preserve shared immutable instances
and identify members of immutable reference sets (J2). Plain snapshots write every occurrence inline. For
change journals on `@Id` models, `ModelSnapshot.CreateJournalBinding(modelId, version)` (or
`JournalBinding.ForModel(...)`) creates an automatic binding. The default uses journal type aliases and
model property names. To exchange Java journals recorded with `.withWirePropertyNames()`, use
`ModelSnapshot.CreateJournalBinding("Panel").WithWirePropertyNames()` for both recording and replay.
This opt-in is available from `0.5.0-preview.3`. It resolves a journal override first, followed
by the default wire name, legacy rename and model name. A JSON-only override has no effect on a journal.
See the [binding example](../stable-ids-and-reflection.md#choosing-journal-keys).

From `0.5.0-preview.4`, [export adjacent segments](../change-journal.md#export-adjacent-segments)
with `JournalHistory<T>.Compose`. Supply the stable IDs that denote the same object across segments.

## Validation (L)

| Rule | C# |
|---|---|
| validate | `x.Validate()` returns an `IReadOnlyList<ValidationIssue>`; an empty list means valid |
| an issue | `ValidationIssue` with `ModelCode` (`"vmf.range"`) and `ModelPath` (`"/segments/0/start"`) as the contract defines them, `Code` (`"range"`), `Path` (the member path `"Segments[0].Start"`), `Message` and `Severity` |
| with application rules | `ModelValidator.NewBuilder(ModelSnapshot.Reflection).Build().Validate(x)` returns a `ValidationReport` whose `Issues` carry the model code and path as `Code` and `Path` |

Declared constraints report errors. `ModelValidator` can add rules and follow references
(`WithFollowReferences()`); both are outside the contract. `long` ranges are exact, and `float` and `double`
values are compared by their shortest decimal representation, as in Java (L3). A Java-only pattern
(`@Pattern(value = "...", portable = false)`) needs one `@Annotation(key = "vmf:pattern:csharp", value = "...")`
with a .NET regular expression; the generator rejects the model without it. Adding an element beyond the upper
bound of a scalar list throws, as in Java.

## External types (X)

| External type | C# |
|---|---|
| enum | the CLR enum named by `vmf:csharp:external-value-type` on the stub; `ExternalSnapshotCodecs.WithEnum<T>(javaName)` writes the names (X1); a `@DefaultValue` naming a constant needs `vmf:csharp:bind-default` and a partial `CreateDefault<Property>()` |
| `java.util.UUID` | `Guid`, written in the `D` form (lower case) |
| `java.lang.Object` | `object?`: `null`, `string`, `bool`, `int`, `long`, `BigInteger`, `double`, `List<object?>` and `Dictionary<string, object?>` |
| any other type | the type named by `vmf:csharp:external-type` or `vmf:csharp:external-value-type`; the partial `ModelSnapshot.CreateExternalValueCodecs()` registers its codec with `WithValue` (X5); content equality uses `Equals` (X6) |

## Behavior (B)

Each type with delegated methods has a nested `Behavior` interface whose methods take the caller first; a partial
`CreateDefaultBehavior()` creates the default behavior of each object when it first needs it (a `DefaultBehavior`
per binding in hierarchies). `On<Type>Instantiated(caller)` runs in the constructor before the declared defaults
are applied (B3). `x.ReplaceBehavior(behavior)` replaces the behavior of one object and `BehaviorOverride` shows
it (B4); copies and objects read from documents start with the default behavior.

## Traversal (G)

| Rule | C# |
|---|---|
| traverse (G1, G2) | `ModelSnapshot.Reflection.Traverse(x, strategy)` with `ModelTraversalStrategy.ContainmentTree`, `UniqueNode`, or `UniqueProperty` (default); works on read-only views too |
| enter/exit visitor (G3) | `ModelSnapshot.Reflection.Visit(x, onEnter, onExit, strategy)` (default `UniqueNode`) |
| writable cursor (G4–G6) | `ModelSnapshot.Reflection.OpenContainmentCursor(x)` / `OpenGraphCursor(x, strategy)` (default `UniqueNode`): `MoveNext()`, `Current`, `TryPeek(out var next)`, `CanReplace`, `ReplaceCurrent(replacement)`, `CanInsertAfter`, `InsertAfterCurrent(inserted)`; rejects read-only/immutable roots at open time and invalid/stale edits at edit time |

## Target-specific features (outside the portable contract)

In addition to the portable contract, C# provides idiomatic .NET `INotifyPropertyChanged` on mutable models and
read-only views (reporting CLR property names for scalars, containment, inverse containers, and opposite references),
object initializers and builders (`NewBuilder`, `ApplyFrom`/`ApplyTo`), Draft-07 JSON Schema generation, feature
bundles, diff/merge/patches, `ModelValidator` custom rules, shallow copy, list `Sort`/`RemoveWhere`,
`ModelSnapshot.TypeCatalog`, direct property/collection listeners, and `FormatSummary`/`ToString`.
The optional `Mihosoft.Vmf.Grpc` package adds [contextual gRPC marshallers](../protobuf-and-grpc.md#call-a-service-over-grpc).
See [conformance/TEST-AREAS.md](../../conformance/TEST-AREAS.md) for the recorded boundary.
