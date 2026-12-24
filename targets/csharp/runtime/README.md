# `Mihosoft.Vmf.Runtime`

Official runtime library from [VMF (`github.com/miho/VMF`)](https://github.com/miho/VMF) for C# (.NET 10) models generated from shared VMF model declarations alongside Java, TypeScript, and Python targets.

## Installation

Use the .NET 10 SDK. Replace `X.Y.Z` with the exact version of the VMF generator used for your models.

```sh
dotnet new console -n PanelDemo --no-restore --framework net10.0
cd PanelDemo
dotnet add package Mihosoft.Vmf.Runtime --version "[X.Y.Z]"
```

Copy your generated `Model.g.cs` into the project. The [C# quickstart](https://github.com/miho/VMF/blob/main/docs/targets/csharp.md#install-the-published-runtime)
includes a runnable example. Regenerate the model when declarations or the generator change and match the
runtime to the generator revision.

For unreleased changes, run `./gradlew :vmf:packCSharpRuntime` in the matching VMF checkout. Use
`core/build/target-runtimes/` as a local NuGet source alongside nuget.org. The
[release instructions](https://github.com/miho/VMF/blob/main/docs/RELEASING.md) explain how to test the package in isolation.

## Upgrading from 0.6

Regenerate your models. `root.Edit(action)` keeps live writes when the action throws.
On a [supported tree](https://github.com/miho/VMF/blob/main/docs/observing-models.md#edit-and-rollback),
use `root.AtomicEdit(action)` for silent rollback. A listener failure after commit
leaves the writes in place. Both calls group a successful action into one step
with `UndoHistory` open.

For a valid result, call `root.RequireValid()` at the end of the atomic
body and catch the validation error outside it. A validation-only minimum
allows a list to be empty while you refill it.
`root.VmfChanges.Maintain("name", rule)` registers a synchronous rule on one instance.
[Read about dependent writes, query delegates and replay](https://github.com/miho/VMF/blob/main/docs/observing-models.md#maintain-dependent-properties).

## What's included

VMF includes [Protobuf data exchange](https://github.com/miho/VMF/blob/main/docs/protobuf-and-grpc.md)
for models with a wire lock. Use `SnapshotProtobuf.Read<T>(bytes, ModelSnapshot.Registry)` and
`SnapshotProtobuf.Write(model, ModelSnapshot.Registry)` with a matching generator.

- Managed containment, bidirectional opposite references, cycle checks, builders (`NewBuilder`), and `INotifyPropertyChanged`.
- Managed collections (`ScalarList`, `ScalarSet`, `ScalarMap`, `ContainmentList`, `ContainmentSet`, `ReferenceList`, `ReferenceSet`, `OrderedReferenceSet`) and keyed lookups.
- [Native .NET collection binding](https://github.com/miho/VMF/blob/main/docs/targets/csharp.md#native-collection-binding) on live ordered collections and their read-only views.
- Live read-only views (`AsReadOnly()`) and `@Immutable` value objects.
- Local and recursive change listeners (`VmfChanges`), explicit recording (`ChangeRecorder`) and editor history (`UndoHistory`).
- Reflection (`ModelSnapshot.Reflection`), including uniform `vmf:*` annotations.
- Constraint validation (`Validate()`, `ModelValidator`) and Draft-07 JSON Schema generation (`SnapshotSchema`).
- Reference-aware and plain snapshots in JSON, XML, and YAML (`ModelSnapshot.Write` / `Read` / `WritePlain` / `ReadPlain`), including `@Id` stable references and `@WireName` default/per-format overrides.
- Depth-first graph traversal, visitors, and writable graph cursors (`ModelGraphCursor`).
- Portable change journals (V1 preview) with zero-boilerplate `ModelSnapshot.CreateJournalBinding(...)` for `@Id` models, diff, merge, and feature bundles.

## Usage

Generate C# models from your VMF Java model interfaces (`vmf { targets = ['csharp'] }` in Gradle or `<targets><target>csharp</target></targets>` in Maven), then use the generated namespace and `ModelSnapshot`:

```csharp
using Com.Example.Plant;
using Mihosoft.Vmf.Runtime;

var vessel = new Vessel { Id = "vessel-1", Label = "Feed" };
var plant = new Plant { Id = "plant-1", Name = "Pilot" };
plant.Vessels.Add(vessel);
plant.PrimaryVessel = vessel;

string json = ModelSnapshot.Write(plant);
Plant restored = ModelSnapshot.Read<Plant>(json);

// Zero-boilerplate change journal binding for @Id models:
var binding = ModelSnapshot.CreateJournalBinding("plant.twin", 1);
```

The default journal binding uses model property names. Starting with `0.5.0-preview.3`,
append `.WithWirePropertyNames()` to exchange journal property names with Java's
`.withWirePropertyNames()`. Select the same mode for both recording and replay.

Starting with `0.5.0-preview.4`, use `JournalHistory<T>.Compose(["b"])` to
[export adjacent segments](https://github.com/miho/VMF/blob/main/docs/change-journal.md#export-adjacent-segments)
when the detached ID `b` denotes the same object after a checkpoint rotation.

## Documentation

- [C# language mapping](https://github.com/miho/VMF/blob/main/docs/targets/csharp.md)
- [Portable VMF contract](https://github.com/miho/VMF/blob/main/conformance/portable/CONTRACT.md)
- [Stable IDs (`@Id`), wire names (`@WireName`), and `vmf:*` reflection](https://github.com/miho/VMF/blob/main/docs/stable-ids-and-reflection.md)
