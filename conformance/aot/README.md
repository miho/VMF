# Native compilation requirements

Generated Java models must run with GraalVM Native Image. Generated C# models must run with
.NET NativeAOT and trimming. This requirement covers the generated code and the VMF runtime used
by an application. Model generation still runs on a build JDK.

Run the required check from the repository root before release.

```sh
./gradlew :vmf:verifyAot
```

On Windows use `gradlew.bat` in an x64 Visual Studio developer shell. Keep the usual JDK 11 and 17
toolchains for Gradle. Install [GraalVM for JDK 25](https://www.graalvm.org/jdk25/reference-manual/native-image/)
and point `GRAALVM_HOME` at it, or put `native-image` on `PATH`. Use a serviced .NET 10 SDK with
the [NativeAOT build tools](https://learn.microsoft.com/en-us/dotnet/core/deploying/native-aot/).
The gRPC test uses Python 3 and local loopback connections.

## What must pass

| Gradle task | Required behavior |
|---|---|
| `:vmf:verifyJavaAot` | Package the generated models, compile with exact reachability checks and no JVM fallback, then run all applicable [portable scenarios](../portable/README.md) and a journal round trip. The JVM and native reports must match byte for byte. A missing registration terminates the process even if a test expects an exception. |
| `:vmf:verifyCSharpAot` | Publish with AOT and trim analyzers and warnings as errors. Run the native consumer with dynamic code disabled. It checks generated types and builders, delegated calls, live views, graph identity, undo and redo, validation, JSON, XML, YAML, Protobuf and journal replay. |
| `:vmf:verifyGrpcAot` | Exercise a [native .NET client and server](../../examples/grpc-polyglot/README.md) against Java on the JVM. |
| `:vmf:verifyAot` | Run all three tasks. Each native executable must also read the other's JSON and Protobuf snapshots, replay its journal, recover a lagging [journal session](../portable/CONTRACT.md#journal-sessions-preview), resume a saved proposal, confirm an edit and archive an unresolved request with its original checkpoint. |

The tests use shared declarations under [portable/models](../portable/models). Native outputs,
the Java scenario report and exchange files are under `core/build/aot/`. The standalone gRPC
test publishes under `core/build/grpc/native/`. The C# native consumer uses the generated API
directly. The full data-driven C# scenario runner runs separately under managed .NET.

## Building an application

### Java

Regenerate models with a matching generator, runtime and build plugin. The Gradle and Maven plugins
copy each model package's `META-INF/native-image/eu.mihosoft.vmf/<package>/reachability-metadata.json`
into the class output. The runtime and Jackson artifacts supply their own metadata. A custom build
using file generation must copy the generated `META-INF/native-image/` tree into the model JAR.
In-memory source generation continues to return Java sources only.

For polymorphic input, give Jackson the complete set of accepted types. This lets the reader reject
unknown wire names without trying to load a class named by the document. For example, the
[Java consumer](java/AotChecks.java) uses the catalog of the generated `Catalog` model.

```java
var registry = new ModelRegistry(List.of(Catalog.type().reflect().allTypes()));
var mapper = new ObjectMapper().registerModule(VMFJacksonModule.newInstance()
        .withModelRegistry(registry)
        .withModelWireTypeAliases(Catalog.class)
        .withReferences(true));
```

Supply [reachability metadata](https://www.graalvm.org/jdk25/reference-manual/native-image/metadata/)
for your own dynamically accessed code. The [test host](host/reachability-metadata.json) registers
only the external value types and replacement behavior used by the scenarios. VMF model registrations
belong in the generator. The check must work without running a tracing agent.

### C#

Publish the generated model consumer with `PublishAot=true` for the deployment target. Use the
generated type catalog and snapshot APIs. Model operation discovery retains inherited methods,
including explicit interface implementations. The legacy immutable-model detection used by
`ReadOnlyModelChange.Apply` still requires untrimmed metadata. Treat
[trim and AOT warnings](https://learn.microsoft.com/en-us/dotnet/core/deploying/native-aot/fixing-warnings)
from application code, external codecs and dependencies as compatibility issues.

## Extending VMF

When adding a runtime feature or a dynamic lookup, add a native execution case for each affected
target. Test a real edit or round trip, including invalid input where it matters. Preserve the
ordinary JVM and managed .NET tests. Keep application-specific metadata out of the VMF runtime.
