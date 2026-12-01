# `Mihosoft.Vmf.Runtime`

Official runtime library from [VMF (`github.com/miho/VMF`)](https://github.com/miho/VMF) for C# (.NET 10) models generated from shared VMF model declarations alongside Java, TypeScript, and Python targets.

## Installation

```bash
dotnet add package Mihosoft.Vmf.Runtime
```

> **Version lockstep:** Generated C# models (`Model.g.cs`) and `Mihosoft.Vmf.Runtime` belong to the same VMF version. When upgrading VMF, regenerate your models and update `Mihosoft.Vmf.Runtime` to the matching version.

## What's included

- Managed containment, bidirectional opposite references, cycle checks, builders (`NewBuilder`), and `INotifyPropertyChanged`.
- Managed collections (`ScalarList`, `ScalarSet`, `ScalarMap`, `ContainmentList`, `ContainmentSet`, `ReferenceList`, `ReferenceSet`, `OrderedReferenceSet`) and keyed lookups.
- Live read-only views (`AsReadOnly()`) and `@Immutable` value objects.
- Local and recursive change listeners, recording, and undo/redo history (`VmfChanges`).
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

## Documentation

- [C# language mapping](https://github.com/miho/VMF/blob/main/docs/targets/csharp.md)
- [Portable VMF contract](https://github.com/miho/VMF/blob/main/conformance/portable/CONTRACT.md)
- [Stable IDs (`@Id`), wire names (`@WireName`), and `vmf:*` reflection](https://github.com/miho/VMF/blob/main/docs/stable-ids-and-reflection.md)
