# Protobuf snapshots for native consumers

This snapshot preview gives each participating VMF model package a proto3 schema.
A C++ program can use ordinary generated messages and exchange the bytes of a
declared root message. VMF still owns construction, containment, references and
behavior. Service definitions and transport are separate. Java and C# implement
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
Regenerate schemas and update both peers together when using this draft feature.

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
Binary readers and writers for these two targets are still pending.

Run `./gradlew :vmf:verifyPortableContract` for the shared scenarios, byte
fixtures, Java model tests and comparisons against Google's DynamicMessage.
Update byte fixtures deliberately via `:vmf:updateProtobufFixtures` and
review the hex diff.

On Linux with a C++17 compiler and matching protoc and libprotobuf, run
`./gradlew :vmf:verifyProtobufCpp`. The [native client](../conformance/protobuf/cpp/catalog.cpp)
receives a VMF catalog, edits a tool, adds a new part and redirects a
reference. It also edits a shared immutable definition and returns an alias
before its target. Java checks the replies including reference identity.
The same task checks all generated C++ translation units. When using
Windows and WSL on one checkout, run `gradlew.bat :vmf:verifyProtobufJava`,
then `bash conformance/protobuf/cpp/check-schemas.sh` and
`bash conformance/protobuf/cpp/run.sh` from the repository root in WSL,
then `gradlew.bat :vmf:verifyProtobufCppReply`.

`:vmf:verifyProtobufNet` checks Java → C# → Java and runs with the portable
suite. After the C++ step, `:vmf:verifyProtobufCppNet` reads the C++ reply in
.NET, edits the model again and has Java verify the combined changes.
