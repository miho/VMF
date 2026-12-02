# Multi-target VMF code generation

VMF uses a Java-hosted generator to produce native models from one set of annotated Java interfaces for **Java**,
**C# (.NET 10)**, **TypeScript (ES2022)**, and **Python (3.10+)**, and is structured so additional targets (such as C++ or Rust)
can be added without copying Java templates.

## Architecture: core modeling vs. serialization vs. language-specific extras

- **Portable modeling contract (`conformance/portable/CONTRACT.md`):** Defines the in-memory model semantics every
  target shares (`core`, `views`, `events`, `history`, `reflection`, `equality-modes`/`identity-equality`,
  `validation`, `collections`, `externals`, `behavior`, `traversal`). Verified across Java, C#, TypeScript, and Python by
  `./gradlew :vmf:verifyPortableContract`.
- **Universal interchange (`json` module):** JSON is the portable cross-language serialization format (reference-aware
  `@vmf-id`/`@vmf-type` snapshots and plain external JSON).
- **Extended contract modules (`xml`, `yaml`, `journal`):** XML and YAML snapshots and, as a preview, change journals
  have rules of their own (M, Y, D) in the
  [extended part of the contract](../conformance/portable/CONTRACT.md#extended-modules). A target may claim them one
  at a time; Java and C# do. Until they have shared scenarios, paired Java and C# tests check them
  (`./gradlew :vmf:verifyCSharpConformance`).
- **Optional & language-specific features:** Draft-07 JSON Schema generation, feature bundles, diff/merge/patches,
  builders, shallow copy, list `sort`/`removeIf`, and native platform notifiers (`INotifyPropertyChanged`, JavaBeans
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
| C# (.NET 10) | Implemented | [C# mapping](targets/csharp.md) — native interfaces and properties, `INotifyPropertyChanged`, `IEquatable<T>`, `Mihosoft.Vmf.Runtime` + optional Java-parity extras. |
| TypeScript (ES2022) | Implemented | [TypeScript mapping](targets/typescript.md) — runtime checks for erased types, `bigint` for 64-bit `long`, identity-only `===` (`N3`) with `contentEquals()`, `@mihosoft/vmf-runtime`. |
| Python (3.10+) | Implemented | [Python mapping](targets/python.md) — PEP 8 `snake_case`, PEP 484/561 typing, runtime enforcement of types/numeric ranges, native `__eq__`/`__hash__` (`N2`), zero-dependency `mihosoft-vmf-runtime` (`vmf_runtime`). |
| C++ | Planned | Explicit graph lifetime and safe references across containment changes (graph-owned handles). |
| Rust | Planned | Explicit mutation and ownership for graphs with inverse and cyclic cross-references (typed handles or arena ownership). |

Qualify every portable capability using the same model declarations and scenarios in
[conformance/portable/CONTRACT.md](../conformance/portable/CONTRACT.md).
C#, TypeScript, and Python render from `ResolvedModel` using Apache Velocity 2.x in strict rendering mode (keeping the
Java generator's relocated Velocity 1.7.5 path untouched for compatibility).

## Adding a target language

C#, TypeScript and Python were added the same way; a further language follows these steps.

1. **Generator.** Add a `GenerationTarget` value and its case in `VMF.generate`, and a package
   `core/src/main/java/eu/mihosoft/vmf/<target>/` that renders from `ResolvedModel` (the resolved, target-neutral
   model) and never from the Java templates. Check the model before writing files: `PortableCapabilities` holds the
   C#, TypeScript and Python profiles; reject what the language cannot represent with a diagnostic that names the
   declaration and the missing capability.
2. **Runtime.** A small library next to `csharp-runtime/`, `typescript-runtime/` and `python-runtime/` that
   implements containment, opposites, collections, change events and history, documents, reflection and validation
   for generated classes.
3. **Contract runner.** Add `conformance/portable/<target>/` with a runner that reads the scenario files and
   implements their steps ([adding a target](../conformance/portable/README.md#adding-a-target)), an empty
   `expected-failures/<target>.txt`, and `generatePortable<Target>` / `runPortable<Target>` tasks in
   `conformance/portable/portable.gradle`, included in `verifyPortableContract`. The runner claims the modules the
   target implements; claim `core` first, then the optional modules one by one. The extended modules (`xml`, `yaml`,
   `journal`) are claimed separately, each once the target passes its check
   ([extended modules](../conformance/portable/CONTRACT.md#extended-modules)).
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
