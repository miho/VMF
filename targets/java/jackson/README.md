# VMF Jackson for Java

Use `eu.mihosoft.vmf:vmf-jackson` at the same version as the VMF generator and runtime.
The generator is a build-time dependency. Applications can load models with `vmf-runtime`
and `vmf-jackson` without putting the generator on the runtime classpath.
For a containment tree with ordinary values, register the module once before using the mapper.

```java
ObjectMapper mapper = new ObjectMapper().registerModule(VMFJacksonModule.newInstance());
String json = mapper.writeValueAsString(playlist);
Playlist copy = mapper.readValue(json, Playlist.class);
```

In **0.5.1-SNAPSHOT**, `newInstance()`, `newInstance(VMFJacksonModule.RUNTIME_TYPE.RELEASE)`
and `newInstance(VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL)` all create a fresh instance
with the same defaults and wire format. This also applies to `VMFJsonSchemaGenerator`.
For code that must compile and run with **0.5.0**, keep the `EXPERIMENTAL` call.

Configure aliases, formats, validation and references before registering the module.
Use a separate module for each configuration. JSON `ObjectReader` and `ObjectWriter`
also work with streams created by an independent `JsonFactory`.

## Preparing the stable Java API

The `RELEASE` selector lets consumers test the proposed API on development builds.
The [release plan](../../../docs/RELEASING.md#next-release-scope) covers Jackson 2
model snapshots (plain and reference-aware JSON, YAML and XML) and the Draft-07 schema
for model JSON. XML needs the matching `jackson-dataformat-xml` dependency.
The [portable contract](../../../conformance/portable/CONTRACT.md) defines graph
identity, wire names and document semantics for other targets. The
[Workshop example](../../../examples/csharp-workshop/README.md) exchanges snapshots across languages.

Generated schemas number the serialized fields from zero in VMF reflection order,
including `@PropertyOrder` when declared. An explicit `vmf:jackson:schema:propertyOrder`
overrides the editor hint on that field. It does not change model traversal or field names.
See [sharing a schema with editors](../../../docs/model-validation.md#share-a-model-schema-with-editors).

Custom formats, feature bundles and [change journals](../../../docs/change-journal.md)
have their own compatibility policies. A snapshot factory selector does not change a
journal's preview status.

With the matching VMF plugin, generator and runtime in Maven local, run these
commands from `targets/java/jackson/`. The second selects a Jackson BOM for the tests and
consumer. The module still compiles against the baseline dependencies.

```sh
./gradlew test verifyPackagedJackson
./gradlew test verifyPackagedJackson "-PvmfJacksonTestVersion=2.22.1"
```

Run `./gradlew verifyPackagedJackson` alone for the [isolated consumer](consumer/build.gradle).
It resolves the freshly built JAR and Maven POM under `build/consumer/` without publishing.
Separate JVMs check JSON and YAML without the XML dependency, then all three formats with it.
The checks compare all three factory calls, exercise caller-owned JSON streams and read
existing [reference](../../../conformance/fixtures/archive-references.json) and
[XML](../../../conformance/fixtures/xml-additive-fields.xml) documents.

### Compatibility with VMF 0.5.0

Run `./gradlew verifyJacksonCompatibility` to exchange JSON, YAML and XML in both
directions with the published **0.5.0** generator, runtime and Jackson module from
Maven Central. Add `-PvmfJacksonTestVersion=2.22.1` to change the candidate's Jackson
version. The 0.5.0 side stays on Jackson 2.17.2 and uses `EXPERIMENTAL`. The candidate uses `RELEASE`.
Each side generates and compiles its own models. A separate JVM also runs the
unchanged consumer and model bytecode compiled against 0.5.0 with the new libraries.

| Document | What the consumer checks |
|---|---|
| [Settings](../../../conformance/models/src/main/vmf/eu/mihosoft/vmf/conformance/values/vmfmodel/DefaultSettings.java) | Plain values, renamed fields and inherited defaults |
| [Archive](../../../conformance/models/src/main/vmf/eu/mihosoft/vmf/conformance/values/vmfmodel/ArchiveRoot.java) | Shared references, null slots, list order and containment opposites |
| [Board](../../../conformance/portable/models/eu/mihosoft/vmf/portable/stableid/vmfmodel/StableId.java) | Explicit root alias, canonical UUIDs, repeated references and synthetic IDs that avoid declared string IDs |
| [Catalog](../../../conformance/portable/models/eu/mihosoft/vmf/portable/wirenames/vmfmodel/WireNames.java) | Base and derived entries, format-specific type and field names, legacy annotations and a reference to the derived instance |

Inspect the files under `build/consumer/work/exchange/<version>/`. The
[consumer checks](consumer/src/shared/java/IdentitySnapshots.java) also exercise
malformed and duplicate UUIDs, conflicting IDs, unresolved and incompatible
references, unknown and incompatible subtypes, and repeated JSON or YAML fields.
After a rejected read, the same mapper must still load a valid graph. The packaged consumer
runs the same checks with both selector values and the no-argument factory,
with and without the XML dependency. This exchange measures snapshot compatibility.
Schema tests check the editor hints and constraints separately.

## Model constraints

Jackson projects VMF multiplicity, numeric range, string length, and portable string patterns into Draft-07 JSON Schema. Configure `VMFJacksonModule.withModelValidator(validator)` to also validate the finished model after a read. See [model validation](../../../docs/model-validation.md) for the runtime API, schema extension hook, and reference behavior.

## Model-defined wire names

Put `@WireName("thermometer")` on a concrete model declaration to share its
discriminator across generated targets, or `@WireName("items")` on a property
getter whose wire name differs from its model name. Repeat `@WireName` with an
optional `format` argument to override a name for a specific format (e.g.
`@WireName(value = "ThermometerXml", format = WireName.XML)`, `WireName.JSON`,
`WireName.YAML`, `WireName.JOURNAL`, or any custom lowercase format string; use
`VMFJacksonModule.withFormat("<format>")` to select a custom format explicitly):

```java
@WireName("thermometer")
@WireName(value = "ThermometerXml", format = WireName.XML)
interface Thermometer extends Instrument {
    @WireName("vol_l")
    @WireName(value = "volume-liters", format = WireName.XML)
    double getVolumeLiters();
}
```

Configure the Java mapper and schema generator with
`withModelWireTypeAliases(Catalog.class)`, where `Catalog` is any concrete
generated type from that model. This registers the model's default and
format-specific aliases when polymorphism calls for a discriminator. Explicit
`withTypeAlias` configuration and legacy `@Annotation(key = "vmf:wire:type", ...)`
/ `@Annotation(key = "vmf:jackson:rename", ...)` annotations remain supported
for backward compatibility. See the
[four-language interchange example](../../../examples/csharp-workshop/README.md#reference-aware-snapshots).

## Reference-aware JSON and schema

Reference support is opt-in on both the mapper module and schema generator:

```java
var mapper = new ObjectMapper().registerModule(
        VMFJacksonModule.newInstance().withReferences(true));
var schema = VMFJsonSchemaGenerator.newInstance()
        .withReferences(true).generateSchema(MyModel.class);
```

The default mapper reads and writes contained models and immutable values as ordinary nested objects and arrays. It cannot represent a non-containment reference to a mutable object and rejects a model that has one when writing. Choose another `VMFJacksonModule.ReferenceMode` to change that: `withReferences(true)` (`ReferenceMode.IDS`) writes such references as ids, and `withReferences(ReferenceMode.OMIT)` writes the containment tree without them. For a property declared as `Set<Label>` with immutable `Label` elements, an existing JSON array such as `[{"text":"A"},{"text":"A"}]` produces two distinct labels. Field renames and type aliases apply in either mode.

Enable references when several fields must point to the same restored instance. In this document, `current` and the first entry of `history` share a label. The second entry is another label with the same text.

```json
{"current":{"@vmf-id":"1","text":"A"},"history":["1",{"text":"A"}]}
```

VMF assigns document-local IDs to shared immutable objects and immutable members of unique reference ends. It writes the first occurrence inline and subsequent occurrences as IDs. A single-use immutable scalar or sequence element retains its ordinary object shape. The reader accepts forward references and older by-value documents. Nested immutable values are constructed with their resolved targets. A cyclic immutable definition fails during reading.

JSON and YAML use `@vmf-id`. XML uses `vmf-id`. Mutable model types that declare an `@Id` property (`String` or `java.util.UUID`) use that declared property value directly as their reference target ID and **omit** synthetic `@vmf-id` / `vmf-id` (and omit `@vmf-id` from their Draft-07 schema properties); types without `@Id` fall back to synthetic IDs without colliding with declared `@Id` values. See [Stable IDs and reflection](../../../docs/stable-ids-and-reflection.md) for full Option B semantics and implications. In an XML model list, `<item/>` represents an empty concrete immutable object and `<item xsi:nil="true"/>` represents a null slot. An empty list has an empty outer property element. Older XML that used the same bare element for a null immutable slot and an empty immutable object reads that element as an empty object. The draft-07 schema describes the object and ID alternatives. Use the same reference setting and type aliases on the mapper and schema generator. The native reader checks ID uniqueness, resolution, type and reference-set membership, and restores opposite relationships.

## Managed maps, sets, and keyed entries

JSON and YAML store `VMap<String,V>` as an object. Other scalar key types use an array of entries. For example, `VMap<Integer,String>` can contain `[{"key":7,"value":"ready"},{"key":9,"value":null}]`. The reader decodes each key using its declared type and rejects duplicate keys in the entry array. XML stores both forms as a sequence of `entry` elements.

When reading a JSON or YAML model document, the module rejects repeated field names, including repeated `key` or `value` fields within one entry. Use the strings `"NaN"`, `"Infinity"`, and `"-Infinity"` for explicit non-finite floating-point keys or members. A numeric literal that exceeds the declared numeric range is rejected.

```xml
<readings>
  <entry><key>outlet temperature</key><value>21.5</value></entry>
  <entry><key>room:2</key><null>true</null></entry>
</readings>
```

The declared VMF map value type determines how the reader interprets `value`. An empty string has an empty `value` element. An empty managed map has an empty property element. Text containing a carriage return, an XML-forbidden character, or an isolated Java surrogate uses `key64` or `value64`. These fields contain the Base64 encoding of the original UTF-16 code units in big-endian order.

An unordered scalar set uses a JSON/YAML array or XML `member` elements. Duplicate or null members are rejected. Ordered unique lists retain their list order. The generated JSON Schema includes cardinality bounds and emits `uniqueItems` when JSON equality matches scalar membership. Java distinguishes positive and negative floating-point zero, so VMF checks floating-point uniqueness during deserialization.

A keyed containment list stores its entry objects in order. Enable `VMFJacksonModule.withReferences(true)` when an entry uses a mutable model reference as its key, so reload can resolve the original object within the graph. The schema requires the key field on entries in that list. VMF enforces uniqueness across those entry keys and across the keys of typed maps during loading. JSON Schema cannot express uniqueness by one field of an object array.

An ordered or unordered unique containment end writes its children inline. A unique reference end with mutable targets requires `withReferences(true)`. Each mutable target must be reachable through containment from the serialized root. An immutable target can be defined inline at any of its references. Null members, duplicate identities, unresolved IDs and wrong-type IDs fail on read.

## Portable change journals

`VMFJournalCodec` reads and writes preview journals in JSON, YAML, and XML, and `VMFJacksonModule` also serializes and deserializes `ChangeJournal` directly via `ObjectMapper`, `YAMLMapper`, and `XmlMapper` in the same canonical version 1 format. For models declaring `@Id`, `JournalBinding.forModel(modelId, version, Root.class)` constructs the binding automatically without hand-written switches. All current operation and value kinds use envelope version `1`. The reader accepts only that version and rejects the retired preview versions `2` through `6`. The model version in the journal is separate. [Journal formats and replay](../../../docs/change-journal.md)
