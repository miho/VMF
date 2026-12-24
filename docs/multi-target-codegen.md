# Multi-target VMF code generation

VMF uses a Java-hosted generator to produce native models from one set of annotated Java interfaces for **Java**,
**C# (.NET 10)**, **TypeScript (ES2022)**, and **Python (3.10+)**, and is structured so additional targets (such as C++ or Rust)
can be added without copying Java templates.

## Architecture: core modeling vs. serialization vs. language-specific extras

- **Portable modeling contract (`conformance/portable/CONTRACT.md`):** Defines the in-memory model semantics every
  target shares (`core`, `views`, `events`, `history`, `reflection`, `equality-modes`/`identity-equality`,
  `validation`, `collections`, `externals`, `behavior`, `traversal`). Verified across Java, C#, TypeScript, and Python by
  `./gradlew :vmf:verifyPortableContract`.
- **Model snapshots.** All four targets exchange plain and reference-aware JSON (J)
  and [Protobuf v1 snapshots](protobuf-and-grpc.md) (P). Java and C# also exchange
  XML (M) and YAML (Y). A [Java-generated Draft-07 schema](model-validation.md#share-a-model-schema-with-editors)
  describes the same JSON model revision and profile for every target.
- **Recorded changes.** All four targets implement the [portable journal profile](../conformance/portable/CONTRACT.md#portable-journal-profile)
  (JP1–JP6, JSON and typed Protobuf). Java and C# add the [extended profile](../conformance/portable/CONTRACT.md#extended-journal-profile)
  (D1–D12, JSON, YAML and XML). Both are previews. Run `:vmf:verifyPortableJournals` for the
  shared rules and `:vmf:verifyCSharpConformance` for the additional Java and C# rules.
- **Extended modeling.** All four targets implement edit completion (U), incoming
  references (I), typed properties (A), incremental queries (W) and local synchronization (S).
- **Optional & language-specific features:** Runtime schema generator APIs, feature bundles, diff/merge/patches,
  builders, shallow copy, list `sort`/`removeIf`, and native platform notifiers (`INotifyPropertyChanged`, `INotifyCollectionChanged`, JavaBeans
  `PropertyChangeListener`) stay target-specific unless promoted to a contract module. See
  [conformance/TEST-AREAS.md](../conformance/TEST-AREAS.md) for the per-area classification.

## Generator boundary

Start after [model resolution](../core/src/main/java/eu/mihosoft/vmf/core/CodeGenerator.java#L141). The annotated Java interfaces continue to supply the declarations. `ResolvedModel` projects the resolved model into an internal, read-only, target-neutral representation independent of Java rendering.

- Record declaration and property identities, inheritance, scalar types, and resolved type references. Represent generic parameter identity, bounds, and ordered arguments explicitly.
- Record value or reference equality, containment, opposite ends, multiplicity, ordering, uniqueness, mutability, and presence separately from target collection and property types.
- Carry declarative constraints and source locations. Treat Java delegates, executable default expressions, and external types as inputs that need an explicit target binding.
- Keep target namespaces, naming and escaping, native type mappings, and file layout in each backend (`eu.mihosoft.vmf.csharp`, `eu.mihosoft.vmf.typescript`, `eu.mihosoft.vmf.python`). Reuse the existing [resource output interface](../core/src/main/java/eu/mihosoft/vmf/core/io/ResourceSet.java) where it fits.

Each backend validates its supported features (`PortableCapabilities`) before emitting files. Diagnostics identify the target, declaration or property, and missing capability or binding. Each backend lowers the same model facts to its own native API and runtime (`Mihosoft.Vmf.Runtime` for C#, `@mihosoft/vmf-runtime` for TypeScript, `mihosoft-vmf-runtime` / `vmf_runtime` for Python).

## Target status and design pressures

Semantic parity means the same model operations produce the same observable graph and validation results. The target language determines how code calls those operations.

| Target | Status | Language mapping / design pressure |
| --- | --- | --- |
| Java | Implemented (reference) | [Java mapping](targets/java.md) — generator host, Jackson JSON/XML/YAML, VCollections, JavaBeans. |
| C# (.NET 10) | Implemented | [C# mapping](targets/csharp.md) — native interfaces and properties, `INotifyPropertyChanged`, `INotifyCollectionChanged`, `IEquatable<T>`, `Mihosoft.Vmf.Runtime` + optional Java-parity extras. |
| TypeScript (ES2022) | Implemented | [TypeScript mapping](targets/typescript.md) — runtime checks for erased types, `bigint` for 64-bit `long`, identity-only `===` (`N3`) with `contentEquals()`, `@mihosoft/vmf-runtime`. |
| Python (3.10+) | Implemented | [Python mapping](targets/python.md) — PEP 8 `snake_case`, PEP 484/561 typing, runtime enforcement of types/numeric ranges, native `__eq__`/`__hash__` (`N2`), zero-dependency `mihosoft-vmf-runtime` (`vmf_runtime`). |
| C++ | Planned | Explicit graph lifetime and safe references across containment changes (graph-owned handles). |
| Rust | Planned | Explicit mutation and ownership for graphs with inverse and cyclic cross-references (typed handles or arena ownership). |

Qualify every portable capability using the same model declarations and scenarios in
[conformance/portable/CONTRACT.md](../conformance/portable/CONTRACT.md).
C#, TypeScript, and Python render from `ResolvedModel` using Apache Velocity 2.x in strict rendering mode (keeping the
Java generator's relocated Velocity 1.7.5 path untouched for compatibility).

## Native integration for a shared operation

Use the [Workshop example](../examples/csharp-workshop/README.md) to test a station moving
between workshops while another workshop still lists it as a favorite.

1. The target's own collection updates both parents and the inverse link. Its normal VMF
   events and history identify the original station. Native consumers can subscribe directly
   to the collection. [C# binding](targets/csharp.md#native-collection-binding) maps a single
   edit to indexed notifications and bulk edits to a WPF-compatible reset. The reset belongs
   to the binding layer. VMF still exposes the full delta.
2. A consumer that needs the settled graph can use [edit completion](observing-models.md#explicit-edit-completion)
   on all four targets. TypeScript `site.vmfChanges.edit(body)` and Python `with site.vmf_changes.edit()`
   preserve immediate delivery and report partial writes (U4). On the same changes object,
   [`atomicEdit` or `atomic_edit`](observing-models.md#edit-and-rollback) defers delivery and rolls back
   if its body fails (U6–U10).
3. [Incoming references](reference-usages.md) use the original target identity, including through
   a read-only view. All four targets combine reflection and containment traversal for a one-off
   scan. The optional index listens for recursive changes on the root. TypeScript uses identity
   keys in `Map` and Python uses identity dictionaries, even for models with content equality.
   Each target compares indexed results with fresh scans after edits.
4. [Typed properties](typed-properties.md) pair the declaring model type and logical property
   name with an effective owner and value type. The shared generator exposes that origin as
   `ResolvedModel.Property.getDeclarationId()`. A target can use generated TypeScript generics
   or Python type hints for checking access, then delegate to native getters, setters and observers.
   Keep the declaration identity independent of casing, escaped identifiers and wire keys.
5. [Incremental queries](incremental-queries.md) belong in an optional library. Use a typed property,
   a native predicate and a cache keyed by object identity. A TypeScript `Map` uses object identity.
   In Python, retain each live instance alongside its `id()` so content equality cannot merge matches.
   Reconcile paths on containment changes and publish one net result at edit completion. Offer native
   cleanup such as a disposable handle or context manager. Check W1–W4 against full recomputation.
6. [Synchronization](../examples/sync/README.md) is a separate library over two local roots.
   Keep the model declarations independent. Express keys, fields, links and conflict outcomes
   as portable rules. Let each target supply object construction, conversions and connection
   writers through its own typed APIs. Track affected keys from native VMF events, then plan
   against the last agreement at an explicit flush. Verify S1–S6 with the same
   [editor scenarios](../conformance/sync/scenarios.json) before claiming support.
7. A native build integration can invoke the shared generator on changed declarations and package
   the resulting model with its target runtime. The [MSBuild example](../examples/csharp-generation/README.md)
   checks that generator dependencies stay on the author's machine. A TypeScript or Python
   distribution could ship generated modules with the corresponding runtime dependency.

## Adding a target language

C#, TypeScript and Python were added the same way; a further language follows these steps.

1. **Generator.** Add a `GenerationTarget` value and its case in `VMF.generate`, and a package
   `core/src/main/java/eu/mihosoft/vmf/<target>/` that renders from `ResolvedModel` (the resolved, target-neutral
   model) and never from the Java templates. Check the model before writing files: `PortableCapabilities` holds the
   C#, TypeScript and Python profiles; reject what the language cannot represent with a diagnostic that names the
   declaration and the missing capability.
2. **Runtime.** A small library next to `targets/csharp/runtime/`, `targets/typescript/runtime/` and `targets/python/runtime/` that
   implements containment, opposites, collections, change events and history, documents, reflection and validation
   for generated classes.
3. **Contract runner.** Add `conformance/portable/<target>/` with a runner that reads the scenario files and
   implements their steps ([adding a target](../conformance/portable/README.md#adding-a-target)), an empty
   `expected-failures/<target>.txt`, and `generatePortable<Target>` / `runPortable<Target>` tasks in
   `conformance/portable/portable.gradle`, included in `verifyPortableContract`. The runner claims the modules the
   target implements. Claim `core` first. Add each [extended capability](../conformance/portable/CONTRACT.md#extended-modules)
   after passing its checks. For journals implement JP1–JP6 before adding the extended D rules.
4. **Language mapping.** Write `docs/targets/<target>.md`: claimed modules, how each rule appears in the language
   (names, creation, collections, numbers, equality, listeners, documents) and what it does not support.
5. **Build integration.** Accept the target in the Gradle plugin (`vmf { targets = [...] }`) and the Maven plugin
   (`<targets>`), with an output folder of its own.
6. **Qualification.** Generate the test-suite and vmf-jackson model packages with the new target and compile the
   output: `conformance/stock-java/GenerateStockModels.java` takes the target as its first argument, and
   `:vmf:generateCSharpStockModels`, `:vmf:verifyTypeScriptStockModels` and `:vmf:verifyPythonStockModels` in
   `conformance/conformance.gradle` show the gate for C#, TypeScript and Python. The rejections the generator
   reports are the remaining gaps; the C# conformance model packages are a further corpus. Add CI steps that run the
   stock gate and the contract runner on Linux and Windows.

Contract scenarios grow with the targets: when a target needs a behavior that the rules do not pin yet, add the
rule and a scenario that Java (the reference), C#, TypeScript and Python pass too, rather than a test for one language.
