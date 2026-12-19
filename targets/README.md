# VMF language targets

The [VMF generator](../core) turns one set of model declarations into code for all four targets.
Each target keeps its runtime, native integrations and optional modeling libraries together.
Moving the sources leaves the package names and generated namespaces unchanged.

| Target | Model and data | Optional modeling | Language integration |
|---|---|---|---|
| [Java](../docs/targets/java.md) | [Runtime](java/runtime), [Jackson](java/jackson), [Protobuf](java/protobuf) | [Query](java/query), [Sync](java/sync) | [Gradle](../gradle-plugin), [Maven](../maven-plugin) |
| [C#](../docs/targets/csharp.md) | [Runtime](csharp/runtime) | [Query](csharp/query), [Sync](csharp/sync) | [MSBuild](csharp/generation) |
| [TypeScript](../docs/targets/typescript.md) | [Runtime](typescript/runtime) | [Query](typescript/query), [Sync](typescript/sync) | [Workshop](../examples/csharp-workshop/typescript) |
| [Python](../docs/targets/python.md) | [Runtime](python/runtime) | [Query](python/query), [Sync](python/sync) | [Workshop](../examples/csharp-workshop/python) |

In the [C# runtime](csharp/runtime), start with [graph ownership](csharp/runtime/Graph),
[collection behavior](csharp/runtime/Collections), [live edits](csharp/runtime/Changes)
or [journal recording](csharp/runtime/Journals). [Comparison](csharp/runtime/Comparison)
and [serialization](csharp/runtime/Serialization) have their own source folders.
All use the same `Mihosoft.Vmf.Runtime` namespace and package.

## What belongs here

* **Models and their history.** Keep graph invariants, typed properties, change events,
  edit completion, reference lookup and undo/redo consistent with the
  [portable contract](../conformance/portable/CONTRACT.md). Use native conventions such
  as C# collection notifications where applications expect them.
* **Recording and replay.** For a simulation or digital twin, save a checkpoint and
  [record frames](../docs/change-journal.md#record-a-simulation-run) of domain edits.
  All four targets exchange [portable journals](../conformance/portable/CONTRACT.md#portable-journal-profile)
  in JSON and typed Protobuf. Run `:vmf:verifyPortableJournals` for JP1–JP6.
  Java and C# add the [extended profile](../conformance/portable/CONTRACT.md#extended-journal-profile)
  (D1–D12) in JSON, YAML and XML. Both profiles are in preview.
* **Data exchange.** Reference-aware JSON and [Protobuf snapshots](../docs/protobuf-and-grpc.md)
  work across targets. Generated Protobuf messages let C++ applications exchange
  data without a VMF runtime. Java and C# retain their existing format extensions.
* **Optional modeling.** [Query](../docs/incremental-queries.md) watches one property
  per rule. [Sync](../examples/sync/README.md) maps two local models. The separate
  `JournalSession` API in Sync is a preview for coordinating edits to copies of
  one model. Recording a run requires neither optional module.

## Verify from the repository root

```sh
./gradlew :vmf:verifyPortableContract :vmf:verifyJournalExchange
./gradlew :vmf:verifyAot :vmf:verifyProtobufNative
./gradlew :vmf:verifyIncrementalQueries :vmf:verifySync :vmf:verifyPackedSync
```

Use `gradlew.bat` on Windows. The [native checks](../conformance/aot/README.md)
exercise GraalVM Native Image and .NET NativeAOT. The Protobuf native check
requires a C++ compiler, `protoc` and the Protobuf development libraries.
The [advanced applications](../advanced/README.md) own RPC services, storage
and authentication. Their dependencies are optional for every command above.
