# Protobuf snapshots and gRPC for native consumers

VMF generates a proto3 schema for each participating model package.
A C++ program can use ordinary generated messages and exchange the bytes of a
declared root message. VMF still owns construction, containment, references and
behavior. Service definitions and transport are separate. Java, C#, TypeScript and Python implement
the [wire rules P1–P9](../conformance/portable/CONTRACT.md#protobuf-extended-v1).
Their [portable tests](../conformance/portable/scenarios/protobuf.json) cover shared
mutable and immutable identities, defaults and malformed data.

The [optional gRPC adapters and Workshop](../advanced/README.md) have their own
builds and local packages. For data-only consumers, use the snapshot APIs below
and [verify the contract](#verify-the-contract) without installing any RPC tools.

For recorded edits, use the separate [typed journal preview](change-journal.md#portable-journal-formats).
A generated model `.proto` describes a snapshot of one model. The shared
[journal schema](../resources/schema/journal-v1.proto) describes a sequence of
changes and identifies its starting checkpoint. The snapshot compatibility
commitment below applies only to model messages.

## V1 compatibility

The Protobuf v1 model snapshot format and the **Snapshot API** column are
stable as of VMF 0.6.0. The optional gRPC adapters have a separate lifecycle.
The typed journal codec remains in preview.
Applications should generate models and use the matching runtime. Peers can
use different compatible revisions of the same model.

| Target | Snapshot API | Optional gRPC API |
|---|---|---|
| Java | `VMFProtobuf(ModelRegistry)`, `withLimits`, `withReferences`, `withCodec`, `write` with inferred or declared root, `read`, `readFrom` | `VmfGrpcMarshallers.forType`, `forServer`, `VmfMethodDescriptors.unary`, `serverStreaming`, `clientStreaming`, `bidiStreaming` |
| C# | `SnapshotProtobuf.Write`, `WriteAs`, `WriteTo`, `Read<T>` and `Read` with a declared type | `VmfGrpcMarshallers.ForType<T>` and `ForRequest<T>` |
| TypeScript | `SnapshotProtobuf.write`, `read`, `ProtobufOptions`, `ProtobufWriteOptions` | Node `marshaller`, `Marshaller<T>` and `methodDefinition` |
| Python | `SnapshotProtobuf.write` and `read`, including keyword options | `Marshaller`, `serialize` and `deserialize` for synchronous and asynchronous clients |
| C++ | Generated proto3 messages with the agreed declared root | Generated service stubs |

Changes within v1 must preserve existing calls, defaults and [P1–P9](../conformance/portable/CONTRACT.md#protobuf-extended-v1).
New entry points can be additive. An incompatible encoding or change to
existing call semantics needs a separately versioned contract and migration plan.
The default codec settings are ID references, 16 MiB per snapshot and a nesting
limit of 100. Transport limits are independent. Each RPC message carries one
self-contained snapshot. Callers still own service names, paths, streaming
directions, authentication, deadlines and application error handling.

The [frozen v1 messages](../conformance/protobuf/v1/) form VMF's first Protobuf
compatibility baseline. They check reads and canonical writes independently of
fixture regeneration. The [two-revision tests](#test-both-directions-before-deploying-a-schema-change)
compile separate schemas against the current runtimes and check compatibility
in both directions. Unknown fields are discarded on rewrite. Deploy readers
before writers that emit new enum values or variants.

The compatibility boundary excludes private codec implementations, generated
storage and registry internals, and native Protobuf library ABIs. C++ consumers
reconstruct references from IDs themselves. Live synchronization, journal
transport and browser gRPC are outside this contract. The separate
[sync preview](../advanced/sync/transport/README.md) uses `GetCheckpoint` to
download a typed VMF Protobuf snapshot and its journal position. It sends
subsequent V1 JSON journals in an application-level Protobuf envelope.

## Make a first call from an unlocked model

From the VMF checkout, use JDKs 17 and 11, .NET 10, Node 24 with npm and
Python 3.12 with pip. Start Gradle with JDK 17. Allow downloads for dependencies
and the pinned schema compiler on the first run.

```sh
./gradlew :vmf:verifyPackedGrpc
```

On Windows run `gradlew.bat :vmf:verifyPackedGrpc`. Gradle stages the Java
artifacts locally. The [Java consumer](../advanced/grpc/workshop/maven/build.gradle)
generates the host model with the checked-in lock and compiles it using
`vmf-grpc` and its transitive dependencies. VMF dependencies come exclusively
from the staged Maven POMs and jars.

The [example driver](../advanced/grpc/workshop/packed.py) then runs these steps.

1. Copy just [Documents.java](../conformance/portable/models/eu/mihosoft/vmf/portable/documents/vmfmodel/Documents.java)
   into a temporary directory, create its first `vmf-wire.lock` and generate
   C#, TypeScript and Python models from that lock.
2. Install the local VMF runtime and gRPC packages from
   `core/build/grpc/packages/{nuget,npm,pypi}`.
3. Call [Workshop](../advanced/grpc/workshop/workshop_service.proto) on
   Java from .NET, then on .NET from Java. Node and Python call both servers.
   In the unary `Edit` call the favorite tool's size changes from 17 to 18.
   The clients check that the favorite still refers to the same contained
   tool. They also exercise all three streaming modes.

Look for `Verified Workshop with staged Maven artifacts`. The task
leaves the packages available locally and removes its temporary project.
For a [generated C++ client](../advanced/grpc/workshop/README.md) run
`./gradlew :vmf:verifyGrpcCpp` with the native prerequisites installed.
For your own application, create the lock once and share it with every target.

## Generate a schema

In a Gradle project using the VMF plugin, keep your Java declarations in
`src/main/vmf/demo/shop/vmfmodel/`. For example, put this in `Shop.java`.

```java
package demo.shop.vmfmodel;

import eu.mihosoft.vmf.core.*;

interface Shop {
    @Contains Item[] getItems();
    Item getFavorite();
}

@WireExtensible
interface Item {
    String getName();
    int getStock();
}
```

Add the schema target to `build.gradle`.

```groovy
vmf { targets = ['protobuf'] }
```

Run the following from the project directory.

```sh
./gradlew vmfUpdateWireLock -PvmfWireModel=demo.shop.vmfmodel
./gradlew vmfGenModelSources
mkdir -p build/cpp
protoc -Ibuild/generated-src/vmf-main-protobuf --cpp_out=build/cpp \
    demo/shop/model.proto vmf/wire.proto
```

Commit `vmf-wire.lock` beside `Shop.java`. Without the model selector the update
task processes all model packages in that source set. The test source set has
`vmfUpdateWireLockTest`. Normal builds verify the lock without writing to sources.
Packages without a lock retain their existing code generation and require an
explicit update before requesting Protobuf.

Use protoc 3.15 or newer with a matching C++ runtime. Compile the generated
`.pb.cc` files, include `build/cpp` and link libprotobuf. For this model, a
`demo::shop::Shop` contains repeated `ItemVariant` messages. Read the oneof
before accessing each item. The optional favorite string refers to the same
item by ID. Preserve the ID when editing that item.

Maven users run `mvn vmf:update-wire-lock` and add
`<targets><target>protobuf</target></targets>` to the VMF plugin configuration.
The default destination is `target/generated-sources/protobuf-vmf`.

The CLI accepts `GenerateModel --update-wire-lock <sources...>`, followed by
`GenerateModel protobuf <output> <sources...>` for one package at a time.
Use `--wire-lock <file>` for an explicit path. The file options
`--proto-package`, `--java-package`, `--csharp-namespace` and `--go-package`
change names only. For compiled declarations pass a `GenerationOptions` with
the same lock path to every generation target.

## Read and write the generated messages

Use the generated `model.proto` for field numbers and message types. A native
client also needs to follow the [snapshot rules](../conformance/portable/CONTRACT.md#protobuf-extended-v1).

| VMF declaration | Protobuf encoding |
|---|---|
| Boolean, byte or short, int, long, char | `bool`, `sint32`, `int32`, `int64`, `uint32` respectively. A char is one UTF-16 code unit. |
| Float, double, string, UUID | `float` and `double` preserve signed zero. Strings use UTF-8. Write UUIDs as lowercase strings. |
| List or set | Repeated elements in iteration order. Pack numbers, booleans and enums. Sets require unique elements. With `@WireNullElements`, an empty scalar wrapper represents null. |
| Map | Repeated entries in insertion order. Each has a unique key at field 1 and a value at field 2. Omit the value for null. |
| Containment or immutable value | Inline message. A variant must select exactly one known concrete type. Inverse containers are reconstructed. |
| Mutable reference | String matching the target's declared ID or synthetic `_vmf_id` (2046). Shared immutable values use a definition and aliases containing only `_vmf_ref` (2045). Forward references are allowed within a message. |

Check presence before reading an optional field. An absent field keeps the
**receiver's VMF default**. Explicit zero, false and empty string override it.
For example, if field 5 defaults to a nonempty list, omitting it restores
that list. To return an empty list, omit the entries and include 5 in
`_vmf_cleared` (packed field 2047). Use the same rule to reset a defaulted
nullable single to null. Sort the cleared numbers and never send a value
and a clear for the same field.

Readers accept arbitrary field order and both packed and unpacked numeric
sequences. They skip unknown fields and unknown clear numbers. Those fields
are lost on a VMF rewrite. Duplicate singular fields, empty or unknown
variants, unknown or zero enum values, unresolved references, invalid UTF-8,
overflow and truncated input fail the entire read.

## Send a snapshot from Java

The standalone JDK 11 module `eu.mihosoft.vmf:vmf-protobuf` depends on
`vmf-runtime`. For a local checkout, build with `./gradlew publishToMavenLocal`
and then `./gradlew -p targets/java/protobuf test publishToMavenLocal`. Use the same
snapshot version for the plugin, runtime and codec.

```java
import demo.shop.Item;
import demo.shop.Shop;
import eu.mihosoft.vmf.protobuf.VMFProtobuf;
import eu.mihosoft.vmf.runtime.core.ModelRegistry;
import java.util.List;

Item item = Item.newBuilder().withName("Caliper").withStock(2).build();
Shop shop = Shop.newBuilder().withItems(item).withFavorite(item).build();
var models = new ModelRegistry(List.of(Shop.type().reflect().allTypes()));
var codec = new VMFProtobuf(models);
byte[] bytes = codec.write(Shop.class, shop);
Shop loaded = codec.read(Shop.class, bytes);
assert loaded.getFavorite() == loaded.getItems().get(0);
```

In C++ use `ParseFromArray` or `ParseFromIstream` and `SerializeToOstream`
on the agreed root. A root declared as `Item` above uses `ItemVariant`.
When the root could be a subtype, use `write(Base.class, value)` and
`read(Base.class, bytes)` consistently. The single-argument writer takes
the concrete type as the root. Frame multiple messages in the transport.

The codec defaults to a 16 MiB message limit, a depth of 100 including wrappers,
and in-document reference IDs. Derive a codec with `withLimits(bytes, depth)`
or `withReferences(VMFProtobuf.References.REJECT)`. `OMIT` drops mutable
references. Unrecognized fields are skipped and discarded on re-encoding.
Ordinary immutable values are inline. In ID mode the first use of a shared
immutable instance carries `_vmf_id`. Subsequent uses contain only `_vmf_ref`
with that ID. A native reader must resolve these aliases to preserve identity.
Upgrade a reader that predates alias support before sending a shared immutable value.

For external values implement `ExternalValueCodec<T>` and register it with
`withCodec(T.class, adapter)`. An application already using Jackson can pass
`new JacksonValueCodec<>(mapper, T.class)`. UUIDs and the supported untyped
value tree work directly. Declare a host enum's names on its external stub
with `@Annotation(key = "vmf:protobuf:enum", value = "LOW,MEDIUM,HIGH")`.
The generated number table must match the host constants.

## Exchange the same bytes with C#

Generate `csharp` and `protobuf` from the same package and wire lock. Reference the
matching snapshot of `Mihosoft.Vmf.Runtime`. The generated C# registry has the
type IDs, field numbers and accessors needed to read the Java or C++ message.

```csharp
using Demo.Shop;
using Mihosoft.Vmf.Runtime;

var registry = ModelSnapshot.Registry;
Shop shop = SnapshotProtobuf.Read<Shop>(bytes, registry);
shop.Items[0].Stock += 1;
byte[] reply = SnapshotProtobuf.Write(shop, registry);
```

For a polymorphic root, specify the same declared type on each side with
`SnapshotProtobuf.WriteAs(item, typeof(Item), registry)` and
`SnapshotProtobuf.Read<Item>(bytes, registry)`. The optional `references`,
`maxBytes` and `maxDepth` arguments follow the Java defaults. C# reuses
`ExternalSnapshotCodecs` and its own snapshot factories. Neither data codec
requires a generated gRPC service.

## TypeScript and Python snapshots

Generate the target model from the same package and wire lock used by Java or C++.
Both runtimes expose the codec directly. Neither requires a Protobuf library or a
transport. In TypeScript, bytes are a `Uint8Array`. The codec works with standard
UTF-8 and typed array APIs in browsers and Node.

```ts
import { SnapshotProtobuf } from "@mihosoft/vmf-runtime";
import { Shop, ModelSnapshot } from "./demo/shop/model.g.js";

const registry = ModelSnapshot.registry;
const shop = SnapshotProtobuf.read(bytes, Shop, registry);
if (shop.favorite) shop.favorite.stock += 1;
const reply = SnapshotProtobuf.write(shop, registry);
```

In Python the writer returns `bytes`. The reader also accepts `bytearray` and
contiguous `memoryview` input.

```python
from vmf_runtime import SnapshotProtobuf
from demo.shop.model import Shop, ModelSnapshot

registry = ModelSnapshot.registry
shop = SnapshotProtobuf.read(data, Shop, registry)
if shop.favorite is not None:
    shop.favorite.stock += 1
reply = SnapshotProtobuf.write(shop, registry)
```

Pass `{ declaredType: Item }` in TypeScript or `declared_type=Item` in Python
to write an `ItemVariant`. Read it with `Item` on both sides. Options
`maxBytes` and `maxDepth` (`max_bytes` and `max_depth` in Python) default to
16 MiB and 100 levels. The default `references` mode is `"ids"`. Use `"reject"`
to reject mutable references or `"omit"` to leave them out.

VMF `long` values use TypeScript `bigint` and Python `int`. For untyped trees,
use `bigint` for integers beyond the JavaScript safe integer range. The integer
alternative in `vmf.Value` is signed 64-bit. Install the model's usual host
bindings before using custom external types.

## Call a service over gRPC

Run `./gradlew :vmf:verifyGrpcInterop` in the VMF checkout with JDK 11 and 17,
.NET 10 and Python 3 available. This builds the [Workshop example](../advanced/grpc/workshop/README.md)
and starts a Java server with a .NET client, then a .NET server with a Java
client. Both use the same [service definition](../advanced/grpc/workshop/workshop_service.proto).
Run `./gradlew :vmf:verifyGrpcCpp` to call both servers from generated C++ too.

With Node 24, npm and Python 3.12 with pip, `./gradlew :vmf:verifyGrpcPolyglot`
also runs the [Node client](../advanced/grpc/typescript/examples/workshop.mjs) and
[Python client](../advanced/grpc/python/examples/workshop.py) against both hosts.
The four RPC shapes share the same marshallers. Each message contains a
self-contained graph. Identity is scoped to one message.

The [Node adapter](../advanced/grpc/typescript/README.md) provides `marshaller` and
`methodDefinition` for `@grpc/grpc-js`. The [Python adapter](../advanced/grpc/python/README.md)
provides `Marshaller.serialize` and `Marshaller.deserialize` for channels and
generic handlers with grpcio and grpc.aio. Run
`./gradlew :vmf:stageGrpcPackages` for local adapter
and runtime packages in `core/build/grpc/packages`. Browser support covers
binary snapshots. The grpc-js adapter runs on Node.

In an application, keep the service outside the model package. For example,
to exchange the `Shop` defined above, write `api.proto` beside your application code.

```proto
syntax = "proto3";
package demo.services;
import "demo/shop/model.proto";

service Inventory {
  rpc Restock (.demo.shop.Shop) returns (.demo.shop.Shop);
}
```

Generate your native client with the model and service include directories.
Here the working directory contains `api.proto`. Use matching C++ Protobuf
and gRPC libraries and link the generated message and service sources.

```sh
protoc -I. -Ibuild/generated-src/vmf-main-protobuf --cpp_out=build/cpp api.proto
protoc -I. -Ibuild/generated-src/vmf-main-protobuf --grpc_out=build/cpp \
    --plugin=protoc-gen-grpc="$(command -v grpc_cpp_plugin)" api.proto
```

For Java, build `vmf-protobuf` as above, then
`./gradlew -p advanced/grpc/java test publishToMavenLocal`. Depend on the matching
`eu.mihosoft.vmf:vmf-grpc` and choose a transport. The adapter exposes
`grpc-api`. The [example host](../advanced/grpc/workshop/java/Workshop.java)
also uses `grpc-stub` and `grpc-netty-shaded`. Bind the service path
`/demo.services.Inventory/Restock` to your typed model and codec.

```java
import eu.mihosoft.vmf.grpc.VmfMethodDescriptors;

var restock = VmfMethodDescriptors.unary(
        "demo.services.Inventory", "Restock", Shop.class, Shop.class, codec);
```

For streams use `serverStreaming`, `clientStreaming` or `bidiStreaming`.
Use `VmfGrpcMarshallers.forType(Shop.class, codec)` to build a descriptor by hand.
Register the service using `serverBuilder.addService(VmfGrpcMarshallers.forServer(service))`.
This moves request parsing inside an error handler so malformed input reaches the
client as `INVALID_ARGUMENT`. The wrapper cancels the handler on a rejected stream.
An application that already processed earlier messages must handle its own rollback.

For .NET, `./gradlew :vmf:stageGrpcPackages` packs `Mihosoft.Vmf.Grpc` and
the matching runtime into `core/build/grpc/packages/nuget`. Reference the adapter
from that local feed. It uses `Grpc.Core.Api`. The
[example host](../advanced/grpc/workshop/csharp/Program.cs) uses
`Grpc.Net.Client` and `Grpc.AspNetCore.Server` for transport.

```csharp
using Grpc.Core;
using Mihosoft.Vmf.Grpc;

var request = VmfGrpcMarshallers.ForRequest<Shop>(ModelSnapshot.Registry);
var response = VmfGrpcMarshallers.ForType<Shop>(ModelSnapshot.Registry);
var restock = new Method<Shop, Shop>(MethodType.Unary,
    "demo.services.Inventory", "Restock", request, response);
```

Each message is one complete snapshot. Reference IDs have no meaning in
another message, including the next message in the same stream. For a polymorphic
root such as `Item`, use the declared VMF base type on both hosts and the
generated `ItemVariant` message in the service. Browser transport is outside
this contract.

The [transport checks](../advanced/grpc/python/examples/transport.py) send both damaged
bytes and an application-invalid catalog to each server. Both produce
`INVALID_ARGUMENT`, including on the second message of a client stream.
A stalled stream reaches its deadline, a duplex stream can be cancelled
after one reply, and 16 concurrent edits succeed on the same channel after
these failures. The tests also check a 4 MiB request and rejection of the
next byte with `RESOURCE_EXHAUSTED`.

### Size limits and native publishing

The default gRPC receive limit is 4 MiB per message. To allow an 8 MiB graph,
set `maxInboundMessageSize(8 * 1024 * 1024)` on the Java
[channel](https://grpc.github.io/grpc-java/javadoc/io/grpc/ManagedChannelBuilder.html#maxInboundMessageSize(int))
and [server](https://grpc.github.io/grpc-java/javadoc/io/grpc/ServerBuilder.html#maxInboundMessageSize(int))
builders. In .NET set [`MaxReceiveMessageSize`](https://learn.microsoft.com/en-us/aspnet/core/grpc/configuration?view=aspnetcore-10.0)
to the same byte count on the channel options and in `AddGrpc`.
The codec's own byte and nesting limits still apply. The adapter checks the
byte limit before coalescing segmented input in .NET and bounds the stream read in Java.

With a current .NET 10 SDK and the platform's native build tools, run
`./gradlew :vmf:verifyGrpcAot` to compile the .NET example with trimming and
AOT analyzers, then run the native client and server against Java.
To include the generated C++ client in this check run `./gradlew :vmf:verifyGrpcCppAot`.
This checks the generated model, its metadata and the snapshot marshaller.
Reflective discovery of delegated operations and replay checks for legacy
immutable types require preserved metadata. Qualify application-specific
external codecs separately.

## Measure time and allocation

Run `./gradlew :vmf:benchmarkProtobuf` locally. The [benchmark](../conformance/protobuf/java/SnapshotBenchmark.java)
uses one catalog with alternating tools and parts, 64-bit serials, a favorite and
repeated references to contained items. It validates restored types, values and
object identities before timing. Each operation has three warm-up batches and
seven measured batches. The report shows median time and allocating-thread
bytes per operation where the JVM exposes them. These bytes count temporary
objects as well as output. They do not measure peak or retained memory.

The VMF Protobuf and Jackson paths encode or reconstruct the full graph.
Google Protobuf `DynamicMessage` measures just the schema-driven message work.
It does not build VMF objects or resolve references. The task has no timing
thresholds and runs separately from verification. Compare repeated runs on the
same machine and JVM.

## Evolve a model

Adding a field at a fresh number lets old readers skip it and new readers
use their default for old messages. Removing a field retires its number.
Changing a default can change how old messages are interpreted. A new
subtype or enum constant requires upgrading readers before sending it.

- Re-run the update after adding or removing fields. Review the diff just like
  a public API change. Retired numbers stay reserved. When merging independent
  additions that chose the same free number, start from the already accepted
  lock and repeat the update on the merged declarations.
- To rename an active property or concrete type, pin its existing number
  with `@WireTag(n)` as part of the rename. A pin on a getter applies wherever
  it is inherited. A separate `@WireName(format = "protobuf", value = "...")`
  controls only the generated identifier. JSON aliases can contain punctuation
  and never determine a schema name.
- Use `@WireExtensible` before the first publication of a concrete type that
  may acquire subtypes. This reserves the variant shape from the outset.
  Use `@WireNullElements` for scalar lists that need nullable elements.
- The update rejects a change of encoding. To retire changed numbers, remove
  any conflicting pins and run with `-PvmfWirePolicy=RETIRE_CHANGED`,
  `-Dvmf.wirePolicy=RETIRE_CHANGED` or CLI `--retire-changed`. Old readers
  skip the new fields. To explicitly accept an incompatible layout, use
  `ALLOW_BREAKING` or CLI `--allow-breaking`. A root changing from direct
  to variant also needs a new agreement with its readers. A tag change by
  itself cannot make those root bytes compatible.

### Test both directions before deploying a schema change

Run `./gradlew :vmf:verifyProtobufEvolution` for Java, C#, TypeScript and
Python. Add a C++17 compiler, protoc and matching libprotobuf and run
`./gradlew :vmf:verifyProtobufEvolutionCpp` to include a native editor built
from each schema. On Windows use `gradlew.bat` with the native tools in WSL.

The [inventory example](../conformance/protobuf/evolution/) runs
[v1](../conformance/protobuf/evolution/v1/Inventory.java) and
[v2](../conformance/protobuf/evolution/v2/Inventory.java) in separate processes
under the same package name. It checks the original saved bytes, the locks
and every pair of editors, including two versions of the same language.
Both revisions use the current runtime for their respective target.

The same tasks [resume a Panel recording](change-journal.md#use-binary-checkpoints-with-recorded-edits)
from Protobuf checkpoints before and after a property rename. The four VMF
targets replay the archived JSON. C++ reads and edits the resulting binary
model using only the generated messages.

| Change | What the receiving application sees |
|---|---|
| Rename `name` to `label` with `@WireTag(3)` | Both readers see the same value. Clearing the default still clears field 3. |
| Remove `note` and add `active` | Field 4 stays reserved. An old document has no field 7, so the v2 VMF reader gets its default `true`. |
| Change `price` from integer to string | Ordinary update fails. With `RETIRE_CHANGED`, field 5 stays reserved and the string uses field 8. Neither version converts the other's price. |
| Add `Sensor` as a new `Item` subtype | The old VMF reader rejects this item. The old C++ parser returns a variant with no selected alternative, which the application must reject. |

**An edit through an older application can lose data.** If the v2 document
contains `active=false`, an older VMF editor skips that field when loading
and omits it on save. Reopening in v2 then gives `true`. The example's
C++ editor modifies the parsed message in place, preserving unknown fields,
so the original `false` survives. Upgrade all applications that rewrite
snapshots before relying on new fields. Use an explicit migration when
a changed representation must preserve its old value.

## Verify the contract

Set `VMF_TEST_GRPC=1` when running `sh ./build-and-test-all.sh` or
`build-and-test-all.bat` to include the schema checks and both the source and
packaged Workshop tests in the Java build. They are opt-in.

In the VMF checkout, `./gradlew :vmf:verifyProtobufSchemas` generates the portable
schemas, compiles them together with a pinned protoc and checks independent
wire fixtures. `./gradlew :vmf:updatePortableWireLocks` is the explicit
maintenance task for the checked-in conformance models.

TypeScript and Python snapshot registries also expose the locked type IDs, field
numbers, wire signatures and enum tables through `ProtobufMetadata`. Run
`./gradlew :vmf:verifyProtobufRegistries` to compare those entries with the locks.

Run `./gradlew :vmf:verifyPortableContract` for the shared scenarios, byte
fixtures, all 12 directions of exchange between four runtimes, malformed inputs,
mutation tests, model evolution and comparisons against Google's DynamicMessage.
Update byte fixtures deliberately via `:vmf:updateProtobufFixtures` and
review the hex diff.

On Linux with a C++17 compiler and matching protoc and libprotobuf, run
`./gradlew :vmf:verifyProtobufCpp`. The [native client](../conformance/protobuf/cpp/catalog.cpp)
receives a VMF catalog, edits a tool, adds a new part and redirects a
reference. It also edits a shared immutable definition and returns an alias
before its target. Java, TypeScript and Python check the replies including reference
identity. The same task checks all generated C++ translation units. On Windows,
`gradlew.bat :vmf:verifyProtobufCpp` runs the native tools in the default WSL
distribution. Set `PROTOC` and `CXX` in the native environment to select specific tools.

`:vmf:verifyProtobufNet` checks Java → C# → Java and runs with the portable
suite. Running `:vmf:verifyProtobufCppNet` creates a fresh C++ reply, reads it in
.NET, edits the model again and has Java verify the combined changes.

For local native qualification, run `./gradlew :vmf:verifyProtobufNative`.
It combines C++ schema compilation, the two-revision tests, C++ snapshot
exchange including .NET and checks of unknown fields. Install a C++17 compiler,
`protoc`, the matching Protobuf development libraries and `pkg-config`.
The scripts use `protobuf.pc` for include paths and transitive libraries such as
Abseil. Older installations without that metadata fall back to `-lprotobuf -pthread`.
A manual run of [VMF CI](../.github/workflows/gradle.yml) also runs the native
checks on Linux with JDK 17. Regular pushes and pull requests run the four-target
checks through `verifyPortableContract`. Use the separate
[gRPC tasks](../advanced/README.md) to test generated RPC stubs.
