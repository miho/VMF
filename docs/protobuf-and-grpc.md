# Protobuf snapshots and gRPC for native consumers

This snapshot preview gives each participating VMF model package a proto3 schema.
A C++ program can use ordinary generated messages and exchange the bytes of a
declared root message. VMF still owns construction, containment, references and
behavior. Service definitions and transport are separate. Java, C#, TypeScript and Python implement
the [wire rules P1–P9](../conformance/portable/CONTRACT.md#protobuf-extended-preview).
Their [portable tests](../conformance/portable/scenarios/protobuf.json) cover shared
mutable and immutable identities, defaults and malformed data.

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

## Send a snapshot from Java

The standalone JDK 11 module `eu.mihosoft.vmf:vmf-protobuf` depends on
`vmf-runtime`. For a local checkout, build with `./gradlew publishToMavenLocal`
and then `./gradlew -p protobuf test publishToMavenLocal`. Use the same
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
Regenerate schemas and update both peers together when using this preview.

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
.NET 10 and Python 3 available. This builds the [Workshop example](../examples/grpc-polyglot/README.md)
and starts a Java server with a .NET client, then a .NET server with a Java
client. Both use the same [service definition](../examples/grpc-polyglot/workshop_service.proto).
Run `./gradlew :vmf:verifyGrpcCpp` to call both servers from generated C++ too.

With Node 24, npm and Python 3.12 with pip, `./gradlew :vmf:verifyGrpcPolyglot`
also runs the [Node client](../typescript-grpc/examples/workshop.mjs) and
[Python client](../python-grpc/examples/workshop.py) against both hosts.
The four RPC shapes share the same marshallers. Each message contains a
self-contained graph. Identity is scoped to one message.

The [Node adapter](../typescript-grpc/README.md) provides `marshaller` and
`methodDefinition` for `@grpc/grpc-js`. The [Python adapter](../python-grpc/README.md)
provides `Marshaller.serialize` and `Marshaller.deserialize` for channels and
generic handlers with grpcio and grpc.aio. Run
`./gradlew :vmf:packTypeScriptGrpc :vmf:packPythonGrpc` for local adapter
and runtime packages in `core/build/target-runtimes`. Browser support covers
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
`./gradlew -p grpc test publishToMavenLocal`. Depend on the matching
`eu.mihosoft.vmf:vmf-grpc` and choose a transport. The adapter exposes
`grpc-api`. The [example host](../examples/grpc-polyglot/java/Workshop.java)
also uses `grpc-stub` and `grpc-netty-shaded`. Bind the service path
`/demo.services.Inventory/Restock` to your typed model and codec.

```java
import eu.mihosoft.vmf.grpc.VmfMethodDescriptors;

var restock = VmfMethodDescriptors.unary(
        "demo.services.Inventory", "Restock", Shop.class, Shop.class, codec);
```

For streams use `serverStreaming`, `clientStreaming` or `bidiStreaming`.
Use `VmfGrpcMarshallers.forType(Shop.class, codec)` to build a descriptor by hand.

For .NET, `./gradlew :vmf:packCSharpGrpc` packs `Mihosoft.Vmf.Grpc` and
the matching runtime into `core/build/target-runtimes`. Reference the adapter
from that local feed. It uses `Grpc.Core.Api`. The
[example host](../examples/grpc-polyglot/csharp/Program.cs) uses
`Grpc.Net.Client` and `Grpc.AspNetCore.Server` for transport.

```csharp
using Grpc.Core;
using Mihosoft.Vmf.Grpc;

var message = VmfGrpcMarshallers.ForType<Shop>(ModelSnapshot.Registry);
var restock = new Method<Shop, Shop>(MethodType.Unary,
    "demo.services.Inventory", "Restock", message, message);
```

Each message is one complete snapshot. Reference IDs have no meaning in
another message, including the next message in the same stream. For a polymorphic
root such as `Item`, use the declared VMF base type on both hosts and the
generated `ItemVariant` message in the service. Browser transport is outside
this preview.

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

## Evolve a model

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

## Verify the contract

In the VMF checkout, `./gradlew :vmf:verifyProtobufSchemas` generates the portable
schemas, compiles them together with a pinned protoc and checks independent
wire fixtures. `./gradlew :vmf:updatePortableWireLocks` is the explicit
maintenance task for the checked-in conformance models.

TypeScript and Python snapshot registries also expose the locked type IDs, field
numbers, wire signatures and enum tables through `ProtobufMetadata`. Run
`./gradlew :vmf:verifyProtobufRegistries` to compare those entries with the locks.

Run `./gradlew :vmf:verifyPortableContract` for the shared scenarios, byte
fixtures, all 12 directions of exchange between four runtimes, malformed inputs,
mutation tests and comparisons against Google's DynamicMessage.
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
suite. After the C++ step, `:vmf:verifyProtobufCppNet` reads the C++ reply in
.NET, edits the model again and has Java verify the combined changes.
