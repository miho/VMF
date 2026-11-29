# Stable IDs (`@Id`) and Reserved `vmf:*` Reflection Metadata

VMF models can declare a domain identifier property with `@Id` so that reference-aware documents and portable change journals use your domain IDs directly — without synthetic `@vmf-id` noise and without hand-written journal binding boilerplate. In parallel, built-in VMF declarations are projected into the reserved `vmf:*` reflection annotation namespace uniformly across Java, C#, and TypeScript.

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

@Annotation(key = "vmf:wire:type", value = "plant")
interface Plant extends Identified {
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

Reference-aware writers in **Java** (`VMFJacksonModule.withReferences(true)` for JSON/YAML/XML), **C#** (`ModelSnapshot.Write`/`Read` for JSON/YAML/XML), and **TypeScript** (`ModelSnapshot.write`/`read` for JSON) automatically pick up `@Id`:

```json
{
  "id": "plant-1",
  "name": "Pilot",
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

// Direct JSON/YAML serialization through VMFJacksonModule (or VMFJournalCodec for JSON/YAML/XML):
ObjectMapper mapper = new ObjectMapper().registerModule(
        VMFJacksonModule.newInstance(VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL)
                .withModelWireTypeAliases(Plant.class)
                .withReferences(true));
String json = mapper.writeValueAsString(journal);
ChangeJournal restored = mapper.readValue(json, ChangeJournal.class);

Plant replayed = JournalReplayer.replay(checkpoint, binding, checkpointId, restored);
```

Optional customization on `ModelJournalBinding`:
- `.withWirePropertyNames()` — use `vmf:jackson:rename` wire names in journal entries.
- `.withSimpleTypeNames()` — use simple class names (`"Vessel"`) instead of qualified names when no `vmf:wire:type` is declared.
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
- **Typed VMF readers** (Java `VMFJacksonModule`, C# `ModelSnapshot`, TypeScript `ModelSnapshot`) know from generated model metadata which property holds `@Id` and resolve all references cleanly across JSON, YAML, and XML.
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

## Reserved `vmf:*` Reflection Annotations (`F3`)

Every VMF target exposes annotations via one unified key/value model (`Annotation` in Java, `ModelAnnotation` in C#, `{ key, value }` in TypeScript). User `@Annotation(key = ..., value = ...)` entries appear first; built-in VMF semantics are projected under the reserved `vmf:` prefix so tools, UI generators, serializers, and validators can inspect model metadata uniformly across languages without target-specific reflection hacks.

> Keys starting with `vmf:` are reserved by VMF. Manually declaring `@Annotation(key = "vmf:property:id", ...)` or `@Annotation(key = "vmf:type:id-property", ...)` is rejected at generation time; use `@Id` instead.

### Type-level `vmf:*` keys

| Key | Value format | When emitted |
|---|---|---|
| `vmf:type:immutable` | `""` | Type is annotated with `@Immutable` |
| `vmf:type:interface-only` | `""` | Type is annotated with `@InterfaceOnly` |
| `vmf:type:id-property` | `<propertyName>` (e.g. `"id"`, `"code"`, `"uid"`) | Type declares or inherits an `@Id` property |
| `vmf:type:equality` | `"INSTANCE"`, `"CONTAINMENT_AND_EXTERNAL"`, or `"ALL"` | Type declares `@VMFEquals` or inherits a non-`INSTANCE` `@VMFModel(equality = ...)` |
| `vmf:type:doc` | Documentation text | Type declares non-empty `@Doc(...)` |
| `vmf:type:delegate` | Fully qualified delegation class name | Type declares a constructor `@DelegateTo` hook |
| `vmf:wire:type` | Wire discriminator alias (user-declared in `vmf:` namespace) | Type declares `@Annotation(key = "vmf:wire:type", value = "...")` |

### Property-level `vmf:*` keys

| Key | Value format | When emitted |
|---|---|---|
| `vmf:property:id` | `"true"` | Property is marked with `@Id` (including inherited) |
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
| `vmf:jackson:rename` | Wire field name (user-declared in `vmf:` namespace) | Property declares `@Annotation(key = "vmf:jackson:rename", value = "...")` |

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
