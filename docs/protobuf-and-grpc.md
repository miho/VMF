# Protobuf snapshots for native consumers

This snapshot preview gives each participating VMF model package a proto3 schema.
A C++ program can use ordinary generated messages and exchange the bytes of a
declared root message. VMF still owns construction, containment, references and
behavior. Service definitions and transport are separate. The [wire rules P1–P9](../conformance/portable/CONTRACT.md#protobuf-extended-draft)
are draft pending independent Java and C# qualification.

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
