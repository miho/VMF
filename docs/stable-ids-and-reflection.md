# Stable IDs (`@Id`), Wire Names (`@WireName`), and Reserved `vmf:*` Reflection Metadata

VMF models can declare a domain identifier property with `@Id` so that reference-aware documents and portable change journals use your domain IDs directly — without synthetic `@vmf-id` noise and without hand-written journal binding boilerplate — and can declare default or per-format serialization names with `@WireName`. In parallel, built-in VMF declarations are projected into the reserved `vmf:*` reflection annotation namespace uniformly across Java, C#, TypeScript, and Python.

---

## Quick Adoption (3 Steps)

### 1. Mark your identifier property with `@Id`

Annotate a single-valued `String` or `java.util.UUID` property on a model interface (or on a shared `@InterfaceOnly` base interface):

```java
package com.example.plant.vmfmodel;

import eu.mihosoft.vmf.core.*;

@ExternalType(pkgName = "java.util")
interface UUID {}

@InterfaceOnly
interface Identified {
    @Id
    String getId();
}

@WireName("plant")
@WireName(value = "PlantDocument", format = WireName.XML)
interface Plant extends Identified {
    @WireName("plant_name")
    @WireName(value = "plant-name", format = WireName.XML)
    String getName();

    @Contains(opposite = "plant")
    Vessel[] getVessels();

    @Contains(opposite = "plant")
    Sensor[] getSensors();

    @Refers(opposite = "primaryFor")
    Vessel getPrimaryVessel();

    Sensor[] getWatchedSensors();
}

interface Vessel extends Identified {
    String getLabel();

    @Refers(opposite = "primaryVessel")
    Plant getPrimaryFor();

    @Container(opposite = "vessels")
    Plant getPlant();
}

interface Sensor {
    @Id
    UUID getUid();

    String getKind();

    @Container(opposite = "sensors")
    Plant getPlant();
}
```

**Rules for `@Id`:**
- At most **one** `@Id` property per model type (including inherited properties).
- Must be a single-valued `String` or `java.util.UUID` property (never a collection, map, containment, reference, primitive, or synced property).
- Inherited automatically from `@InterfaceOnly` or concrete supertypes.

### 2. Write & read clean reference-aware snapshots

Reference-aware writers in **Java** (`VMFJacksonModule.withReferences(true)` for JSON/YAML/XML), **C#** (`ModelSnapshot.Write`/`Read` for JSON/YAML/XML), **TypeScript** (`ModelSnapshot.write`/`read` for JSON), and **Python** (`ModelSnapshot.write`/`read` for JSON) automatically pick up `@Id` and `@WireName`:

```json
{
  "id": "plant-1",
  "plant_name": "Pilot",
  "vessels": [
    { "id": "vessel-1", "label": "Feed" },
    { "id": "vessel-2", "label": "Mix", "primaryFor": "plant-1" }
  ],
  "sensors": [
    { "uid": "980e13c6-84a0-49d6-821d-737269635aef", "kind": "level" }
  ],
  "primaryVessel": "vessel-2",
  "watchedSensors": ["980e13c6-84a0-49d6-821d-737269635aef"]
}
```

Compare this with models *without* `@Id`, where VMF had to inject synthetic `"@vmf-id": "1"`, `"@vmf-id": "2"` fields and rewrite references as `"1"`, `"2"`. With `@Id`, your JSON/YAML/XML documents use your own domain IDs directly and omit `@vmf-id` (`vmf-id` in XML) completely.

### 3. Zero-boilerplate change journals (Java & C#)

With `@Id` declared on your model types, you no longer need a hand-written `JournalBinding` switch over every model class — or a custom `ChangeJournal` Jackson serializer:

**Java:**
```java
JournalBinding binding = JournalBinding.forModel("plant.twin", 1, Plant.class);

ChangeJournal journal = JournalRecorder.recordFrame(working, binding, checkpointId, 0L, model -> {
    Vessel v2 = Vessel.newBuilder().withId("vessel-2").withLabel("Mix").build();
    model.getVessels().add(v2);
    model.setPrimaryVessel(v2);
});

// Direct JSON/YAML/XML serialization through VMFJacksonModule (or VMFJournalCodec):
ObjectMapper mapper = new ObjectMapper().registerModule(
        VMFJacksonModule.newInstance(VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL)
                .withModelWireTypeAliases(Plant.class)
                .withReferences(true));
String json = mapper.writeValueAsString(journal);
ChangeJournal restored = mapper.readValue(json, ChangeJournal.class);

Plant replayed = JournalReplayer.replay(checkpoint, binding, checkpointId, restored);
```

