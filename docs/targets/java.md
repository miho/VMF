# Java language mapping

This guide describes the [0.7 development build](../0.7.md).
Use the matching generator and runtime for all examples. Commands explicitly
marked 0.6.0 install the current stable release.

Java hosts the generator and serves as a reference implementation. The
[portable contract](../../conformance/portable/CONTRACT.md) applies to Java
and its peers. Rule IDs such as T1 and C2 refer to that contract.

Portable modules include core, views, events, history, reflection, equality-modes, json, validation, collections,
externals, behavior, traversal.

All four targets implement [Protobuf v1 snapshots](../protobuf-and-grpc.md) (P),
[portable journals](../../conformance/portable/CONTRACT.md#portable-journal-profile)
(JP1–JP6, JSON and typed Protobuf) and the [modeling extensions](../../conformance/portable/CONTRACT.md#modules)
for edits, incoming references, typed properties, queries and local sync.
Java and C# also implement XML and YAML snapshots (M, Y) and the
[extended journal profile](../../conformance/portable/CONTRACT.md#extended-journal-profile)
(D1–D12, JSON, YAML and XML). Both journal profiles are previews.
Use `VMFJournalCodec` in `vmf-jackson` for text documents and
`VMFJournalProtobuf` in `vmf-protobuf` for portable binary records.

## Generating

The VMF Gradle and Maven plugins compile the model interfaces of a `vmfmodel` package and generate Java
sources; `VMF.generate(outputDir, interfaces...)` does the same from code. Generated code depends on
`vmf-runtime`; documents use `vmf-jackson`.

## Types and values (T)

| Model | Java |
|---|---|
| model type `X` | interface `X` with a generated implementation |
| create an object | `X.newInstance()`, or `X.newBuilder().withName("a").build()` |
| `@InterfaceOnly` type | interface without factory methods |
| several supertypes | the interface extends all of them |
| property declared again (T7) | the getter declared again; a narrower return type narrows the property |
| generic type (T8) | the same generic interface; a subtype binds its arguments |
| property `name` | `getName()`, `setName(value)` |
| `int`, `long`, `double`, `boolean` | the same primitives, never `null`; boxed types (`Integer`, ...) allow `null` |
| `byte`, `short`, `float`, `char` | the same primitives (T6); boxed types allow `null` |
| `String` and other object values | references that may be `null` |
| list property (`T[]`) | `VList<T>`, a `java.util.List` that reports its changes |
| `@DefaultValue` | the initial value of new objects |

## Collections (K)

| Model | Java |
|---|---|
| `Set<T>` of scalars | `VSet<T>`, a `java.util.Set` that reports its changes (`Change.setChange()`) |
| `@Multiplicity(kind = ORDERED_SET)` or `upper = n` list of scalars | a `VList<T>` that holds each value once or at most `n` values |
| `VMap<K, V>` | `VMap<K, V>`, a `java.util.Map` in insertion order that reports its changes (`Change.mapChange()`) |
| `Set<T>` of model objects, `ORDERED_SET` model list | `RefSet<T>`, `OrderedRefSet<T>` (`Change.referenceSetChange()`) |
| `@Contains @Keyed(by = "sku")` | a keyed `VList<T>` and `owner.findItemsBySku(key)` returning an `Optional` |
| in a read-only view or an `@Immutable` type | the same types, unmodifiable |
| `@DefaultValue` of a collection (K12) | the content of a new object's collection, applied after the construction hook; builders start with it and `with<Property>(...)` replaces it |

## Containment and references (C, R)

Setting a containment property or adding to a containment list moves the child: it leaves its previous owner,
and its container property changes with it. Opposite references are kept consistent on both sides. An edit
the contract rejects (a containment cycle, for example) throws an unchecked exception and leaves the model
unchanged; the exception type is not part of the contract.

Use `VMFReferences.findUsages(root, target)` to check incoming references once or
`VMFReferences.index(root)` in a try-with-resources block for repeated lookups (I1–I3).

## Equality and copies (Q, N)

| Rule | Java |
|---|---|
| content equality (Q1) | `x.vmf().content().equals(y)`, `x.vmf().content().hashCode()` |
| deep copy (Q3) | `x.vmf().content().deepCopy()` |
| language equality (N2) | `equals` and `hashCode` follow the equality mode |

Without `@VMFEquals` or `@VMFModel(equality = ...)`, `equals` is identity (`INSTANCE`). With
`CONTAINMENT_AND_EXTERNAL`, `equals` and `hashCode` are content equality; with `ALL`, references count too.
Hash-based collections such as `HashSet` therefore treat content-equal objects of such types as one element,
and an object of such a type must not change while it is a key in one.

## Views (V)

`x.asReadOnly()` returns a `ReadOnlyX`: getters only, lists as read-only lists of read-only views, and
`vmf().changes()` for listeners. `@Immutable` types have no setters; they are built with
`X.newBuilder()...build()`, and their lists cannot change.

## Events and history (E, H)

| Rule | Java |
|---|---|
| listen | `x.vmf().changes().addListener(change -> ..., recursive)` returns a `Subscription`; `unsubscribe()` removes it |
| a change | `change.object()`, `change.propertyName()`; `propertyChange()` (old and new value) or `listChange()` (added, removed or replaced elements with indices) |
| [group live changes](../undo-history.md#migration) | `x.vmf().edit(action)` keeps applied writes if the action throws |
| [group with rollback](../observing-models.md#edit-and-rollback) | `x.vmf().atomicEdit(action)` silently restores a supported tree if the action throws |
| [validate before commit](../model-validation.md#check-an-edit) | Call `x.vmf().content().requireValid()` last in the atomic body and catch failures outside it |
| [maintain a dependent value](../observing-models.md#maintain-dependent-properties) | `x.vmf().changes().maintain("name", rule)` registers one synchronous rule on this instance |
| [read a delegated query](../observing-models.md#read-a-delegated-query) | `x.hasApproval()` reads the tentative state when the model declares `hasApproval` with `query = true` |
| save a transaction | `ChangeRecorder.capture(x, action)` captures the writes for inspection or checked replay |
| checked replay | `change.isUndoable()`, `change.undo()`, `change.isRedoable()`, `change.redo()` on native changes and transactions |
| [live undo and redo](../undo-history.md#java) | `UndoHistory.open(x, 100)` retains up to 100 steps. Close the session when the editor closes. |

[Delegated queries](../observing-models.md#read-a-delegated-query) can read tentative values.
Register [maintenance rules](../observing-models.md#maintain-dependent-properties) before editing
to update dependent properties in the same operation. For a single `@Contains`
property, register on the owner. The rule receives `change.propertyChange().orElseThrow().newValue()`
after the parent links settle. Clearing the property supplies a null value.

For [edit completion (U1–U11, preview)](../observing-models.md#explicit-edit-completion),
use `x.vmf().changes().afterEdit(listener)`. Both edit methods take a synchronous action.
One nonempty outer edit gives one completion batch and one step with history open.
An atomic rollback gives neither. A listener failure after commit leaves the writes in place.

Checked redo refuses stale edits before writing. Ordinary
`change.apply(target)` remains unchecked. An item recorded with dependent
writes requires its original source and checks all the writes before applying them.

Use `maintain` for derived writes that must work in both edit forms. An
existing listener that writes during ordinary edits can use
`change.isReplay()` to avoid applying its updates twice. VMF sets
this flag on modeled notifications caused by native undo and redo on the
original object, including inverse links. Other observers still receive those notifications.
Edits made by a model listener during replay are fresh edits. Applying a value
to another object and replaying a portable journal also leave the flag false.

An `@Contains` relationship without a declared opposite still announces
ownership changes on the child. Native history records the owning edit once.
Undo and redo restore ownership through that edit.

Local and recursive listeners of one object run in the order they were added (E7). A change reaches the changed
object's listeners first, then the recursive listeners of its container, nearest first, whatever the order in
which they were added (E8). A listener may edit the model: the edit is delivered at once, before the remaining
listeners receive the current change, so a listener called later can receive a change whose new value is no
longer current (E9). Such an edit is recorded after the edit that triggered it, so undoing all recorded changes
restores the starting state (H4). Listeners added or removed during a delivery, exceptions thrown by listeners
and recordings started inside a listener are not specified.

Raw VCollections listeners on a property's list (`list.addChangeListener(...)`) are not model listeners: they run
in their own registration order around the model listeners, and edits they make can be recorded before the edit
that triggered them. Up to VMF 0.4.0, an ancestor's recursive listener that was added first ran before the
changed object's own listeners, and an ancestor's recording recorded a listener's edit before its cause.

## Typed properties (A, preview)

Use `Gauge.Properties.levelMm` to get, set, observe or inspect the property.
Use `ReadOnlyGauge.Properties.levelMm` on a projected owner. A managed collection
is edited through its getter. See [typed properties](../typed-properties.md)
for generics, deltas and filtering completed edits.

## Incremental queries (W, preview)

The optional `vmf-query` library uses these descriptors with `VMFQuery.from(panel, Gauge.class)`.
Use try-with-resources to close the observation. See the [Java example](../incremental-queries.md#java).

## Model synchronization (S, preview)

Use `eu.mihosoft.vmf:vmf-sync` for two independent VMF models. The
[workflow demo](../../examples/sync/java/WorkflowDemo.java) uses generated property
descriptors, factories and a try-with-resources session. See the [guide](../../examples/sync/README.md).

For V1 journal exchange, `JournalSession.fromCheckpoint` starts a private
replica. Use `checkpoint()` to export committed state and `recover(value)` to
catch up after missing frames. The [gRPC client](../../advanced/sync/transport/java/WorkflowClient.java)
passes `VMFJournalCodec::read` and `VMFJournalCodec::write` from `vmf-jackson`.
Use `JournalSession.openClient` for the initial save and
`JournalSession.resumeClient` with a stored `JournalClientState` and a synchronous
`ClientStore` to [restore an outstanding request](../../advanced/sync/transport/README.md#restart-a-client).

## Reflection (F)

Use `object.vmf().reflect().methodByName("sum")` to look up a [delegated method](../reflective-methods.md#java) by logical name (F6–F7).

Use `type.canInstantiate()`, `type.newInstance()` or `type.newBuilder().with("name", "a").build()`
with a type selected from `x.vmf().reflect().allTypes()`. An object's `Reflect` also exposes both
[construction methods](../reflective-construction.md#java).

`x.vmf().reflect().properties()` lists the properties in VMF property order (`F1`); `x.vmf().reflect().annotations()`
and `property.annotations()` return both user `@Annotation` pairs (`F2`) and reserved `vmf:*` metadata (`F3`, such as
`vmf:type:id-property`, `vmf:property:id`, `vmf:wire:type`, `vmf:wire:name`, `vmf:wire:*:<format>`, `vmf:property:default`, `vmf:constraint:*`); `annotationByKey("vmf:...")`
and `propertyByName(name)` look up single entries. See [Stable IDs, wire names, and reflection](../stable-ids-and-reflection.md).

## Documents (J)

vmf-jackson writes and reads snapshot documents with Jackson's `ObjectMapper`:

```java
VMFJacksonModule module = VMFJacksonModule.newInstance();
ObjectMapper mapper = new ObjectMapper().registerModule(
        module.withModelWireTypeAliases(Catalog.class).withReferences(true));   // @Id / @vmf-id and @vmf-type
String json = mapper.writeValueAsString(catalog);
Catalog copy = mapper.readValue(json, Catalog.class);
```

The no-argument factory and the `VMFJacksonModule.RUNTIME_TYPE.RELEASE` selector
have the same defaults in `0.6.0`. For compatibility with 0.5.0, use
`VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL`. See [Jackson API status](../../targets/java/jackson/README.md).

Mutable types declaring `@Id` (`String` or `UUID`) use their declared `@Id` value directly as the reference target ID
and omit synthetic `@vmf-id` (`J7`); types without `@Id` fall back to synthetic `@vmf-id`. Without
`withReferences(true)` the documents are plain (`J5`): references to mutable objects are rejected, or left out with
`withReferences(VMFJacksonModule.ReferenceMode.OMIT)`. Reference-aware snapshots preserve shared immutable instances
and identify members of immutable reference sets (J2). Plain snapshots write every occurrence inline.
`VMFJacksonModule` also serializes and deserializes `ChangeJournal` directly in JSON, YAML, and XML, and
`JournalBinding.forModel(modelId, version, Root.class)` builds a zero-boilerplate binding from `@Id` and `@WireName` metadata. `@WireName` supports per-format overrides (e.g. `WireName.JSON`, `WireName.XML`, `WireName.YAML`, `WireName.JOURNAL`, or custom formats selected via `VMFJacksonModule.withFormat(...)`).

## Validation (L)

| Rule | Java |
|---|---|
| validate | `x.vmf().content().validate()` returns a `ValidationReport`; `isValid()`, `getIssues()` |
| an issue | `ValidationIssue` with `getCode()` (`"vmf.range"`), `getPath()` (`"/segments/0/start"`), `getMessage()`, `getSeverity()`, `getObject()`, `getProperty()` |

Declared constraints report errors. `ModelValidator.builder()` adds application rules and can follow references
(`withFollowReferences(true)`); both are outside the contract. A pattern outside the portable subset (L5) is declared
`@Pattern(value = "...", portable = false)` and checked as written; C# and TypeScript need a counterpart for it.
Adding an element beyond the upper bound of a scalar list throws.

## External types (X)

An `@ExternalType(pkgName = ...)` stub names a Java type; the generated code uses that type directly.

| External type | Java |
|---|---|
| enum | the enum; documents write `name()` (X1); `@DefaultValue("Level.MEDIUM")` is Java code |
| `java.util.UUID` | `UUID`; Jackson writes the canonical lower-case form |
| `java.lang.Object` | `Object`; Jackson reads JSON as `null`, `String`, `Boolean`, `Integer`, `Long`, `BigInteger`, `Double`, `ArrayList` and `LinkedHashMap` |
| any other class | the class, written and read by Jackson (X5); content equality uses `equals` (X6) |

## Behavior (B)

A delegation class implements `DelegatedBehavior<Type>` and the delegated methods without the caller parameter.
VMF creates one instance per object and delegation class when the object first needs it and calls
`setCaller(object)`; a type-level `@DelegateTo` adds `on<Type>Instantiated()`, which the constructor calls before
it applies the declared defaults (B3). `x.vmf().behavior().set(behavior)` replaces the behavior of one object;
the replacement implements the generated `<Type>.Behavior` (B4). A builder sets every property after the hook
ran, so what the hook set does not survive `newBuilder()...build()` (the contract leaves this unspecified).

## Traversal (G)

| Rule | Java |
|---|---|
| traverse (G1, G2) | `x.vmf().content().stream(strategy)` or `iterator(strategy)` with `VIterator.IterationStrategy.CONTAINMENT_TREE`, `UNIQUE_NODE` (default), or `UNIQUE_PROPERTY`; works on read-only views too |
| enter/exit visitor (G3) | `VIterator.of(x, traversalListener, strategy)` drained via `hasNext()`/`next()` |
| writable cursor (G4–G6) | `VIterator` from `x.vmf().content().iterator(strategy)`: `set(replacement)`, `add(inserted)`, `isAddSupported()`; rejects edits on read-only views, immutable objects, root, cycles, and stale edges (`ConcurrentModificationException`) |

## Target-specific features (outside the portable contract)

Java is the generator host (Gradle & Maven plugins, IntelliJ integration, `vmfedit`) and additionally offers
Draft-07 JSON Schema generation, feature bundles, diff/merge/patches, `ModelValidator` application rules & reference
following, shallow copy, list `sort`/`removeIf`, JavaBeans `PropertyChangeListener`, raw VCollections list listeners,
and native transactions.
The optional `vmf-grpc` module provides [typed gRPC descriptors](../protobuf-and-grpc.md#call-a-service-over-grpc).
