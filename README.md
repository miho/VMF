VMF
=======

[![Java on Maven Central](https://img.shields.io/maven-central/v/eu.mihosoft.vmf/vmf-runtime?label=Java&color=b84c2a)](https://central.sonatype.com/artifact/eu.mihosoft.vmf/vmf-runtime)
[![C# on NuGet](https://img.shields.io/nuget/v/Mihosoft.Vmf.Runtime?label=C%23&color=744ac0)](https://www.nuget.org/packages/Mihosoft.Vmf.Runtime)
[![TypeScript on npm](https://img.shields.io/npm/v/@mihosoft/vmf-runtime?label=TypeScript&color=2878b1)](https://www.npmjs.com/package/@mihosoft/vmf-runtime)
[![Python on PyPI](https://img.shields.io/pypi/v/mihosoft-vmf-runtime?label=Python&color=16776e)](https://pypi.org/project/mihosoft-vmf-runtime/)
[![VMF CI](https://github.com/miho/VMF/actions/workflows/gradle.yml/badge.svg?branch=main)](https://github.com/miho/VMF/actions/workflows/gradle.yml)
<a href="https://foojay.io/today/works-with-openjdk">
   <img align="right" 
        src="https://github.com/foojayio/badges/raw/main/works_with_openjdk/Works-with-OpenJDK.png"   
        width="100">
</a>

<br>

Define a model once with annotated Java interfaces. VMF generates native APIs for **Java, C#, TypeScript and Python**.

> [**Open the interactive VMF tutorials**](https://miho.github.io/VMF-Tutorials/) · [**Browse the tutorial repository**](https://github.com/miho/VMF-Tutorials)
>
> Build a playlist in Java, C#, TypeScript or Python, save it as JSON and open it in another language.

**Try VMF in your browser.** Three small editors use the same [workflow model](https://github.com/miho/VMF-Tutorials/blob/master/editor/src/main/vmf/flow/vmfmodel/Diagram.java). Edits stay in memory. Saving downloads a JSON file.

| Open an editor | Try this | What VMF does |
|---|---|---|
| [**Flow**](https://miho.github.io/VMF-Tutorials/editor/) | Delete **Review article**, then undo. | Restores the step and its three connections in one action. |
| [**Sync**](https://miho.github.io/VMF-Tutorials/sync/) | Drag **Review article** to **Writer** on the task board. | Updates the owner in a separate diagram model. Open **Transformation** to see the mapping. |
| [**Replay**](https://miho.github.io/VMF-Tutorials/replay/) | Move a step, undo, then press **Play**. | Replays both actions on an independent copy. Drag the timeline to inspect any frame. |

[**Download the Replay project**](https://miho.github.io/VMF-Tutorials/replay/VMF-Replay.zip) · [Browse its source](https://github.com/miho/VMF-Tutorials/tree/master/replay)

Choose **Journal → Save recording** in Replay. Continue that recording in Java, C#, TypeScript or Python, then open the returned file in the browser. The [live recorder](docs/change-journal.md#record-a-live-model) captures ordinary model edits on all four targets.

Moving a step changes two coordinates. One `edit` makes them a single undo step. The [TypeScript editor](https://github.com/miho/VMF-Tutorials/blob/master/editor/diagram.ts) opens one history per diagram.

```typescript
import { UndoHistory } from "@mihosoft/vmf-runtime";

const history = UndoHistory.open(diagram, 100);
diagram.vmfChanges.edit(() => {
    step.x += 80;
    step.y += 40;
});
history.undo(); // Restores both coordinates.
```

The editors use [VMF 0.7.0-SNAPSHOT](https://github.com/miho/VMF/releases/tag/v0.7.0-SNAPSHOT.071cbefb).
All four languages support [`UndoHistory` and `ChangeRecorder`](docs/undo-history.md) alongside [`JournalRecorder`](docs/change-journal.md#record-a-live-model).
The snapshot adds `publishSegment()` for incremental replay, portable maps, sets and reciprocal links, and
[explicit validation before an atomic edit commits](docs/model-validation.md#check-an-edit).
Mark a recording root with [`@PortableJournal`](docs/change-journal.md#check-a-journal-root-during-generation)
to check its declarations during generation. An ordinary `edit` keeps writes on failure.
On supported trees, [`atomicEdit`](docs/observing-models.md#edit-and-rollback) also groups the action
and silently restores fields, lists, managed maps, sets and parent links if the body throws.
Keyed lists and sets restore the original keys and owners, including after a rename and move.
Two-way references roll back together when all affected objects belong to the same tree.
[Try the same failed publish with both calls](https://miho.github.io/VMF-Tutorials/#java-04d).
[VMF 0.6.0](https://github.com/miho/VMF/releases/tag/v0.6.0) remains the stable release.

**[0.7 release notes and four-language API guide](docs/0.7.md)** · Development snapshot only.
The [candidate tutorials](https://github.com/miho/VMF-Tutorials/tree/stabilize-0.7#topics) cover approval rules,
delegated queries and explicit validation. The public editors above use an earlier snapshot.

**[Upgrading from 0.6 to the 0.7 development build](docs/undo-history.md#migration)** ·
Match the generator, build plugin and runtime, then regenerate your models.
The old TypeScript and Python `edit(root, action)` helper rolled back on failure.
To keep rollback on supported trees, use `root.vmfChanges.atomicEdit(action)`
or `root.vmf_changes.atomic_edit(action)`. Ordinary `edit` keeps applied writes on all four targets.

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
- [change notification and observer scopes](docs/observing-models.md) and [live undo and redo](docs/undo-history.md) (preview)
- [model synchronization](examples/sync/README.md) between workflow and diagram editors on all four targets (optional preview)
- [incremental queries and validation](docs/incremental-queries.md) for a live count and warnings on all four targets (optional preview)
- [typed property descriptors](docs/typed-properties.md) for access, observation and reflection on all four targets (preview)
- [explicit edit completion](docs/observing-models.md#explicit-edit-completion) and [incoming reference lookup and indexing](docs/reference-usages.md) on all four targets (preview)
- [native .NET list binding](examples/csharp-binding/README.md) and [building C# model libraries with MSBuild](examples/csharp-generation/README.md)
- [save a transaction for custom tools](docs/undo-history.md#save-a-transaction) with `ChangeRecorder`
- [recording and replaying model changes](docs/change-journal.md) in JSON and typed Protobuf (preview)
- object graph traversal API via iterators and streams
- immutable types and read-only wrappers
- delegation
- annotations and [unified `vmf:*` reflection metadata](docs/stable-ids-and-reflection.md#reserved-vmf-reflection-annotations-f3)
- [stable reference IDs (`@Id`), wire names (`@WireName`), and zero-boilerplate journal bindings](docs/stable-ids-and-reflection.md)
- [collection properties, UML multiplicity, and keyed relationships](docs/collection-properties.md)
- [managed map properties](docs/typed-model-properties.md)
- [generic model interfaces and inherited relationships](docs/generic-model-interfaces.md)
- [Jackson serialization for existing JSON and reference-aware JSON, YAML, and XML](targets/java/jackson/README.md)
- [Protobuf v1 snapshots](docs/protobuf-and-grpc.md) with generated C++ messages and [optional gRPC examples](advanced/README.md)
- [model validation and custom rules](docs/model-validation.md)
- [JSON Schema generation](docs/model-validation.md#share-a-model-schema-with-editors) for validation and visual editors
- ...

A VMF model consists of annotated Java interfaces. We could call this "wannabe" code.

Take the `Parent` and `Child` interfaces below. Add a child to `parent.getChildren()` and
`child.getParent()` returns `parent`. Now call `child.setParent(other)`. VMF updates both
parents' lists for you.

<img src="resources/img/vmf-01.svg" alt="Parent and Child interfaces and the Java API that VMF generates for them">

<a id="multi-target-support-portable-vs-language-specific-features"></a>

## What do the four targets have in common?

VMF generates native code for **Java**, **C# (.NET 10)**, **TypeScript (ES2022)** and **Python (3.10+)** from the same model.
The table covers [VMF 0.6.0](https://github.com/miho/VMF/tree/v0.6.0). Jackson 2 model snapshots and Draft-07 schemas are stable in Java. Protobuf v1 model snapshots are stable on all four targets.

**Sync is a preview API.** The [Sync packages](examples/sync/README.md#install-vmf-sync-060) have the same version as the runtime. Local mappings, journal sessions and saved session formats may change between releases.

| All four targets | Java and C# additions |
|:---|:---|
| **Types**<br>Multiple inheritance, generics, defaults, immutable types and read-only views | Builders, `applyFrom` and `applyTo` |
| **Object graphs**<br>Containment, cycle checks, opposite references, traversal and deep copies | Shallow copies |
| **Collections**<br>Lists, sets, ordered sets, maps and keyed containment | List sorting and removal by predicate |
| **Reflection**<br>Annotations, object creation and delegated methods | Static type catalog and reflective writes |
| **Validation**<br>Multiplicity, range, length and pattern constraints | Custom rules and validation across references |
| **Events and history**<br>Local and recursive listeners, recording and undo/redo | Property and collection listeners, transactions |
| **Snapshots**<br>Plain and reference-aware JSON, [Protobuf v1](docs/protobuf-and-grpc.md) | XML, YAML and feature bundles |
| **Journals** (preview)<br>[Portable edits](docs/change-journal.md#portable-journal-formats) in JSON and typed Protobuf | [Extended edits](conformance/portable/CONTRACT.md#extended-journal-profile) in JSON, YAML and XML |

The generated APIs follow each language's conventions.
[Java](docs/targets/java.md) uses JavaBeans and VCollections.
[C#](docs/targets/csharp.md) supports `INotifyPropertyChanged` and [collection notifications](docs/targets/csharp.md#native-collection-binding).
[TypeScript](docs/targets/typescript.md) uses `bigint` for 64-bit integers and `contentEquals()` for value comparisons.
[Python](docs/targets/python.md) uses `snake_case`, type hints and native equality.

You can [generate a JSON Schema](docs/model-validation.md#share-a-model-schema-with-editors) once in Java
and use it in an editor for any of the four targets. C# can also generate schemas.

For a [simulation or digital twin](docs/change-journal.md#record-a-simulation-run), save a snapshot and record the
edits that follow. The [journal example](examples/journal-interop/README.md) shows how a change made in one
language can be replayed in another.

<details>
<summary>How we check that the targets agree</summary>

The [VMF contract](conformance/portable/CONTRACT.md) defines the shared rules and [extended modules](conformance/portable/CONTRACT.md#extended-modules).
See [which modules each target supports](conformance/portable/CONTRACT.md#modules) and [how to run its checks](targets/README.md).
The [Workshop example](examples/csharp-workshop/README.md) exchanges plain and reference-aware JSON across all four targets.

- `./gradlew :vmf:verifyPortableContract` runs the shared scenarios and exchanges JSON and Protobuf snapshots.
- `./gradlew :vmf:verifyPortableJournals` checks JSON and typed Protobuf recording and replay across all four targets.
- `./gradlew :vmf:performanceEditorReport` [measures live edits, checked undo/redo and verified frame publication](test-suite/PERFORMANCE.md#live-editor-workloads-on-all-four-targets).
- `./gradlew :vmf:verifyCSharpConformance` checks the [Java and C# extensions](conformance/TEST-AREAS.md), including XML, YAML and extended journals.
- `./gradlew :vmf:verifyIncrementalQueries :vmf:verifySync` checks optional queries and local model synchronization.

</details>

## Using VMF

To run the playlist example locally, [choose a setup guide for your language](https://github.com/miho/VMF-Tutorials#choose-a-language).

Download the VMF 0.6.0 Javadoc archives from Maven Central for
[core](https://repo.maven.apache.org/maven2/eu/mihosoft/vmf/vmf/0.6.0/vmf-0.6.0-javadoc.jar),
[runtime](https://repo.maven.apache.org/maven2/eu/mihosoft/vmf/vmf-runtime/0.6.0/vmf-runtime-0.6.0-javadoc.jar) or
[Jackson](https://repo.maven.apache.org/maven2/eu/mihosoft/vmf/vmf-jackson/0.6.0/vmf-jackson-0.6.0-javadoc.jar).
Extract the JAR and open `index.html`.

For Maven projects, see the [VMF Maven plugin guide](maven-plugin/README.md).

VMF 0.6.0 generates Java, C#, TypeScript and Python models from the same declarations.
Regenerate your models when upgrading and use the matching 0.6.0 runtime from
[Maven Central](https://central.sonatype.com/artifact/eu.mihosoft.vmf/vmf-runtime/0.6.0),
[NuGet](https://www.nuget.org/packages/Mihosoft.Vmf.Runtime/0.6.0),
[npm](https://www.npmjs.com/package/@mihosoft/vmf-runtime/v/0.6.0) or
[PyPI](https://pypi.org/project/mihosoft-vmf-runtime/0.6.0/).

For the stable release, apply the [Gradle plugin](gradle-plugin/README.md) with the matching version.

```gradle
plugins {
  id "eu.mihosoft.vmf" version "0.6.0"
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
[See the two-plugin example.](targets/java/jackson/src/test/java/eu/mihosoft/vmf/jackson/test/plugincomposition/PluginCompositionExampleTest.java)

### Snapshots

Development builds of `main` use the `-SNAPSHOT` suffix. Once a build is published, add the Maven Central snapshot repository for plugins in `settings.gradle` and for dependencies such as `vmf-jackson` in `build.gradle`. The examples below use `0.7.0-SNAPSHOT`.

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
  id "eu.mihosoft.vmf" version "0.7.0-SNAPSHOT"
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
build plugins, generated models, Jackson and the Protobuf codec.

Once dependencies are cached, append `--offline` to either command. This lets
you run the full suite during a repository outage without requesting dependencies
or publishing artifacts to Maven Central.

The [advanced integrations](advanced/README.md) have separate checks.
Set `VMF_TEST_GRPC=1` before running either full-build script to include
the gRPC adapters and the source and packaged Workshop tests.

### Viewing the Report

An HTML version of the test report is located in the build folder `test-suite/build/reports/tests/test/index.html`.

### Checking source license headers

Run `./gradlew license` for the generator, runtime, query and sync libraries,
and Gradle plugin. To check a single source set such as the generator's main sources, run
`./gradlew :vmf:licenseMain`. For the standalone
builds use `./gradlew -p targets/java/jackson license`, `./gradlew -p test-suite license`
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