Optional customization on `ModelJournalBinding`:
- `.withWirePropertyNames()` — use `@WireName` (`vmf:wire:name:journal` / `vmf:wire:name`, or legacy `vmf:jackson:rename`) wire names in journal entries.
- `.withSimpleTypeNames()` — use simple class names (`"Vessel"`) instead of qualified names when no `@WireName` (`vmf:wire:type:journal` / `vmf:wire:type`) is declared.
- `.withTypeAlias("vessel/v1", Vessel.class)` — override individual wire type names.
- `.withValueCodecs(codecs)` — supply custom external value codecs beyond the standard ones (`UUID` is built in).

**C#:**
```csharp
var binding = ModelSnapshot.CreateJournalBinding("plant.twin", 1);
// Equivalent to: JournalBinding.ForModel("plant.twin", 1, ModelSnapshot.Registry)

var journal = JournalRecorder<Plant>.RecordFrame(working, ModelSnapshot.Registry, binding, checkpointId, 0L, model =>
{
    var v2 = new Vessel { Id = "vessel-2", Label = "Mix" };
    model.Vessels.Add(v2);
    model.PrimaryVessel = v2;
});

string json = JournalJson.Write(journal);
Plant replayed = JournalReplayer.Replay(checkpoint, binding, checkpointId, JournalJson.Read(json), ModelSnapshot.Registry);
```

#### Choosing journal keys

Both bindings already select journal type aliases automatically. Existing recordings use model property names.
For a wire-name recording, choose the same mode on both sides, including the reader. The C# opt-in requires a
runtime version `0.5.0-preview.3` or later.

```java
var binding = JournalBinding.forModel("Panel", 1, Panel.class).withWirePropertyNames();
```

```csharp
var binding = ModelSnapshot.CreateJournalBinding("Panel").WithWirePropertyNames();
```

The [runnable exchange](../examples/journal-interop/README.md) edits an existing gauge and attaches another.
Both edits and creation records use `levelMm` by default and `reading` in wire mode. JSON snapshots always
use `level_mm`. Journal keys prefer a journal-specific name, then a default `@WireName`, then a legacy
`vmf:jackson:rename`, then the model name. C# checks for duplicate keys per type when creating the binding.
Calling the method returns a new binding and preserves ID resolution, type factories and value codecs.

---

## Option B Semantics & Implications

VMF uses **Option B** for `@Id` on the wire: on mutable types that declare `@Id`, the declared `@Id` property itself *is* the reference identity, and synthetic `@vmf-id` is omitted. Before adopting `@Id` in a model, review these design implications carefully:

### 1. Document-wide uniqueness (across all types)
Reference fields on the wire hold a bare ID string (e.g., `"primaryVessel": "vessel-2"`), not a `(type, id)` tuple. Therefore, **every non-null `@Id` value must be unique across the entire serialized document**, even across different model types.
- **Implication:** If a `Plant` has `id = "1"` and a contained `Vessel` also has `id = "1"`, writing or reading the document fails with a duplicate-ID error.
- **Best practice:** Use type-prefixed IDs (`"plant-1"`, `"vessel-1"`, `"sensor-1"`), hierarchical IDs, or `@Id UUID` (which is globally unique by construction and serialized in canonical lower-case 8-4-4-4-12 form).

### 2. Null and empty `@Id` values
- **Empty string (`""`):** Always rejected on both write and read (even if the object is not referenced).
- **`null` `@Id`:** Permitted on an object that is **never referenced** in the document (so drafts or newly instantiated objects can still be serialized as plain containment nodes). If any reference in the document points to an object whose `@Id` is `null`, writing fails with an error.
- **Change journals:** `JournalBinding.forModel(...)` / `JournalBinding.ForModel(...)` requires every reachable object in the journaled graph to have a non-null, non-blank `@Id` value (just like manual journal bindings).

