# VMF Workshop in Java, C#, TypeScript, and Python

The example generates all four targets from [Workshop and Station](src/main/vmf/eu/mihosoft/vmf/example/workshops/vmfmodel/Workshop.java),
[Catalog](src/main/vmf/eu/mihosoft/vmf/example/workshops/vmfmodel/Catalog.java),
and [ExternalInventory](src/main/vmf/eu/mihosoft/vmf/example/workshops/vmfmodel/ExternalInventory.java).
Use the repository Gradle wrapper with the VMF Java toolchains, a .NET SDK
that can build and run .NET 10, Node.js 20 or newer with npm, and Python 3.10
or newer. The TypeScript check installs the compiler from its lockfile. Both
the TypeScript and Python runtimes have no third-party runtime dependencies.

From the repository root, run

```shell
./gradlew :vmf:verifyPythonWorkshop
```

Use `gradlew.bat` on Windows. `:vmf:verifyPythonWorkshop` generates, runs, and
exchanges reference-aware and plain JSON across all four targets (Java, C#,
TypeScript, and Python). Use `:vmf:verifyTypeScriptWorkshop` for the three-way
Java/C#/TypeScript check without Python, `:vmf:verifyCSharpSnapshots` for a
Java and C# check without Node or Python, or `:vmf:verifyCSharpWorkshop` for
their in-memory graph comparison.

## Reference-aware snapshots

The Workshop fixture contains both workshops under one site. A favorite
reference can then point to a station in either workshop. The Catalog fixture
uses `Shelf<T extends Product>` instantiated with `Instrument`, with a
`Thermometer` subtype in the collection. The readers restore the concrete
subtype and the original identity of the featured item. They accept forward
references and reject duplicate, dangling, and wrong-type IDs.

In C#, use the generated `ModelSnapshot.Write(root)` and
`ModelSnapshot.Read<Catalog>(json)`. In TypeScript, use
`ModelSnapshot.write(root)` and `ModelSnapshot.read(json, Catalog)`.
In Python, use `ModelSnapshot.write(root)` and
`ModelSnapshot.read(json_text, Catalog)`.
In Java, register the VMF Jackson module with
`withReferences(true).withModelWireTypeAliases(Catalog.class)`.

Declare a stable subtype or property wire name once with `@WireName("...")` (and
repeat with `format = WireName.XML` / `WireName.JSON` / `WireName.YAML` /
`WireName.JOURNAL` or a custom format when a specific format needs a different
name). The Catalog fixture uses `@WireName("items")` for the inherited `products`
property; legacy `@Annotation(key = "vmf:wire:type", ...)` and `vmf:jackson:rename`
remain supported for backward compatibility.

The codecs share `@vmf-type` and document-local `@vmf-id` conventions. Use the
expected root type when reading a snapshot. C#, TypeScript, and Python expect
canonical JSON scalar tokens. [VMF Jackson format](../../jackson/README.md#reference-aware-json-and-schema)

## Plain external JSON

The [inventory fixture](fixtures/inventory.json) uses an external schema
with fields such as `warehouse_id`, `stock_items`, and `part_no`.
All four readers build typed objects from it, and all four writers
reproduce its JSON shape and values, including zero and false, without
adding VMF metadata.

Use the standard VMF Jackson module with reference mode disabled for the
inventory. In C#, use `ModelSnapshot.ReadPlain<ExternalInventory>(json)`
and `ModelSnapshot.WritePlain(inventory)`. In TypeScript, use
`ModelSnapshot.readPlain(json, ExternalInventory)` and
`ModelSnapshot.writePlain(inventory, ExternalInventory)`. In Python, use
`ModelSnapshot.read_plain(json_text, ExternalInventory)` and
`ModelSnapshot.write_plain(inventory, ExternalInventory)`.

Plain mode uses the supplied root type and the model's declared containment
types. The C#, TypeScript, and Python plain writers reject subtypes that need a
discriminator. All four writers reject a populated non-owning reference to a
mutable model object unless you ask them to leave it out: Java
`withReferences(VMFJacksonModule.ReferenceMode.OMIT)`, C#
`ModelSnapshot.WritePlain(model, ReferenceMode.Omit)` (and the
`WriteWithoutReferences`, XML and YAML variants), TypeScript
`ModelSnapshot.writePlain(model, Type, "omit")`, Python
`ModelSnapshot.write_plain(model, Type, "omit")`. Use reference-aware snapshots
to keep the references. Java's default mapper retains its existing
polymorphism behavior.

## Generate your own model

Call the Java API with the desired target and one model package per invocation.

```java
VMF.generate(GenerationTarget.CSHARP, outputDirectory, modelSourceFiles);
VMF.generate(GenerationTarget.PYTHON, outputDirectory, modelSourceFiles);
```

The generator CLI accepts the target, output directory, and Java source paths.

```shell
./gradlew :vmf:generateModel --args="csharp build/my-model/csharp path/to/Model.java"
./gradlew :vmf:generateModel --args="typescript build/my-model/typescript path/to/Model.java"
./gradlew :vmf:generateModel --args="python build/my-model/python path/to/Model.java"
```

The TypeScript files import the [local runtime package](../../typescript-runtime)
as `@mihosoft/vmf-runtime`. The [example package](typescript/package.json) shows how to
link it. The Python files import the [local runtime package](../../python-runtime)
as `vmf_runtime` (or install the wheel built by `:vmf:packPythonRuntime`). Compile
the C# output into a .NET 10 project that references
[csharp-runtime/Mihosoft.Vmf.Runtime.csproj](../../csharp-runtime/Mihosoft.Vmf.Runtime.csproj).

Generated Java and C# files are under `build/generated` in this example.
Generated TypeScript is under `typescript/build/generated` and generated Python
is under `python/build/generated`. The exchanged documents are under `build/snapshots`.

## XML snapshots in C#

Use `ModelSnapshot.WriteXml(model)` and `ModelSnapshot.ReadXml<Catalog>(xml)`
for reference-aware snapshots. The plain equivalents are `WritePlainXml` and
`ReadPlainXml`. The conformance suite exchanges external inventory, defaulted
scalar fields, polymorphic catalog models, and recursive archive graphs with
Java Jackson.

## Supported C#, TypeScript, and Python declarations

C#, TypeScript, and Python implement all applicable modules of the
[portable VMF contract](../../conformance/portable/CONTRACT.md) (`core`, `views`, `events`, `history`, `reflection`,
`equality-modes`/`identity-equality`, `json`, `validation`, `collections`, `externals`, `behavior`, and `traversal`).
The Workshop example focuses on the shared mutable model subset and four-way JSON interchange; `:vmf:verifyPortableContract`
verifies all shared rules across Java, C#, TypeScript, and Python, `:vmf:verifyTypeScriptStockModels` generates and
type-checks all stock model packages in TypeScript, and `:vmf:verifyPythonStockModels` generates, compiles, and imports
all stock model packages in Python.

For the exact API mapping, the extended contract modules a language claims (XML and YAML snapshots and the V1 preview
change journals in Java and C#) and its target-specific capabilities (such as C#'s Draft-07 JSON Schema, builders,
feature bundles, and `INotifyPropertyChanged`), see:

- [Java language mapping](../../docs/targets/java.md)
- [C# language mapping](../../docs/targets/csharp.md)
- [TypeScript language mapping](../../docs/targets/typescript.md)
- [Python language mapping](../../docs/targets/python.md)
- [C# conformance areas and feature decisions](../../conformance/TEST-AREAS.md)
