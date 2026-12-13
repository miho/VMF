# C# language mapping

How the rules of the [portable contract](../../conformance/portable/CONTRACT.md) appear in the generated C#
API. Rule ids (T1, C2, ...) refer to the contract.

Claimed modules: core, views, events, history, reflection, equality-modes, json, validation, collections,
externals, behavior, traversal.

Claimed extended modules: xml, yaml, journal (preview). Their rules (M, Y, D) are in the
[extended part of the contract](../../conformance/portable/CONTRACT.md#extended-modules); C# implements them in
`SnapshotXml`, `SnapshotYaml` and the journal classes of `Mihosoft.Vmf.Runtime` (`JournalRecorder<T>`,
`JournalReplayer`, `JournalJson`, `JournalXml`, `JournalYaml`).

## Generating

The Gradle plugin generates C# with `vmf { targets = ['csharp'] }` (into
`build/generated-src/vmf-main-csharp`), the Maven plugin with `<targets><target>csharp</target></targets>`
(into `target/generated-sources/csharp-vmf`); from code, `VMF.generate(GenerationTarget.CSHARP, outputDir,
sourceFiles...)` does the same. Each model namespace becomes one `Model.g.cs`: `eu.mihosoft.vmf.portable.tree`
becomes the namespace `Eu.Mihosoft.Vmf.Portable.Tree` in `Eu/Mihosoft/Vmf/Portable/Tree/Model.g.cs`. Each
namespace has a static `ModelSnapshot` class for documents, reflection and copies.

### Install the published preview

Use the .NET 10 SDK. The tested pair is the [preview.4 generator](https://github.com/miho/VMF/tree/62941ed03fd4eb42bd1002a7c9272095e2c4a1a9)
and [Mihosoft.Vmf.Runtime 0.5.0-preview.4](https://www.nuget.org/packages/Mihosoft.Vmf.Runtime/0.5.0-preview.4).
The earlier preview.1 lacks the metadata API used by per-format `@WireName`.

```sh
dotnet new console -n PanelDemo --no-restore --framework net10.0
cd PanelDemo
dotnet add package Mihosoft.Vmf.Runtime --version 0.5.0-preview.4
```

To discover the newest available preview, use `dotnet add package Mihosoft.Vmf.Runtime --prerelease`
instead of the pinned command. Copy the generated `Model.g.cs` into the project. With the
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

## Containment and references (C, R)

Setting a containment property or adding to a containment list moves the child: it leaves its previous owner,
and its container property changes with it. Opposite references are kept consistent on both sides. An edit
the contract rejects throws an exception and leaves the model unchanged; the exception type is not part of the
contract.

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
| record | `x.VmfChanges.Start()`, `Stop()`; `History` holds the recorded changes |
| undo, redo | `change.Undo()`, `change.Redo()` |

`Local` and `Recursive` listeners of one object run in the order they were added (E7). A change reaches the
changed object's listeners first, then the recursive listeners of its container, nearest first, whatever the
order in which they were added (E8). A listener may edit the model: the edit is delivered at once, before the
remaining listeners receive the current change, so a listener called later can receive a change whose new value
is no longer current (E9). Such an edit is recorded after the edit that triggered it, so undoing all recorded
changes restores the starting state (H4). Listeners added or removed during a delivery, exceptions thrown by
listeners and recordings started inside a listener are not specified.

Direct property listeners (`AddDirectPropertyListener`) and collection observers are not model listeners: they
run in their own registration order around the model listeners, and edits they make can be recorded before the
edit that triggered them.

## Reflection (F)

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
`ModelSnapshot.TypeCatalog`, direct property/collection listeners, and `FormatSummary`/`ToString`. XML and YAML
snapshots and the V1 preview change journals are extended contract modules (`xml`, `yaml`, `journal`) that C# claims.
See [conformance/TEST-AREAS.md](../../conformance/TEST-AREAS.md) for the recorded boundary.