### 3. Mixed models (types with and without `@Id`)
You can adopt `@Id` incrementally on selected types in a model:
- Mutable types **with `@Id`** use their declared `@Id` value and omit `@vmf-id`.
- Mutable types **without `@Id`** seamlessly fall back to synthetic `@vmf-id` (`"1"`, `"2"`, …) when referenced.
- **Collision avoidance:** Synthetic `@vmf-id` assignment automatically skips any strings already used by declared `@Id` values in the same document. For example, if a `Board` has `@Id` `"1"` and a `Slot` has `@Id` `"2"`, the first referenced non-`@Id` `Marker` receives `"@vmf-id": "3"`.
- On read, a collision between a declared `@Id` and another object's `@vmf-id` is rejected.

### 4. Typed VMF readers vs. model-agnostic JSON tools
Because Option B omits `@vmf-id` on `@Id` types:
- **Typed VMF readers** (Java `VMFJacksonModule`, C# `ModelSnapshot`, TypeScript `ModelSnapshot`, Python `ModelSnapshot`) know from generated model metadata which property holds `@Id` and resolve all references cleanly across JSON, YAML, and XML.
- **Model-agnostic tools** (generic JSON graph viewers or scripts without VMF metadata) cannot tell from a raw JSON object alone whether `"id"`, `"code"`, or `"uid"` is the reference target key unless they know the schema or read `vmf:type:id-property` via reflection.
- **Interoperability / migration safety:** VMF readers **accept** documents that redundantly carry a *matching* `"@vmf-id"` alongside the declared `@Id` property (e.g., `"id": "vessel-2", "@vmf-id": "vessel-2"`), and **reject** a *conflicting* `"@vmf-id"` (e.g., `"id": "vessel-2", "@vmf-id": "other"`).

### 5. `@Immutable` types stay by-value
Option B reference-ID elision applies strictly to **mutable** model types.
- Per portable contract rule `J2`, references to `@Immutable` objects remain serialized by value (or shared-immutable `@vmf-id` in Java/C#).
- Consequently, repeating the same `@Immutable` value object in multiple places does **not** trigger false duplicate-`@Id` errors during snapshot serialization.
- If an `@Immutable` type declares `@Id`, `JournalBinding.forModel(...)` can still read that `@Id` for change-journal replay.

### 6. Draft-07 JSON Schema & plain JSON
- **Draft-07 JSON Schema (`VMFJsonSchemaGenerator` / `SnapshotSchema`):** In reference mode, mutable types with `@Id` omit `@vmf-id` from their generated schema `properties`; mutable types without `@Id` retain `@vmf-id`.
- **Plain JSON (`J5`):** In plain mode (`plain = true` / without `withReferences(true)`), `@Id` behaves as a normal scalar field and non-containment references to mutable objects remain rejected (or omitted when `ReferenceMode.OMIT` is selected).

### 7. Mutating `@Id` at runtime
VMF treats `@Id` as an ordinary model property at runtime (so builders, deserializers, and initial setup can populate it normally). However, mutating an object's `@Id` while a change journal is actively recording breaks object identity continuity and is rejected by `JournalRecorder` / `JournalReplayer`. Set `@Id` once at creation time and treat it as immutable thereafter.

---

## Wire Names (`@WireName`)

`@WireName` controls how model types and properties are named on the wire across serialization formats and target languages:

```java
@WireName("plant")                                           // default for all formats
@WireName(value = "PlantDocument", format = WireName.XML)    // XML root/discriminator override
@WireName(value = "plant/v1", format = WireName.JOURNAL)     // ChangeJournal type name override
@WireName(value = "plant_pb", format = "protobuf")           // custom format (extensible without changing vmf-core)
interface Plant {
    @WireName("vol_l")                                       // default property wire name
    @WireName(value = "volume-liters", format = WireName.XML)// XML element name override
    double getVolumeLiters();

    @WireName(value = "$ref", format = WireName.JSON)        // JSON-only override (non-XML-NCName is fine in JSON)
    @WireName(value = "external-ref", format = WireName.XML) // valid XML NCName for XML
    String getExternalRef();
}
```

- **Resolution precedence for format `<fmt>`:** `vmf:wire:{type|name}:<fmt>` → `vmf:wire:{type|name}` (or legacy `vmf:jackson:rename`) → model qualified type / property name.
- **Built-in format constants:** `WireName.ALL` (`""`), `WireName.JSON` (`"json"`), `WireName.XML` (`"xml"`), `WireName.YAML` (`"yaml"`), `WireName.JOURNAL` (`"journal"`). Any lowercase identifier matching `[a-z][a-z0-9_-]*` is accepted for custom formats (`VMFJacksonModule.withFormat("<fmt>")` selects a custom format explicitly in Java).
- **Inheritance:** Type-level `@WireName` is **not** inherited by subtypes; property-level `@WireName` **is** inherited from supertypes/traits and can be overridden on `@Override` getters.
- **Validation:** Blank values, duplicate entries for the same format, reserved wire fields (`@vmf-type`, `@vmf-id`, and `vmf-type`/`vmf-id` for XML), non-NCName XML overrides, and per-format collisions across types or properties are rejected at generation time.
- **Soft backward compatibility:** Legacy `@Annotation(key = "vmf:wire:type", value = "...")` and `@Annotation(key = "vmf:jackson:rename", value = "...")` remain accepted (and may be combined with format-specific `@WireName` overrides, while conflicting default declarations are rejected).

---

## Inspecting an interface-only declaration in Java

The `Identified` interface in the example above can describe its properties even
when no concrete implementation exists. The same API works on a `Type` obtained
from `reflect().allTypes()`.

```java
var declaration = Identified.type().reflect();
var id = declaration.propertyMetadata().stream()
        .filter(p -> p.getName().equals("id"))
        .findFirst().orElseThrow();
System.out.println(id.getTypeName());  // java.lang.String
System.out.println(declaration.annotationByKey("vmf:type:id-property")
        .orElseThrow().getValue());    // id
```

The result includes inherited properties in reflection order. Properties added
by subtypes, such as `Plant.getVessels()`, stay on those subtypes. For a generic
interface, the declaration retains its type parameters. A type reached through
`superTypes()` resolves them using the supplied arguments.

Use `propertyByName()` to inspect annotations, multiplicity and constraints.
Reading or changing a value and registering a listener require an instance.
`@InterfaceOnly` types still have no construction factory.

Regenerate existing Java models with the updated VMF generator and use the matching
runtime. Earlier generated interfaces lack the declaration table. Reflecting on
one reports which type needs regeneration.

## Reserved `vmf:*` Reflection Annotations (`F3`)

Every VMF target exposes annotations via one unified key/value model (`Annotation` in Java, `ModelAnnotation` in C#, `{ key, value }` in TypeScript, `ModelAnnotation(key, value)` in Python). User `@Annotation(key = ..., value = ...)` entries appear first; built-in VMF semantics are projected under the reserved `vmf:` prefix so tools, UI generators, serializers, and validators can inspect model metadata uniformly across languages without target-specific reflection hacks.

> Keys starting with `vmf:` are reserved by VMF. Manually declaring `@Annotation(key = "vmf:property:id", ...)`, `@Annotation(key = "vmf:type:id-property", ...)`, `@Annotation(key = "vmf:wire:name", ...)`, or format-qualified `vmf:wire:*:<format>` keys is rejected at generation time; use `@Id` and `@WireName` instead. Legacy `@Annotation(key = "vmf:wire:type", ...)` and `@Annotation(key = "vmf:jackson:rename", ...)` remain accepted for soft backward compatibility.

### Type-level `vmf:*` keys

| Key | Value format | When emitted |
|---|---|---|
| `vmf:type:immutable` | `""` | Type is annotated with `@Immutable` |
| `vmf:type:interface-only` | `""` | Type is annotated with `@InterfaceOnly` |
| `vmf:type:id-property` | `<propertyName>` (e.g. `"id"`, `"code"`, `"uid"`) | Type declares or inherits an `@Id` property |
| `vmf:type:equality` | `"INSTANCE"`, `"CONTAINMENT_AND_EXTERNAL"`, or `"ALL"` | Type declares `@VMFEquals` or inherits a non-`INSTANCE` `@VMFModel(equality = ...)` |
| `vmf:type:doc` | Documentation text | Type declares non-empty `@Doc(...)` |
| `vmf:type:delegate` | Fully qualified delegation class name | Type declares a constructor `@DelegateTo` hook |
| `vmf:wire:type` | Default wire discriminator / type alias | Type declares `@WireName("...")` (or legacy `@Annotation(key = "vmf:wire:type", value = "...")`) |
| `vmf:wire:tag` | Concrete type ID in the package | Concrete type in a [locked package](protobuf-and-grpc.md) |
| `vmf:wire:protobuf` | Direct or variant encoding and optional synthetic ID support | Type in a locked package |
| `vmf:wire:type:<format>` | Format-specific wire type override (e.g. `xml`, `json`, `yaml`, `journal`, or custom) | Type declares `@WireName(value = "...", format = "<format>")` |

### Property-level `vmf:*` keys

| Key | Value format | When emitted |
|---|---|---|
| `vmf:property:id` | `"true"` | Property is marked with `@Id` (including inherited) |
| `vmf:wire:name` | Default wire field/element name | Property declares `@WireName("...")` |
| `vmf:wire:tag` | Effective field number in this concrete message | Serialized property in a locked package |
| `vmf:wire:protobuf` | Wire signature, optional clear flag and enum table | Serialized property in a locked package |
| `vmf:wire:name:<format>` | Format-specific wire field/element override (e.g. `xml`, `json`, `yaml`, `journal`, or custom) | Property declares `@WireName(value = "...", format = "<format>")` |
| `vmf:property:containment-info` | `"none"`, `"contained"`, `"contained:<opposite>"`, `"container"`, or `"container:<opposite>"` | Always emitted on every property |
| `vmf:property:reference-opposite` | `""` or `<oppositePropertyName>` | Emitted on non-containment model reference properties |
| `vmf:property:reference-default` | `"true"` | Property declares a reference default |
| `vmf:property:default` | Raw `@DefaultValue` expression string (e.g. `"\"untitled\""`) | Property declares `@DefaultValue(...)` |
| `vmf:property:getter-only` | `"true"` | Property is marked `@GetterOnly` |
| `vmf:property:ignore-equals` | `"true"` | Property is marked `@IgnoreEquals` |
| `vmf:property:ignore-to-string` | `"true"` | Property is marked `@IgnoreToString` |
| `vmf:property:doc` | Documentation text | Property declares non-empty `@Doc(...)` |
| `vmf:property:sync-with` | `<oppositePropertyName>` | Property declares `@SyncWith(opposite = ...)` |
| `vmf:property:order` | Integer string (e.g. `"1"`) | Property declares `@PropertyOrder(index = ...)` |
| `vmf:collection:key` | Key property name | Property declares `@Keyed(by = ...)` |
| `vmf:constraint:required` | `"true"` | Property is marked `@Required` |
| `vmf:constraint:multiplicity` | `"lower=<n>,upper=<m>,ordered=<bool>,unique=<bool>"` | Property declares explicit `@Multiplicity(...)` |
| `vmf:constraint:range` | Comma-separated present bounds, e.g. `"min=0,minInclusive=true,max=100,maxInclusive=true"` | For each `@Range(...)` on property |
| `vmf:constraint:length` | `"min=<n>,max=<m>"` or `"min=<n>"` (when `max < 0`) | For each `@Length(...)` on property |
| `vmf:constraint:pattern` | Pattern regex string | For each `@Pattern(...)` on property |
| `vmf:jackson:rename` | Legacy wire field name (soft-compatible) | Property declares legacy `@Annotation(key = "vmf:jackson:rename", value = "...")` |

### Inspecting `vmf:*` annotations at runtime

- **Java:**
  ```java
  Optional<String> idProp = plant.vmf().reflect()
          .annotationByKey("vmf:type:id-property")
          .map(Annotation::getValue);
  ```
- **C#:**
  ```csharp
  var idProp = ModelSnapshot.Reflection.Reflect(plant)
      .Annotations.FirstOrDefault(a => a.Key == "vmf:type:id-property")?.Value;
  ```
- **TypeScript:**
  ```ts
  const idProp = plant.vmfType.annotations
      .find(a => a.key === "vmf:type:id-property")?.value;
  ```
- **Python:**
  ```python
  id_prop = next(
      (a.value for a in plant.vmf_type.annotations if a.key == "vmf:type:id-property"),
      None,
  )
  ```
