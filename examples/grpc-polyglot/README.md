# Workshop gRPC example

Exchange a catalog of tools between Java, .NET, Node.js, Python and C++. The VMF hosts bind
the same [service](workshop_service.proto) using native model classes. The
[C++ client](cpp/client.cpp) uses ordinary generated Protobuf and gRPC code.

The [catalog declarations and wire lock](../../conformance/portable/models/eu/mihosoft/vmf/portable/documents/vmfmodel)
are shared with the portable contract tests. From the VMF checkout, run these
tasks with JDK 11 and 17, .NET 10 and Python 3 available.

| Task | What runs |
|---|---|
| `./gradlew :vmf:verifyGrpcInterop` | [Java](java/Workshop.java) and [.NET](csharp/Program.cs) each serve and call the other host. |
| `./gradlew :vmf:verifyGrpcPolyglot` | Both hosts also serve [Node](../../typescript-grpc/examples/workshop.mjs) and [Python](../../python-grpc/examples/workshop.py) clients, including grpc.aio. |
| `./gradlew :vmf:verifyPackedGrpc` | [Start without a lock](packed.py), generate the three non-Java models and exercise both servers using the staged Maven, NuGet, npm and Python packages. |
| `./gradlew :vmf:verifyGrpcCpp` | Both hosts also serve a native client generated from the model and service. |
| `./gradlew :vmf:verifyGrpcAot` | The .NET client and server are published locally as a native executable with analyzer warnings treated as errors. |
| `./gradlew :vmf:verifyGrpcCppAot` | The generated C++ client calls both Java and the native .NET server. |

The [transport checks](../../python-grpc/examples/transport.py) test malformed
payloads, valid messages with invalid application data, cancellation, deadlines,
the 4 MiB receive boundary and 16 concurrent requests on a reused channel.
Java wraps its service with `VmfGrpcMarshallers.forServer` and .NET uses
`ForRequest<T>` for inbound messages. Both return `INVALID_ARGUMENT` on
bad requests and abort incomplete aggregations.

The polyglot and packaged tests use Node 24 with npm and Python 3.12 with pip in CI.
The source test installs
grpc-js locally under `typescript-grpc` and grpcio under `core/build/grpc/python`.
Both transports are separate from the model runtimes.

The packaged test builds the [Java consumer](maven/build.gradle) with the staged
VMF generator and the checked-in lock. Its only VMF application dependency is
`vmf-grpc`. The POM must bring in `vmf-protobuf` and `vmf-runtime`. The other
clients start from the same declarations, create a new lock and install the
[local packages](../../docs/RELEASING.md#rehearse-publication-locally) from
`core/build/staged-runtimes` in a temporary project.

The C++ tasks need Bash, C++17, pkg-config, protoc, grpc_cpp_plugin and matching
development libraries for Protobuf and gRPC. On Ubuntu these are provided by
`g++ pkg-config protobuf-compiler protobuf-compiler-grpc libprotobuf-dev libgrpc++-dev`.
On Windows run Gradle from the checkout using `gradlew.bat`. The native client
builds and runs in the default WSL distribution and must reach the Windows
loopback address. The AOT task needs a current .NET 10 SDK and the
[NativeAOT build tools](https://learn.microsoft.com/en-us/dotnet/core/deploying/native-aot/).

The [test driver](check.py) starts each server on a temporary loopback port,
runs the clients and closes the server. It uses plaintext for local testing.
Select a secure transport for a deployed service.

| Method | Message behavior |
|---|---|
| `Edit` | Increment the size of the favorite tool and return its catalog. |
| `Watch` | Return two successive edits on a server stream. |
| `Collect` | Sum sizes from a client stream and return the last catalog with the total. |
| `Exchange` | Reply to each input on a bidirectional stream. |
| `Adjust` | Send a tool as the base `Item` type. The C++ client also checks that a part is rejected. |

Every catalog has one contained tool. Its favorite and two highlights all
reference that exact tool. The tests also check signed zero, a present zero
in an optional field and a 64-bit integer above JavaScript's safe integer range.

See the [integration guide](../../docs/protobuf-and-grpc.md) for wire numbering,
dependencies, message limits and how to define a service for your own model.
