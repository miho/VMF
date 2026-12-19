# Optional transport integrations and reference applications

Use [the language targets](../targets/README.md) for model generation, recording,
replay and data exchange. Everything here runs on explicit request. The normal
build, native model checks and runtime publication workflows can run with this
directory absent. The adapters keep their package names for local consumers.
The gRPC Workshop also works with `advanced/sync` omitted.

## gRPC

The [Java](grpc/java), [C#](grpc/csharp), [Node](grpc/typescript) and
[Python](grpc/python) adapters marshal Protobuf snapshots. The
[Workshop](grpc/workshop/README.md) supplies the services and clients.
For C++ data interchange alone use `:vmf:verifyProtobufNative`.

| Task from the repository root | What it exercises |
|---|---|
| `./gradlew :vmf:verifyGrpcPolyglot` | Java and .NET servers with clients across four languages |
| `./gradlew :vmf:stageGrpcPackages` | Local .NET, npm and Python runtime and adapter feeds under `core/build/grpc/packages` |
| `./gradlew :vmf:verifyPackedGrpc` | Independent consumers of local Maven, NuGet, npm and Python packages |
| `./gradlew :vmf:verifyGrpcCpp` | Generated C++ client with `grpc_cpp_plugin` |
| `./gradlew :vmf:verifyGrpcAot` | .NET NativeAOT client and server with Java |
| `./gradlew :vmf:verifyGrpcCppAot` | Generated C++ client with the native .NET host |

Set `VMF_TEST_GRPC=1` to include the adapters and Workshop checks in
`build-and-test-all.sh` or `build-and-test-all.bat`. The adapter packages
stay local. Staging them leaves the runtime upload directories untouched.

## Workflow replicas

The [transport example](sync/transport/README.md) adds an authority, a SQLite
store and mutual TLS to the [local workflow](../examples/sync/README.md).
The application owns the schema, credentials, retry policy and crash recovery.
None of those choices is part of the portable change journal.

| Task | What it exercises |
|---|---|
| `./gradlew :vmf:verifySyncGrpc` | Loopback editors, process restarts and authenticated writers |
| `./gradlew :vmf:verifyPackedSyncGrpc` | The same client protocols with installed packages |
| `./gradlew :vmf:verifySyncAot` | Native Java and C# clients alongside Python and Node |

Use `gradlew.bat` on Windows. Check the [installed-client prerequisites](sync/transport/README.md#verify-the-installed-clients)
and [native toolchains](../conformance/aot/README.md). These tests need Python 3.12
with pip, Node 24 with npm, OpenSSL 3 or newer on PATH and loopback connections.

### Native application details

The .NET Workshop test publishes under `core/build/grpc/native/`.
The Java workflow executable is in `core/build/aot/sync/`. Its entry point
selects JDK TLS, NIO and the US English locale for SQLite's date formatter.
These settings apply only to the native example process. On Windows the
build uses `mt.exe` from the Windows SDK to embed a [UTF-8 manifest](sync/transport/java/workflow-client.manifest)
so command-line titles reach the journal intact. The test runs with strict
missing registration checks. The [application metadata](sync/transport/java/META-INF/native-image/eu.mihosoft.vmf/workflow-client/reachability-metadata.json)
covers the gRPC handlers, counters, resolver lookup and JDK logging resources
used when the SQLite driver reports a cleanup warning. The generated models
and libraries continue to supply their own metadata. The test publishes
the .NET client into a temporary directory, treats AOT and trim warnings
as errors and requires dynamic code to be disabled. Both clients use real
SQLite stores. The authority runs under Python and the TypeScript client
runs under Node.
