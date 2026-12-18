VMF
=======

[![Javadocs](https://www.javadoc.io/badge/eu.mihosoft.vmf/vmf.svg?color=blue&label=javadoc-core)](https://www.javadoc.io/doc/eu.mihosoft.vmf/vmf) [![Javadocs](https://www.javadoc.io/badge/eu.mihosoft.vmf/vmf-runtime.svg?color=blue&label=javadoc-runtime)](https://www.javadoc.io/doc/eu.mihosoft.vmf/vmf-runtime) [![Javadocs](https://www.javadoc.io/badge/eu.mihosoft.vmf/vmf-jackson.svg?color=blue&label=javadoc-jackson)](https://www.javadoc.io/doc/eu.mihosoft.vmf/vmf-jackson)
![VMF CI](https://github.com/miho/VMF/workflows/VMF%20CI/badge.svg)
[![Join the chat at https://gitter.im/VMF_/Lobby](https://badges.gitter.im/VMF_/Lobby.svg)](https://gitter.im/VMF_/Lobby?utm_source=badge&utm_medium=badge&utm_campaign=pr-badge&utm_content=badge)
<a href="https://foojay.io/today/works-with-openjdk">
   <img align="right" 
        src="https://github.com/foojayio/badges/raw/main/works_with_openjdk/Works-with-OpenJDK.png"   
        width="100">
</a>

<br>


VMF is a lightweight modeling framework. It conveniently translates annotated Java interfaces into powerful implementations. It writes all the inevitable but boring boilerplate code for you and provides a modern and stable API. It is designed to work with the newest versions of Java as soon as they are released. It works well with Java 11-24.
It generates/supports:

- getters and setters
- default values
- containment
- builder API
- [GraalVM Native Image and .NET NativeAOT](conformance/aot/README.md) for generated Java and C# models
- [creating models](docs/reflective-construction.md) and [calling delegated methods](docs/reflective-methods.md) through reflection in Java, C#, TypeScript and Python
- equals() and hashCode()
- deep and shallow cloning
- [change notification and observer scopes](docs/observing-models.md)
- [model synchronization](examples/sync/README.md) between workflow and diagram editors on all four targets (optional preview)
- [incremental queries and validation](docs/incremental-queries.md) for a live count and warnings on all four targets (optional preview)
- [typed property descriptors](docs/typed-properties.md) for access, observation and reflection on all four targets (preview)
- [explicit edit completion](docs/observing-models.md#explicit-edit-completion) and [incoming reference lookup and indexing](docs/reference-usages.md) on all four targets (preview)
- [native .NET list binding](examples/csharp-binding/README.md) and [building C# model libraries with MSBuild](examples/csharp-generation/README.md)
- undo/redo
- [portable change journals in JSON, YAML, and XML (feature preview)](docs/change-journal.md)
- object graph traversal API via iterators and streams
- immutable types and read-only wrappers
- delegation
- annotations and [unified `vmf:*` reflection metadata](docs/stable-ids-and-reflection.md#reserved-vmf-reflection-annotations-f3)
- [stable reference IDs (`@Id`), wire names (`@WireName`), and zero-boilerplate journal bindings](docs/stable-ids-and-reflection.md)
- [collection properties, UML multiplicity, and keyed relationships](docs/collection-properties.md)
- [managed map properties](docs/typed-model-properties.md)
- [generic model interfaces and inherited relationships](docs/generic-model-interfaces.md)
- [Jackson serialization for existing JSON and reference-aware JSON, YAML, and XML](jackson/README.md)
- [Protobuf snapshots and gRPC](docs/protobuf-and-grpc.md) with Java, .NET, Node and Python adapters and a [generated C++ client](examples/grpc-polyglot/README.md) (v1 contract, snapshot builds)
- [model validation and custom rules](docs/model-validation.md)
- JSON Schema generation for validation and visual editors
- ...

A VMF model consists of annotated Java interfaces. We could call this "wannabe" code. Just specify the interface and its properties and get a fully functional  implementation including property setters and getters, builders, iterators, and much more. Even for a simple model VMF provides a lot of useful APIs:

<img src="resources/img/vmf-01.svg">

## Multi-target support: portable vs. language-specific features

VMF models are declared once as annotated Java interfaces and can generate native code for **Java**, **C# (.NET 10)**, **TypeScript (ES2022)**, and **Python (3.10+)**. VMF separates **core modeling behavior** from **serialization** and **platform-specific integrations**:

| Category | Multilingual (Portable Contract: Java, C#, TypeScript, Python) | Java + C# (Extended contract modules & target-specific extras) | Single-language / Platform-specific |
|---|---|---|---|
| **Core modeling** | Types, multiple inheritance, `@InterfaceOnly`, redeclaration, generics, scalars & defaults, containment & cycles, opposite references, content equality & deep copy, read-only views & `@Immutable`, sets/ordered sets/maps/keyed containment, `@DelegateTo` behaviors & hooks, external types/enums/UUID/untyped `Object`, reflection order & annotations, declared validation (`@Multiplicity`, `@Range`, `@Length`, `@Pattern`), depth-first graph traversal & writable cursors (`traversal`), [typed properties](docs/typed-properties.md), [incoming references](docs/reference-usages.md), [incremental queries](docs/incremental-queries.md) and [local synchronization](examples/sync/README.md) (optional previews) | builders (`applyFrom`/`applyTo`), static type catalog & reflection writes, `ModelValidator` application rules & reference-following, shallow copy*, list `sort` / `removeIf`* | **Java:** generator host (Gradle/Maven plugins, IntelliJ integration, `vmfedit`), VCollections interop.<br>**C#:** `IEquatable<T>`, object initializers, partial binding methods.<br>**TypeScript:** `vmf.edit(...)` rollback blocks, `installModelBindings(...)`, `bigint` for 64-bit `long`, identity-only `===` (`N3`) with `contentEquals()`.<br>**Python:** PEP 8 `snake_case`, PEP 484/561 typing, `with vmf.edit(origin):` rollback blocks, `install_model_bindings(...)`, native `__eq__`/`__hash__` (`N2`). |
| **Events & history** | Local & recursive listeners, registration order (`E7`), nearest-ancestor delivery (`E8`), immediate reentrant listener edits (`E9`), recording & undo/redo with causal recording order (`H4`), [explicit edit completion](docs/observing-models.md#explicit-edit-completion) (preview) | Direct property & raw collection listeners, native transactions | **Java:** JavaBeans `PropertyChangeListener`.<br>**C#:** `INotifyPropertyChanged` (WPF/MAUI/Avalonia binding) on mutable models & read-only views, [`INotifyCollectionChanged` on ordered lists](docs/targets/csharp.md#native-collection-binding). |
| **Serialization & interchange** | **JSON** (`json` module): reference-aware snapshots (stable `@Id` references `J7` or synthetic `@vmf-id`, plus `@vmf-type` and `@WireName`) and plain external JSON (`ReferenceMode`: `IDS` / `REJECT` / `OMIT`), [Protobuf v1 snapshots](docs/protobuf-and-grpc.md) | XML & YAML snapshots (extended modules `xml` and `yaml`; via Jackson in Java), per-format `@WireName(format = ...)` overrides, Draft-07 JSON Schema generation, feature bundles (plugin persistence), V1 preview change journals (`JournalBinding.forModel` / `CreateJournalBinding`) / diff / merge / patches** | **Java:** arbitrary Jackson-serializable untyped `Object` payloads; direct `ChangeJournal` JSON/YAML/XML via `VMFJacksonModule`; custom formats via `VMFJacksonModule.withFormat(...)`. |

\* Shallow copy and list `sort`/`removeIf` are kept Java+C# for now and recorded as candidates for future contract extension.  
\*\* Portable change journals remain a feature preview (envelope v1). Their cross-language rules are the preview module `journal` of the extended contract (below).

- `./gradlew :vmf:verifyPortableContract` runs [shared contract scenarios](conformance/portable/CONTRACT.md) on Java, C#, TypeScript and Python, including cross-language JSON and Protobuf reads.
- [Extended modules](conformance/portable/CONTRACT.md#extended-modules) are optional. `./gradlew :vmf:verifyIncrementalQueries :vmf:verifySync` checks queries and local sync on all four targets. The portable check covers edit completion and incoming references in TypeScript and Python. `:vmf:verifyCSharpConformance` covers both in Java and C# alongside XML, YAML and journals.
- **Language mappings:** [Java](docs/targets/java.md), [C#](docs/targets/csharp.md), [TypeScript](docs/targets/typescript.md), and [Python](docs/targets/python.md).
- **[Synchronize editors over gRPC](examples/sync/transport/README.md)** uses V1 JSON journals in a locked Protobuf envelope. Run `./gradlew :vmf:verifySyncGrpc :vmf:verifyPackedSync` to check the four runtimes, stream retries and the optional packages.
- **[Live journal exchange](examples/journal-interop/README.md)** uses one generated model in four runtimes. Java and C# record and replay a frame in either direction. Python measures the result and TypeScript displays it. Run `./gradlew :vmf:verifyJournalDemo` to build and check the demo.
- **Workshop & C# conformance:** The [Workshop example](examples/csharp-workshop/README.md) exchanges reference-aware and plain JSON across all four targets; [conformance/TEST-AREAS.md](conformance/TEST-AREAS.md) records the classification of every C# conformance area.

## Using VMF

Checkout the tutorial projects: https://github.com/miho/VMF-Tutorials

For Maven projects, see the [VMF Maven plugin guide](maven-plugin/README.md).

VMF 0.5.0 generates Java, C#, TypeScript and Python models from the same declarations.
Regenerate your models when upgrading and use the matching 0.5.0 runtime from
[Maven Central](https://central.sonatype.com/artifact/eu.mihosoft.vmf/vmf-runtime/0.5.0),
[NuGet](https://www.nuget.org/packages/Mihosoft.Vmf.Runtime/0.5.0),
[npm](https://www.npmjs.com/package/@mihosoft/vmf-runtime/v/0.5.0) or
[PyPI](https://pypi.org/project/mihosoft-vmf-runtime/0.5.0/).

VMF comes with excellent Gradle support. Just add the plugin like so (get the latest version [here](https://plugins.gradle.org/plugin/eu.mihosoft.vmf)):

```gradle
plugins {
  id "eu.mihosoft.vmf" version "0.5.0"
}
```

Now just add the model definitions to the VMF source folder, e.g., `src/main/vmf/`. The package name must end with `.vmfmodel`, for example:

```java
package eu.mihosoft.vmf.tutorial.vmfmodel;

import eu.mihosoft.vmf.core.Container;
import eu.mihosoft.vmf.core.Contains;

interface Parent {

    @Contains(opposite = "parent")
    Child[] getChildren();

    String getName();
}

interface Child {
    @Container(opposite="children")
    Parent getParent();
    
    int getValue();
}
```

Just call the `vmfGenModelSources` task to generate the implementation.

See [Generic model interfaces](docs/generic-model-interfaces.md) for reusable property declarations with named concrete bindings.

To improve IDE support, enable the IntelliJ support via

```
buildscript {
  ext.vmfPluginIntelliJIntegration = true
}
```

### Saving plugin features

Register the core and plugin models in a `ModelRegistry`. Once the plugins have
attached their VMF objects, use the codec from `vmf-jackson` to save and reload
the owner and its directly attached features in one file. Use a `.json`, `.yaml`,
`.yml`, or `.xml` filename, or pass the shared `VMFDocumentFormat` explicitly.
A filename without an extension uses JSON. Unrecognized extensions require an explicit format.

```java
var codec = new VMFFeatureCodec(registry);
codec.save(path, device, attachments);

var loaded = codec.load(path, Device.class);
Device restored = loaded.owner();
var calibration = loaded.attachments().find(restored, Calibration.class);
```

The codec handles modeled properties for each registered feature type. If a
plugin required by the file is missing, loading reports its type name.
[See the two-plugin example.](jackson/src/test/java/eu/mihosoft/vmf/jackson/test/plugincomposition/PluginCompositionExampleTest.java)

### Snapshots

Development builds of `main` use the `-SNAPSHOT` suffix. Once a build is published, add the Maven Central snapshot repository for plugins in `settings.gradle` and for dependencies such as `vmf-jackson` in `build.gradle`. The examples below use `0.5.1-SNAPSHOT`.

```gradle
// settings.gradle
pluginManagement {
  repositories {
    maven {
      url = uri('https://central.sonatype.com/repository/maven-snapshots/')
      mavenContent { snapshotsOnly() }
    }
    gradlePluginPortal()
    mavenCentral()
  }
}
```

```gradle
// build.gradle
plugins {
  id "eu.mihosoft.vmf" version "0.5.1-SNAPSHOT"
}

repositories {
  mavenCentral()
  maven {
    url = uri('https://central.sonatype.com/repository/maven-snapshots/')
    mavenContent { snapshotsOnly() }
  }
}
```

Snapshots change without notice and are deleted after 90 days; Gradle caches them for 24 hours (`--refresh-dependencies` fetches the latest). How snapshots and releases are published: [docs/RELEASING.md](docs/RELEASING.md).

## Building VMF (Core, Runtime and Plugin)

### Requirements

- Install JDK 11 and JDK 17. Set `JAVA_HOME` to the JDK that runs Gradle. CI uses JDK 17, 21 and 24.
- Install Maven (`mvn` on your path) to run the full build.
- The first build downloads dependencies.
- IDE: [Gradle](http://www.gradle.org/) Plugin (not necessary for command line usage)

### IDE

Open the `VMF` [Gradle](http://www.gradle.org/) project in your favourite IDE (tested with IntelliJ 2024) and build it
by executing the `publishToMavenLocal` task.

### Command Line

Navigate to the `VMF`[Gradle](http://www.gradle.org/) project (i.e., `path/to/VMF/`) and enter the following command

#### Bash (Linux/macOS/Cygwin/other Unix shell)

    bash gradlew publishToMavenLocal
    
#### Windows (CMD)

    gradlew publishToMavenLocal
    
> **NOTE:** to execute the tests within the VMF project (basic tests) execute the `test` task after executing `publishToMavenLocal`.    
    
    
## Testing VMF

From the repository root, run `sh ./build-and-test-all.sh` on Linux or macOS, or
`build-and-test-all.bat` on Windows. These are the same commands that CI uses.
They build VMF into your local Maven repository and test the generator, both
build plugins, generated models, Jackson, the Protobuf codec and the gRPC adapter.

Once dependencies are cached, append `--offline` to either command. This lets
you run the full suite during a repository outage without requesting dependencies
or publishing artifacts to Maven Central.

On Linux and Windows, CI also runs the
[Workshop example](docs/protobuf-and-grpc.md#make-a-first-call-from-an-unlocked-model)
against local Maven, NuGet, npm and Python packages. Run `./gradlew :vmf:verifyPackedGrpc`
or `gradlew.bat :vmf:verifyPackedGrpc` to compile the schemas with `protoc`,
generate clients from an unlocked model and call both Java and .NET servers.
Set `VMF_TEST_GRPC=1` before running either full-build script to include
both the source and packaged Workshop tests. See the [toolchain requirements](examples/grpc-polyglot/README.md).

### Viewing the Report

An HTML version of the test report is located in the build folder `test-suite/build/reports/tests/test/index.html`.

### Checking source license headers

Run `./gradlew license` for the generator, runtime, query and sync libraries,
and Gradle plugin. To check a single source set such as the generator's main sources, run
`./gradlew :vmf:licenseMain`. For the standalone
builds use `./gradlew -p jackson license`, `./gradlew -p test-suite license`
or `./gradlew -p vmfedit license` (JDK 21 for VMFEdit).

The [Checkstyle rules](gradle/license-headers.gradle) compare handwritten Java,
VMF model definitions, Groovy and FXML with each module's `config/HEADER`.
VMFEdit, VMF Query and VMF Sync share the generator's template. The checks run
during `build` and report mismatches in each module's `build/reports/checkstyle/` directory. Add
`-PvmfStrictHeaders=true` to fail on mismatches. Checks leave files unchanged.
The old `licenseFormat*` tasks are no longer available.

Run `python scripts/verify-license-headers.py` to exercise the header formats
and failure modes in a temporary project. Append `--offline` with cached dependencies.

### Local performance verification

Run the [local performance gate](test-suite/PERFORMANCE.md) to check containment, events, recording, and replay against a saved machine-local baseline.
