# Portable VMF contract

Declare a model once as annotated Java interfaces. Its generated implementations
follow one contract. Targets that claim the same capability must agree on its
observable behavior. See the [module table](#modules) for current claims and the
[language mappings](#language-mappings) for each target's API.

## Native compilation

Generated Java models and their runtime must work in GraalVM Native Image. Generated C# models and
their runtime must work with .NET NativeAOT and trimming. The same model rules apply to native executables.
Changes to either target must preserve [AOT compatibility](../aot/README.md) and pass `:vmf:verifyAot`.
Model generation itself runs on a build JDK.

## Portable and extended modules

A new model target starts with `core`. It claims additional capabilities as it passes
their tests. The two tiers describe how the rules are specified and tested.

- **Portable modules** have shared [scenarios](README.md) for every applicable target.
  The four current targets implement the same set, with the equality module chosen
  according to the host language (N1–N3).
- **Extended modules** add capabilities such as Protobuf snapshots, edit completion
  and change journals. The checks can be shared scenarios, paired tests or exchanges
  between independent implementations. Each section identifies its required checks.

**Preview** marks a stability level. Implementations of a preview must agree
within a build. Rules and formats can change before stabilization.

A module can expose more than one profile. All four targets exchange the
[portable journal profile](#portable-journal-profile). Java and C# also implement the
[extended journal profile](#extended-journal-profile). The portable profile is
the common part of an optional feature. It adds no requirement to `core`.

## Core modeling vs. serialization

VMF separates **core modeling behavior** from **serialization and interchange** (similar to EMF's separation of
`EObject`/Ecore semantics from `Resource` persistence):

- **Core and behavioral modules (`core`, `views`, `events`, `history`, `reflection`, `equality-modes`/`identity-equality`,
  `validation`, `collections`, `externals`, `behavior`, `traversal`)** specify in-memory graph semantics that do not
  depend on any wire format.
- **Serialization (`json`)** specifies JSON as the universal cross-language interchange format that every target
  supports (reference-aware snapshots with `@vmf-id`/`@vmf-type`, plus plain external JSON).
- **Extended serialization** covers Protobuf v1 model snapshots (P), XML and YAML snapshots
  (M, Y), and both journal profiles (JP, D). Snapshot support and journal support are
  separate claims, even when both use JSON or Protobuf.
- **Extended modeling (`edits`, `reference-usages`, `typed-properties`, `incremental-queries`, `sync`)** covers edit completion, incoming references, typed property access, live queries and local synchronization.
- **Native integrations** include JavaBeans listeners, .NET collection binding and
  build tooling. They adapt shared model behavior to each language. See
  [language mappings](#language-mappings) and [target-specific features](#not-part-of-the-cross-language-contract).

## Modules

| Module | Tier | Category | Rules | Claimed by |
|---|---|---|---|---|
| core | portable, required | modeling | T (types and values), C (containment), R (references), Q (equality and copies) | all four |
| views | portable | modeling | V (read-only views, immutable types) | all four |
| events | portable | modeling | E (change listeners, hierarchy delivery, reentrant edits) | all four |
| history | portable | modeling | H (recording, undo, redo, causal recording order) | all four |
| reflection | portable | modeling | F (property order, annotations, construction, delegated methods) | all four |
| equality-modes | portable | modeling | N1, N2 (the language's own equality follows `@VMFEquals` and `@VMFModel(equality = ...)`) | Java, C#, Python |
| identity-equality | portable | modeling | N1, N3 (the language compares objects by identity only) | TypeScript |
| validation | portable | modeling | L (declared multiplicities and value constraints) | all four |
| collections | portable | modeling | K (sets, ordered sets, bounded lists, maps, keyed containment, their literal defaults) | all four |
| externals | portable | modeling | X (enum types, UUIDs, untyped `Object` values, host value types with codecs) | all four |
| behavior | portable | modeling | B (delegated methods and construction hooks, `@DelegateTo`) | all four |
| traversal | portable | modeling | G (depth-first graph traversal, enter/exit visitors, writable cursors) | all four |
| json | portable | serialization | J (reference-aware and plain JSON snapshot documents shared by every target) | all four |
| sync | extended, preview | modeling | S (local model synchronization) | all four |
| incremental-queries | extended, preview | modeling | W (live filters and property warnings) | all four |
| typed-properties | extended, preview | modeling | A (typed property descriptors) | all four |
| edits | extended, preview | modeling | U (synchronous edit completion) | all four |
| reference-usages | extended, preview | modeling | I (incoming references within a root) | all four |
| xml | extended | serialization | M (XML snapshot documents) | Java, C# |
| yaml | extended | serialization | Y (YAML snapshot documents) | Java, C# |
| protobuf | extended, v1 | serialization | P (binary snapshots and schema evolution) | all four |
| journal · [portable profile](#portable-journal-profile) | extended, preview | serialization | JP1–JP6 (JSON and typed Protobuf edits) | all four |
| journal · [extended profile](#extended-journal-profile) | extended, preview | serialization | JP1–JP6 plus D1–D12 (additional values, operations, XML and YAML) | Java, C# |

"All four" means Java, C#, TypeScript and Python. Scenarios for unclaimed
modules are reported as skipped. For interoperability, choose a profile that
both peers implement. A consumer of generated Protobuf messages, such as a
C++ or Rust program, can read data without claiming VMF modeling or replay.

## Language mappings

Each mapping describes how to reach the same model behavior using native APIs.
Names, exception classes, collection interfaces and tooling can differ.
For instance, a .NET list can notify a UI through `INotifyCollectionChanged`
while still satisfying the same containment and event rules as a Java list.

| Target | Examples of native integration | Additional verification |
|---|---|---|
| [Java](../../docs/targets/java.md) | JavaBeans, VCollections, Jackson, build plugins | [GraalVM Native Image](../aot/README.md) |
| [C#](../../docs/targets/csharp.md) | Properties, [collection notifications](../../docs/targets/csharp.md#native-collection-binding), MSBuild | [.NET NativeAOT and trimming](../aot/README.md) |
| [TypeScript](../../docs/targets/typescript.md) | `bigint`, identity equality and `contentEquals()` | [Compiled package consumer](../journal/journal-worker.mjs) |
| [Python](../../docs/targets/python.md) | `snake_case`, type hints and native equality | [Installed wheel consumer](../journal/journal_worker.py) |

The Java build can generate [Draft-07 model schemas](../../docs/model-validation.md#share-a-model-schema-with-editors)
for all four targets. Each schema describes a JSON profile and model revision.
C# also offers a schema generator. Consumers can use the schema file directly.

## Core

### T: Types and values

- **T1** Each model interface becomes a type of the target. An instance is an instance of all its declared
  model supertypes, including several supertypes and `@InterfaceOnly` ones. `@InterfaceOnly` types cannot be
  instantiated. A property declared on a supertype behaves the same on every subtype.
- **T2** A new object has default values: `false`, `0`, `0.0` for primitives; `null` for strings, boxed
  scalars and single-valued model properties; an empty, never `null`, list for list properties.
  `@DefaultValue` replaces the default and can be overwritten like any value.
- **T3** An object can be created with initial values (a builder or its equivalent). The result is the same as
  creating the object and then setting those values; contained children given this way are moved as in C2.
- **T4** A single-valued property returns the value last set, including `null` where the type allows it.
  `int` is 32-bit, `long` 64-bit (all 64 bits are kept), `double` IEEE-754 binary64, strings are Unicode text.
- **T5** Lists keep insertion order. Scalar lists and plain reference lists may hold the same value several
  times. Index-based insert, replace and remove work as usual.
- **T6** `byte` is 8-bit and `short` 16-bit, both signed; `float` is IEEE-754 binary32; `char` is one UTF-16 code
  unit. Their defaults are `0`, `0`, `0.0` and U+0000. A language without these types maps them to a wider
  type that holds every value of the narrower one (the language mapping says which); values written to a
  document stay within the narrower type's range. Documents write `byte`, `short` and `float` as JSON
  numbers and a `char` as a string of one code unit.
- **T7** A subtype can declare an inherited property again. With the same type it stays one property: stored
  once, listed once (F1), and a `@DefaultValue` on the redeclaration is the default of the subtype's new
  objects. A getter-only property of an `@InterfaceOnly` supertype can be declared again with a narrower model
  type, or by each implementing type as its end of a containment (`@Contains` or `@Container`); the property
  then behaves as the implementing type declares it.
- **T8** A subtype binds the type parameters of a generic supertype to its type arguments. A property declared
  with a type parameter behaves as a property of the argument type: a `Long` keeps all 64 bits, a `Double` is
  binary64, strings and immutable values stay values, and a model type makes the property hold objects of
  that type. Documents write the property as one of the argument type.

### C: Containment

`@Contains` declares a containment property; `@Container` on the other type declares the property that points
back to the container (its opposite).

- **C1** Setting or adding an object into a containment property makes the owner its container. The declared
  container property of the child returns the owner.
- **C2** An object has at most one container. Placing it into any containment property (of another owner, or
  another property of the same owner, single-valued or list) first removes it from its previous place; the
  previous place no longer holds it and the previous container property returns `null`.
- **C3** Removing a contained object (setting the property to `null`, removing it from the list, clearing the
  list, or replacing it with another object) clears its container property.
- **C4** Setting a child's container property to an owner is the same as adding the child to the matching
  containment property (lists append); setting it to `null` removes the child.
- **C5** An edit that would make an object contain itself, directly or through its descendants, is rejected
  and leaves the model unchanged.

### R: References

`@Refers(opposite = ...)` declares a pair of properties that always point at each other.

- **R1** Setting or adding a reference updates its opposite on the referenced object, for one-to-one,
  one-to-many and many-to-many pairs, from either side.
- **R2** Repointing a single-valued reference removes the old target's opposite. In a one-to-one pair, the new
  target's previous partner loses its reference.
- **R3** Removing a reference (set to `null`, remove from list, clear) removes its opposite.
- **R4** A reference without an opposite never changes the referenced object. References never change
  containment.

### Q: Equality and copies

- **Q1** Content equality compares the type, the scalar values and the contained children, recursively and
  in list order. Plain references and the container are not compared. Content-equal objects have the same
  content hash code. Content equality is reflexive, symmetric and transitive.
- **Q2** Objects of different types are not content-equal, even if all shared properties are equal.
- **Q3** A deep copy creates new objects for the root and everything reachable from it through containment
  and references, but not through container properties: the copy of the root has no container. References
  between copied objects point to the copies. The copy is content-equal to the original and independent of it.
- **Q4** Equal objects stay distinct: containment, moves, removals and replacements act on the identical
  object, never on another object that is merely equal to it.

## Views (optional)

- **V1** A read-only view of an object shows its current state, including later changes, and its contained
  objects are shown as read-only views too.
- **V2** A read-only view offers no way to change the model: every edit through it is rejected (or does not
  exist in the API) and leaves the model unchanged.
- **V3** `@Immutable` types are created with all their values and cannot be changed afterwards, including
  their lists. A `@GetterOnly` property inherited by a mutable type is writable there.

## Events (optional)

- **E1** A listener on an object receives an event for each property of that object that an edit changes.
  An event names the object, the property and either the old and new value or, for lists, the added,
  removed or replaced elements with their indices. Events are delivered after the change is visible.
- **E2** Setting a property to the value it already has (the identical object for model values) produces no
  event.
- **E3** Containment and opposite updates are reported on both sides: the owner's property and the child's
  container property (or the opposite reference) each produce events for their own objects' listeners.
- **E4** A recursive listener on an object also receives the events of all objects contained in it at the
  time of the event; an object that leaves the subtree is no longer observed afterwards.
- **E5** A removed listener receives no further events.
- **E6** A bulk list edit may be reported as one event or several. One property change of an edit may be
  reported as a chain (`a -> null`, `null -> b`). Runners merge both forms before comparing.
- **E7** The listeners of one object are called in the order in which they were added, whether they observe
  the object alone or also the objects it contains.
- **E8** A change reaches the listeners of the changed object first, then the recursive listeners of its
  container, then those of the container's container: nearest first. The order in which listeners of
  different objects were added does not matter.
- **E9** A listener may edit the model. The edit takes effect at once, and its changes are delivered before the
  current change reaches the remaining listeners. A listener called later may therefore receive a change whose
  new value is no longer current.

Targets that offer exact-name subscriptions select the logical model property,
including on descendants for recursive subscriptions. A target can skip creating
an event for a nonmatching edit when no consumer needs it. Predicate listeners
still evaluate the general stream. Selection preserves listener order, native
callbacks, containment tracking, history and edit batches. A nested edit uses
the current subscriptions. The Java and C# [observer scenarios](../../test-suite/PERFORMANCE.md#observer-and-verified-frame-diagnostics)
exercise these rules independently of the timing checks.

## History (optional)

- **H1** While a recording on an object is active, each edit of that object or of an object it contains is
  recorded once, including its containment and opposite side effects. An edit made through the child's
  container property is recorded by the owner's recording. If both sides of an opposite pair are recorded,
  only the side the edit was made on records it.
- **H2** Undoing all recorded changes, in reverse order, restores the state before them: values,
  containment (including the previous owner and list position of a moved object) and opposites.
- **H3** Redoing them in recorded order restores the state after them.
- **H4** An edit made by a listener is recorded after the edit whose delivery triggered it. Undoing all recorded
  changes in reverse order therefore restores the state before them also when listeners edited the model.
- **H5** Checked native undo and redo validate the step before writing. Evaluate the affected values,
  positions, keys, enforced collection bounds and ownership in replay order, including repeated changes to
  one property. When inserting into a list without replacing an element, the projected length must match
  the length before the original addition (redo) or after the original removal (undo). Include the
  effects of earlier changes in the step. Attach a child only when the projected owner permits it
  and C2 and C5 hold. Earlier detachments in the same step count. Reject a stale step without writes
  or delivery. Java's general
  `Change.apply(target)` remains a separate operation. A synchronous observer can invalidate a later
  change after the initial check.
- **H6** [Live history](../../docs/undo-history.md) is opt-in on each mutable root. A nonempty outer U1
  edit groups its writable native changes into one step, including synchronous listener edits in H4 order.
  A standalone mutation and its synchronous effects form one step. Empty edits and fully rolled-back
  atomic edits preserve both stacks. Applied changes from a failed scope remain eligible for undo.
  A new step clears redo. Clear releases the steps. Closing releases both stacks and ends observation.
  Undo and redo on a closed history return empty. A second open on the same root is rejected until close.
  A configured positive step limit evicts the oldest entry first.
- **H7** A managed move reports applied, empty or stale. Empty and stale leave both stacks unchanged.
  A successful move preserves identity and runs in one U1 edit with its cursor updated before completion.
  A replay flag marks the immediate modeled events, including inverses. Listener writes are fresh events.
  The moving history suppresses capture until the move finishes. Other histories and manual recordings
  observe the edits independently. A later detachment in the same step must preserve the earlier changes
  to the child in the ancestor's recording, even when delivery is deferred.
  Reentrant moves during the action or live delivery are invalid.
  Interrupted replay propagates an error and clears the affected stacks if writes may be partial.
  Failures after all writes and the cursor move leave the cursor in place.

> **Comparison with EMF:** Like EMF's `eNotify`, VMF delivers notifications synchronously after the state change is
> visible (`E1`), calls listeners of one object in registration order (`E7`), and executes reentrant listener edits
> immediately (`E9`). Unlike EMF's `EContentAdapter` and `ChangeRecorder` — where delivery order between local and
> ancestor observers depends on adapter attachment order and a reentrant edit can be recorded before its triggering
> change — VMF guarantees nearest-ancestor delivery (`E8`) and causal recording order (`H4`) across every target so
> undo/redo stays consistent.

## Reflection (optional)

- **F1** Properties are listed in this order: if a type gives each of its own properties a `@PropertyOrder`
  index, the properties it inherits come first, in the order of the supertypes that declare them, then its own
  by index; otherwise all its properties, inherited ones included, are sorted alphabetically.
- **F2** `@Annotation` key/value pairs of types and properties are available in declaration order;
  repeated keys are allowed. Keys starting with `vmf:` are reserved for VMF (excluded by user-annotation checks
  and covered by F3).
- **F3** Built-in VMF declarations are projected into reserved `vmf:*` reflection annotations uniformly across
  targets: type keys (`vmf:type:immutable`, `vmf:type:interface-only`, `vmf:type:id-property`,
  `vmf:type:equality`, `vmf:type:doc`, `vmf:type:delegate`, `vmf:wire:type`, `vmf:wire:type:<format>`) and property
  keys (`vmf:property:id`, `vmf:wire:name`, `vmf:wire:name:<format>`, `vmf:property:containment-info`,
  `vmf:property:reference-opposite`,
  `vmf:property:reference-default`, `vmf:property:default`, `vmf:property:getter-only`,
  `vmf:property:ignore-equals`, `vmf:property:ignore-to-string`, `vmf:property:doc`, `vmf:property:sync-with`,
  `vmf:property:order`, `vmf:collection:key`, `vmf:constraint:required`, `vmf:constraint:multiplicity`,
  `vmf:constraint:range`, `vmf:constraint:length`, `vmf:constraint:pattern`, plus legacy `vmf:jackson:rename`).
  For a package with a wire lock, `vmf:wire:tag` records each concrete type ID and each
  serialized property's effective field number in that type. `vmf:wire:protobuf` records
  the type's direct or variant encoding and synthetic ID support, or the property's
  wire signature, clear support and enum table. See [Protobuf](#protobuf-extended-v1).
  Other synthesized keys apart from
  `vmf:property:containment-info` and `vmf:property:reference-opposite` are emitted only when the corresponding
  declaration applies. See [Stable IDs and reflection](../../docs/stable-ids-and-reflection.md).
- **F4** A reflected concrete type can create a fresh default instance. The type obtained from an object or
  read-only view creates an independent object of the same concrete model type, without copying the source's
  current values or view. Immutable results remain immutable. Inspecting the declaration does not run a
  construction hook. Each new object uses the normal construction path (T2, B3). An interface-only
  declaration rejects both direct creation and a request for a builder.
- **F5** A fresh reflected builder accepts initial values by exact logical property name. It applies the
  generated type's normal initialization rules (T3), including defaults for omitted inputs, explicit null
  where allowed, collection semantics and opposites. Unknown names, including serialization aliases that
  are not logical names, are rejected. Targets may use a native initializer for the build step.
  See [creating models through reflection](../../docs/reflective-construction.md).
- **F6** A target supporting reflection and behavior exposes the effective delegated instance methods
  by logical name. Signatures retain the return type, ordered argument types and whether the last
  parameter takes variable arguments. Include inherited operations and distinct overloads. Exclude
  construction hooks, accessors, compiler bridges and runtime helpers. An ambiguous name alone
  cannot select an overload. A read-only view exposes the same declarations as its source.
- **F7** Invoking a selected operation follows the generated method's dispatch, including inherited
  bindings and the current per-object replacement (B1, B4, B5). A method call needs a compatible
  model instance. Reject read-only views of mutable objects and incorrect argument counts before
  calling a behavior. An ordinary array occupies one argument. Only a variadic tail can take extra
  arguments. See [calling delegated methods](../../docs/reflective-methods.md).

## Equality modes (optional)

- **N1** Every model type has an equality mode: `INSTANCE` is identity; `CONTAINMENT_AND_EXTERNAL` is content
  equality (Q1); `ALL` is content equality that also takes references into account. `@VMFModel(equality = ...)`
  sets the mode for the whole model; `@VMFEquals` overrides it per type. Without either, the mode is `INSTANCE`.
- **N2** In a language that lets a type define its own equality, that equality follows the mode: Java
  `equals`/`hashCode`, C# `Equals`/`GetHashCode`.
- **N3** In a language that compares objects by identity only, the language's equality stays identity in every
  mode, and content equality (Q1) remains available as an operation. The target's language mapping says so.

A target claims `equality-modes` (N1, N2) or `identity-equality` (N1, N3), whichever its language allows.
Java, C#, and Python claim `equality-modes`. TypeScript claims `identity-equality`: JavaScript has no equality that a
class can define; `===`, `Map` and `Set` compare objects by identity.

## JSON (optional)

A snapshot document is the JSON form of a model and its containment tree. Documents written by one target
are read by every other target.

- **J1** Each model object is a JSON object; its properties are fields named by their JSON wire name (from
  `@WireName(value = "...", format = "json")`, default `@WireName("...")`, legacy `vmf:jackson:rename`, or the
  model property name). Primitive values and lists are always written, an empty list
  as `[]`; an absent single value (`null`) is omitted, unless the property declares a non-null default: then
  `null` is written, so that readers keep `null` instead of restoring the default. Integers are exact,
  including all 64 bits of `long`; doubles are JSON numbers, and readers accept `2` as well as `2.0`. Field
  order carries no meaning.
- **J2** Contained objects are nested where they are contained. A reference to a mutable target uses its
  string id (J7). Reference lists keep their order and repeats. A single ordinary use of an immutable value
  is an inline object. A shared immutable instance or a member of an identity reference set has one inline
  definition with a document-local `@vmf-id`. Other occurrences use the id string, including forward references.
  Distinct instances remain distinct even when equal. Writers allocate synthetic ids for mutable targets in
  containment order first, then for immutable targets. Plain JSON always writes immutable values inline.
- **J3** An object whose declared type has subtypes carries `@vmf-type`: the type's JSON wire alias
  (`@WireName(value = "...", format = "json")`, default `@WireName("...")`, or legacy `vmf:wire:type`) or its
  qualified name.
- **J4** Readers restore an equal model with the same references from any document that follows J1 to J3,
  and reject unknown type names, unresolved ids and duplicate ids.
- **J5** A plain document is the same without `@vmf-id` and `@vmf-type`. A model with a non-empty reference to
  a mutable object cannot be written as a plain document: by default the writer rejects it. Every target offers
  an explicit option to leave such references out instead; the document then holds the containment tree only.
- **J6** Writers reject a reference to a mutable object outside the written containment tree.
- **J7** A mutable model type may declare (or inherit) at most one `@Id` property of type `String` or
  `java.util.UUID`. In reference-aware documents, a mutable object with a declared `@Id` property uses that
  property's value directly as its reference target id (canonical lower-case form for `UUID`) and omits
  synthetic `@vmf-id`. Types without `@Id` in the same document fall back to synthetic `@vmf-id` numbering
  (`"1"`, `"2"`, …), skipping any values already occupied by declared `@Id` values in the document. Empty
  `""` `@Id` values, duplicate non-null `@Id` values across the document (or collisions with `@vmf-id`), and
  a `null` `@Id` on a referenced target are rejected; an unreferenced `null` `@Id` is allowed. Readers accept
  a redundant matching `@vmf-id` alongside a declared `@Id` and reject a conflicting one. Immutable instances
  use the document-local rules in J2. See [Stable IDs and reflection](../../docs/stable-ids-and-reflection.md).

## Validation (optional)

Validation checks a model against its declared multiplicities (`@Multiplicity`) and value constraints (`@Range`,
`@Length`, `@Pattern`) and reports each violation as an issue. It does not change the model; a model may be
invalid while it is being built.

- **L1** Validating an object checks the object and every object contained in it, directly or indirectly, each
  once. References and container properties are not followed: an object that is only referenced is not checked,
  and neither is the container of the validated object.
- **L2** A property whose number of values is below its lower bound or above its upper bound is reported as
  `vmf.multiplicity`. A single-valued property has no value when it is `null` and one value otherwise; a list
  has as many values as elements.
- **L3** `@Range` on a byte, short, int, long, float or double property, primitive or boxed, is reported as
  `vmf.range` when the value is below `min`, above `max` or equal to a bound declared exclusive. The bounds are
  decimal numbers and comparisons are exact: an integer is compared with all its digits, the 64 bits of a `long`
  included; a float or double is compared by its shortest decimal representation (the digits a JSON writer
  writes), so the double `0.1` is equal to the bound `0.1`. A float property is compared at float precision.
  NaN and infinities are outside every range.
- **L4** `@Length` on a string is reported as `vmf.length` when its number of Unicode code points, not UTF-16 code
  units, is below `min` or above `max` (`max = -1`: no maximum).
- **L5** `@Pattern` on a string is reported as `vmf.pattern` when the regular expression matches no part of the
  value. The search is not anchored: `\d` accepts every value that contains a digit. `^` and `$` anchor it, and `$`
  matches only at the very end of the value, not before a final line break. A portable pattern means the same in
  every target: printable ASCII; literal characters and escaped metacharacters; `\d` and `\w` (ASCII digits and
  word characters); `\n`, `\r`, `\t` and `\f`; classes without negation, nesting or intersection; groups `(...)`
  and `(?:...)`; alternation; the quantifiers `*`, `+`, `?`, `{n}`, `{n,}` and `{n,m}`, also lazy. The generator
  rejects other patterns unless they are declared `portable = false`. Java checks such a pattern as written; the
  other targets need an explicit counterpart in their own dialect (see the language mappings) and reject the
  model without one.
- **L6** `null` satisfies every range, length and pattern; only a lower bound (L2) requires a value.
- **L7** An issue has the code `vmf.multiplicity`, `vmf.range`, `vmf.length` or `vmf.pattern` and a path: a JSON
  pointer (RFC 6901) of model property names and list indices from the validated object to the property, such as
  `/segments/0/code`. Paths use model property names, not wire names.
- **L8** Issues are listed depth first: the validated object's issues, then those of each contained object and its
  contents, contained objects in property order and, within a list, in list order. The issues of one object follow
  its properties in reflection order (F1); for one property, `vmf.multiplicity` comes first, then `vmf.range`,
  `vmf.length` and `vmf.pattern`.

## Collections (optional)

Besides ordinary lists (T5), a model declares sets (`Set<T>`), ordered sets (`@Multiplicity(kind = ORDERED_SET)` on a
list), bounded lists (`@Multiplicity(upper = n)` on a list of scalars), maps (`VMap<K, V>` of scalar keys and values)
and keyed containment (`@Contains @Keyed(by = "key")`), and literal defaults of these collections (K12). With the
events, history, views and json modules, the K rules below extend those modules to these collections.

- **K1** A set of scalar values holds each value at most once and never `null`. Adding a value it holds leaves it
  unchanged and produces no event; adding `null` is rejected. Removing a value it does not hold changes nothing. The
  iteration order of a set is not specified.
- **K2** An ordered set keeps the order of a list and holds each element at most once; an ordered set of scalars holds
  no `null`. Appending an element it holds leaves it unchanged; inserting an element it holds, or replacing an element
  with one it holds at another index, is rejected.
- **K3** Sets and ordered sets of model objects compare their elements by identity: content-equal but distinct
  objects are distinct elements. With an opposite, both ends stay consistent as in R1 to R3.
- **K4** A map has non-null keys; a value may be `null`, and a key with a `null` value is present. Entries keep the
  order in which their keys were first put: putting a value for a new key appends an entry, putting a value for a
  present key replaces the value and keeps the entry's position. Removing a key removes its entry; removing an absent
  key changes nothing. A `null` key is rejected.
- **K5** Sets, ordered sets, maps and bounded lists of scalars are bounded by `@Multiplicity(upper = n)`: an edit that
  would make them hold more than n elements or entries is rejected and leaves them unchanged, also an edit that adds
  several at once. Adding a value a set holds and replacing the value of a present key do not count. These
  collections hold no `null` elements (map values excepted). An ordinary list (a list of scalars that is neither an
  ordered set nor bounded) accepts `null` elements of boxed types. Lower bounds, and the bounds of collections of model
  objects (containment and references), are left to validation: edits beyond them succeed.
- **K6** In a keyed containment, every entry has a key (its property named by `@Keyed`) that is not `null` and that
  no other entry of the same property has; scalar keys compare by value, model objects by identity. An edit that
  would add, insert or replace in an entry without a key or with a key another entry has is rejected and leaves the
  model unchanged; an entry moving in from elsewhere stays where it was. The owner finds an entry by its key
  (`find<Property>By<Key>`), which returns the entry or none. While an entry is attached, setting its key to `null`
  or to the key of another entry is rejected; other key changes are allowed and the lookup follows them. An entry
  that left the collection can change its key freely. These rules apply to containment lists and sets.
  Floating-point containment keys distinguish positive and negative zero and treat all NaNs as equal.
- **K7** Content equality (Q1) compares sets as sets and maps as sets of entries: iteration order does not matter,
  but a key with a `null` value differs from an absent key. Ordered sets and keyed lists compare in order. A deep
  copy (Q3) has the same set members and the same map entries in the same order.
- **K8** A read-only view (V1, V2) shows sets, maps and keyed lists as read-only, live collections; its key lookup
  returns read-only views. An `@Immutable` type receives its sets, ordered sets and maps at creation, checked like
  those of a mutable type (a set keeps one of repeated values), and they cannot change afterwards (V3).
- **K9** An edit of a set is reported with the added or removed values, without indices. An edit of a map is reported
  per key: a new key as an added entry, a removed key as a removed entry, a new value for a present key as a replaced
  entry, each with its key and its (new) value. Clearing reports all removed values or entries. As in E6, a bulk edit
  may be reported as one event or several.
- **K10** Edits of sets and maps are recorded and undone like other edits (H1 to H3). Undoing the removal of a map
  key restores its entry; the entry's position in the iteration order is not specified.
- **K11** A document (J1) writes a set as a JSON array of its values, in any order, and an ordered set like a list. A
  map with `String` keys is a JSON object with one field per entry, in iteration order; a map with other keys is an
  array of `{"key": k, "value": v}` objects in iteration order. A `null` value is written as `null`; empty sets and
  maps are written as `[]` and `{}` (or `[]` for keys that are not strings). Readers keep the entry order of the
  document and reject `null` and repeated keys in the array form and `null` and repeated set members. Keyed lists are
  written like containment lists; readers reject entries without a key or with a repeated key, also when the key is a
  reference that they resolve after the entry.
- **K12** A collection declares a literal default with `@DefaultValue`: `java.util.List.of(...)` for an ordered set or
  a bounded list, `java.util.Set.of(v)` with at most one value for a set, `java.util.Map.of(k, v)` with at most one
  entry for a map, and `java.util.List.of(T.newInstance())` (or a builder that sets one `String` property of `T`) for
  a set of model objects without opposite. A new object, mutable or immutable, starts with the default in a
  collection of its own; a set of model objects gets a new `T` for each owner. A construction hook (B3) runs before
  the default is applied, and creation with initial values for the collection replaces it. A document (J1, K11)
  writes the collection also when it is empty; readers keep the default when the field is absent and replace it
  with the field's values otherwise, so `[]` clears it. A deep copy (Q3) holds the original's values, not the
  default.

## Externals (optional)

A property can have an external type: a type of the host language, declared in the model by an
`@ExternalType` stub. Each target maps the stub to a type of its language and says how in its language
mapping; the scenarios cover the kinds of external types that all targets map.

- **X1** A Java enum is an external type whose values are its constant names. Documents write a value as its
  name, a JSON string; readers reject any other string.
- **X2** A `@DefaultValue` that names an enum constant (`Level.MEDIUM`) is the default of a new object like a
  literal (T2).
- **X3** `java.util.UUID` values are UUIDs. Documents write the canonical form, 8-4-4-4-12 hexadecimal digits in
  lower case; readers accept either case. A UUID given in either case is the same value.
- **X4** An untyped `Object` property holds a JSON value: `null`, a string, a boolean, a number, a list of JSON
  values or a map from strings to JSON values, without cycles. Documents write the value as that JSON value, and
  readers restore an equal value. Content equality (Q1) compares untyped values as JSON values: lists in order,
  maps regardless of key order, strings, booleans and numbers by value.
- **X5** A host value type with a codec (Java: the class as Jackson writes it; C#: `ExternalSnapshotCodecs`;
  TypeScript: `ModelBindings.externals`) appears in documents as the JSON that its codec writes, also in lists;
  readers restore an equal value through the codec.
- **X6** Content equality compares external values with the host type's equality: Java `equals`, C# `Equals`,
  TypeScript the codec's `equals` (or `===` without one). Objects that hold equal but distinct external values
  are content-equal.

## Behavior (optional)

`@DelegateTo` binds a method of a model type to host code: a delegation class in Java, a partial
`CreateDefaultBehavior` in C#, a factory in TypeScript's `ModelBindings.behaviors`. On a type it also binds the
construction hook `on<Type>Instantiated`.

- **B1** Calling a delegated method passes the object it is called on and the arguments to the behavior, and
  returns the behavior's result: scalars, model objects, `null`, variable arguments and `void`.
- **B2** Each object has its own default behavior, so the state that a behavior keeps belongs to one object.
- **B3** The construction hook runs exactly once for each new object, including deep copies and objects read
  from documents, before the declared defaults are applied: it sees the zero values, and the defaults replace
  what it set on properties that declare one. An object runs one hook: the one its type binds, or, when its type
  binds none, the one of the first supertype that binds one (depth first, in the order in which the type extends
  its supertypes).
- **B4** Except for B6, replacing the behavior of one object (Java `vmf().behavior().set`, C# `ReplaceBehavior`, TypeScript
  `replaceBehavior`, Python `replace_behavior`) routes that object's delegated calls to the replacement, with the object as caller; other
  objects keep theirs. Deep copies and objects read from documents start with the default behavior. A
  replacement never receives the construction hook.
- **B5** A subtype that does not bind a delegated method again uses the binding of the type that declares it;
  a subtype that binds the method again uses its own binding.
- **B6** `@DelegateTo(className = "example.Approval", query = true)` declares a synchronous, side-effect-free
  instance method returning a value. Include initialization and binding in that promise. Direct
  and reflective calls read the current tentative or committed model. Reject generated model
  writes during the call, including initialization. Host effects are outside VMF rollback.
  A type with any effective query rejects per-instance replacement. During an atomic edit
  reject behavior changes before installing them. B4 still governs copies and loading.
  Apply B5 independently to every possible concrete type in the containment tree, including
  interface-only declarations. U6 requires all effective methods to opt in and no construction
  hooks. Preserve every other eligibility check. Reject unsupported roots before the body runs.

## Traversal (optional)

Graph traversal walks a model graph depth first (analogous to EMF's `eAllContents()`, extended with reference-aware
strategies, enter/exit visitors, and writable cursors: Java `VIterator`/`content().stream()`, C#
`ModelSnapshot.Reflection.Traverse`/`Visit`/`OpenContainmentCursor`/`OpenGraphCursor`, TypeScript
`ModelSnapshot.traverse`/`visit`/`openContainmentCursor`/`openGraphCursor`).

- **G1** Traversing an object visits the root and reachable model objects depth first, following properties in
  reflection order (F1) and ordered collections in index order, skipping `null` slots and ignoring container
  (`@Container`) properties:
  - `CONTAINMENT_TREE` follows containment properties (`@Contains`) only;
  - `UNIQUE_NODE` follows containment and reference properties and yields each mutable object identity at most once
    (cycles terminate);
  - `UNIQUE_PROPERTY` follows containment and reference properties, yields every reached edge occurrence (including
    aliases and back-edges), and expands each mutable object's properties at most once (cycles terminate).
  `@Immutable` values have no mutable identity and are visited at every occurrence under all three strategies.
- **G2** Traversing a read-only view (V1) follows the same order and strategies as the mutable object and yields
  read-only views for mutable objects (and immutable values as themselves).
- **G3** Depth-first visitor callbacks (`onEnter` / `onExit`) are paired in LIFO order: `onEnter` runs when an object
  is expanded (before its descendants) and `onExit` runs once all its descendants finish. Each mutable identity is
  entered and exited once; immutable values receive a pair for each occurrence.
- **G4** A writable cursor can replace the slot that yielded the last returned non-root object (Java `set`, C#
  `ReplaceCurrent`, TypeScript `replaceCurrent`) on singular containment, ordered containment lists, singular
  references, ordered reference lists, and ordered reference sets. Replacement obeys the model's containment, opposite,
  cycle, uniqueness, and type rules (rejected edits leave the model unchanged). On a `CONTAINMENT_TREE` cursor,
  replacing a non-leaf skips both the detached child's remaining descendants and the replacement's descendants. On a
  graph cursor (`UNIQUE_NODE` or `UNIQUE_PROPERTY`), replacing an edge keeps the original node's scheduled descendants
  and skips the replacement's descendants.
- **G5** When positioned on an ordered list edge (containment list, reference list, or ordered reference set), a
  writable cursor reports insertion support (Java `isAddSupported`, C# `CanInsertAfter`, TypeScript `canInsertAfter`)
  and inserts a compatible element immediately after the current element (`add`, `InsertAfterCurrent`,
  `insertAfterCurrent`). Subsequent cursor steps skip the newly inserted element. Inserting a child already owned by
  the same containment list is rejected, and inserting at the root or on a singular property is rejected.
- **G6** A read-only view or `@Immutable` object cannot be modified through a cursor: opening a writable cursor on it
  or calling an edit operation on it is rejected and leaves the model unchanged. Editing at the root, or editing after
  an unrelated external modification alters the selected slot (including singular containment replace-and-restore ABA),
  restructures its list, or changes an active ancestor containment edge, is rejected and leaves the model unchanged.

## Extended modules

See [Modules](#modules) for the claimants of each extension. To add a target,
run the checks for the capability it claims, including exchanges with existing
readers and writers. The Java and C# paired tests use the same model declarations.
Most run under `:vmf:verifyCSharpConformance` and exchange documents through
`conformance/build/interchange`. The Java tests under `targets/java/jackson/`
and `test-suite/` run in the Java build (`build-and-test-all`).

## Model synchronization (extended, preview)

The entire Sync API is in preview on every target. Package versions track the
runtime for installation. Mappings, session APIs and saved session formats may
change between releases. Test them with matching generated models before upgrading.

The optional `sync` module brings two local, independently generated graphs into agreement.
See the [workflow and diagram example](../../examples/sync/README.md).
The portable rules describe outcomes. Each target supplies typed descriptors, factories,
conversions, connection adapters and a native way to dispose a session.

- **S1** Pair items in two containment lists by exact string keys, preserving case and whitespace.
  Reject null, empty and Unicode White_Space-only keys before applying changes. Equal keys across
  editors represent one correspondence. A duplicate-key diagnostic identifies the colliding
  objects on the side where the key occurs twice. Reuse an
  existing matched object, including one loaded from a new document. Preserve unmapped fields
  and ignore list order. Changing a key changes membership.
- **S2** Transform into an empty destination or reconcile in a specified direction. Establish
  all item identities before connecting them. Preserve cycles and shared targets. A link rule
  relates zero or one outgoing connection per source. Reject dangling endpoints and report
  competing connections with their actual objects. Require an explicit policy for propagating
  deletion of unmatched items and existing links.
- **S3** Check without writing. Report differences with a stable code, rule, key where available,
  model objects and affected properties or connections. Checking and repeating reconciliation
  on consistent graphs produce no model events.
- **S4** Start a session on consistent graphs. Choose one-way or two-way propagation independently
  of the initial reconciliation direction. A single writer flushes explicitly. In two-way mode
  compare each side to the last successful agreement. Accept matching results, combine independent
  edits and reject competing edits, including a deletion that conflicts with a new link. A field
  without an inverse cannot propagate a reverse edit. An explicit inverse must round-trip.
- **S5** Validate the combined plan before writing. A detected conflict causes zero propagation
  and preserves both the user edits and the previous agreement for retry. A failure during
  application can leave applied writes. Propagate the error, end the session and support repair
  by fresh comparison and reconciliation.
- **S6** When only one mapped title changes, examine that correspondence and write the matching
  caption once. The next flush produces no echo. Structural edits may trigger a full comparison.
  Closing a session disconnects both subscriptions, releases the graphs and stops propagation.

| Rules | Shared input | Java | C# |
|---|---|---|---|
| S1–S5 | [Editor operations and outcomes](../sync/scenarios.json) | [SyncScenarios.java](../sync/SyncScenarios.java) | [SyncScenarios.cs](../sync/SyncScenarios.cs) |
| S1, S4–S6 | Independent JSON reloads, undo, failures and 1, 64, 4,096 pairs | [SyncCost.java](../sync/SyncCost.java) | [SyncCost.cs](../sync/SyncCost.cs) |

[TypeScript](../sync/sync-scenarios.mjs) and [Python](../sync/sync_scenarios.py) also run S1–S6.
Run `./gradlew :vmf:verifySync` for all four targets.

## Journal sessions (preview)

The optional sync packages exchange V1 journals against a shared history.
Each replica has one writer. The application chooses the authoritative
checkpoint source, transport and durable storage. Local mapping rules S1–S6
remain independent of remote journal exchange.

- **Bootstrap.** Pin the model ID, version, history ID and root ID locally.
  Validate the received identifiers, graph and position before taking a private
  copy. Positions are integers from 0 through 9,007,199,254,740,991 inclusive.
  Each nonempty frame advances the position by one.
- **Propose.** Stage one nonempty proposal on a private graph. Exports contain
  only committed state. Keep the exact proposal available until a reply verifies
  against its staged position or the caller explicitly rejects it. A failed
  confirmation leaves the proposal pending. A pending session refuses recovery,
  another proposal and incoming edits.
- **Receive.** Check the journal header and base sequence, replay the proposal
  and record the response. A reply may contain zero frames. Run any synchronous
  persistence callback on a detached result and the exact reply before publication.
  A thrown exception or an explicit false result from a boolean-capable callback
  aborts publication. For a scalar or list edit, validate the value types on
  both sides of that operation before reporting an old-value conflict. A
  malformed replacement remains invalid even when the old value is stale.
  If a step fails, preserve the committed graph, position and previous retry.
  Repeating the latest accepted request verbatim returns its original reply
  without repeating the edit or persistence callback.
- **Recover.** Install a newer compatible checkpoint atomically and clear the old
  retry. Reject a rollback, a different history or root type, or a different
  graph at the same sequence. Compare journal IDs, concrete types, values,
  collection ordering where significant and reference targets. An identical
  checkpoint returns false and keeps the previous retry. Recovery never merges
  uncommitted local changes.
- **Durable client.** Persist one detached committed checkpoint and its exact
  pending document, or null when idle. On open, validate the checkpoint and
  replay any pending document privately. Require exactly one frame. Do not
  invoke the original edit or send anything. Opening a new client saves its
  initial record before returning. Resuming the current record from the store
  validates it without a write. Both paths use the same persistence rules for
  subsequent edits. A durable client cannot receive proposals.
- **Commit order.** Save before exposing a prepared document or publishing a
  confirmation, rejection or newer checkpoint. A synchronous store must commit
  atomically or fail without changing storage. On failure keep the previous
  session state, including the exact pending text. Serialize all transitions
  and refuse reentry from the store.
- **Unknown outcome.** Retry the original document unchanged. A later sequence
  or a stale-request error alone cannot establish whether the edit took effect.
  An explicit decision to accept a strictly newer compatible checkpoint must
  archive the old committed base and exact pending text in the same transaction
  that installs the new checkpoint. Never automatically resubmit an archived edit.

Run `:vmf:verifySync` for [Java](../sync/JournalSessions.java) and
[C#](../sync/JournalSessions.cs) and `:vmf:verifyPackedSync` for
[TypeScript](../sync/packed-journal.ts) and [Python](../sync/packed_journal.py).
All four restore the same [pending document](../sync/client-proposal.json),
accept a [two-frame journal](../sync/client-batch.json) for replay but reject it as
a single pending proposal, distinguish [malformed edits from conflicts](../sync/client-preconditions.json),
and verify retry, rejection, failed writes and archival.

Use `:vmf:verifyPortableJournals` to check [portable journals](#portable-journal-profile)
across all four runtimes independently of the session API. Transport, authentication
and persistent storage formats belong to the [example application](../../advanced/README.md).

## Incremental queries (extended, preview)

The optional `incremental-queries` module uses typed properties (A), edit completion (U)
and validation diagnostics (L). See [incremental queries](../../docs/incremental-queries.md).

- **W1** A query observes a root and its contained objects of the selected type. Initial results
  and subsequent matches preserve containment order and distinguish instances by identity.
  A filter declares one property. Expose a count and additions and removals by identity.
- **W2** Ordinary writes update results synchronously. An attachment includes initialization during
  delivery of the containment change. An explicit edit on the observed root publishes at most one
  delta on completion, including changes that survived a failed edit. Transient changes that leave
  membership and diagnostics unchanged produce no delta. Immediate events and history retain their
  original order. Undo and redo update the result like other writes.
- **W3** A warning rule with one declared dependency checks every candidate independently of
  filter membership. Its diagnostics agree with full validation for that rule, including the
  logical property path after a move. Clear obsolete findings and report changes to diagnostics
  even if membership stays the same. Use full validation for arbitrary graph rules.
- **W4** A scalar write reevaluates only the affected object's dependent predicates. Coalesce
  repeated writes in one edit. Containment changes may rebuild traversal order and paths.
  Unsubscribing stops delivery to that listener. Closing the observation stops all delivery
  and releases subscriptions, captured predicates, cached objects and findings.

| Rules | Java | C# | TypeScript | Python |
|---|---|---|---|---|
| W1–W3 | [PanelQuery.java](../query/PanelQuery.java) | [PanelQuery.cs](../query/PanelQuery.cs) | [panel-query.ts](../query/panel-query.ts) | [panel_query.py](../query/panel_query.py) |
| W4 | [QueryCost.java](../query/QueryCost.java) | [QueryCost.cs](../query/QueryCost.cs) | [cost](../query/panel-query.ts), [retention](../query/retention.mjs) | [cost and lifecycle](../query/panel_query.py) |

## Typed properties (extended, preview)

The `typed-properties` module builds on reflection, views and events.
See [typed properties](../../docs/typed-properties.md) for native spellings.

- **A1** A descriptor identifies a property by the qualified declaring model type and logical property name.
  Inheritance preserves that origin. An explicit redeclaration has its own origin. Language spelling,
  escaping, and format-specific wire names have no effect on the identity. Descriptors hold no owner
  instance. Binding to an owner returns its effective reflection metadata, preserving F1–F3.
- **A2** The effective owner, applied type arguments and value type determine valid access. Typed reads
  and writes use the generated model's operations. A setter is available only on a writable single value.
  A managed collection changes through its own operations. Projected owners, values and deltas preserve
  the view rules. The compiler or static type checker rejects invalid owner and value types and calls
  to unavailable setters.
- **A3** A subscription delivers the source and old and new values or the same added and removed entries,
  positions and keys as the corresponding live observer. E1–E9 and H1–H4 apply. Cancellation ends delivery.
  Selecting a property adds no recording, synthetic event or mutation of its own.
- **A4** A recursive subscription follows containment and selects the logical member on compatible owners.
  It includes compatible overrides and excludes unrelated types with the same spelling. The same selection
  applies to existing changes, including those in a completion batch when the target supports U1–U5.

| Rules | Java | C# |
|---|---|---|
| A1–A4 | [PropertyDescriptorConformance](../java/PropertyDescriptorConformance.java) | [PropertyDescriptorTests](../csharp/PropertyDescriptorTests.cs) |
| A1, A2, A4 | [PanelAccess.java](../descriptors/PanelAccess.java) | [PanelAccess.cs](../descriptors/PanelAccess.cs) |

[TypeScript](typescript/properties.ts) and [Python](python/properties.py) check A1–A4 on the portable models.
Their [sync scenarios](../sync/) also exercise local and recursive subscriptions, projected deltas and unsubscribe.

## Edit completion (extended, preview)

The `edits` module builds on `events` for a single writer. See [observing models](../../docs/observing-models.md)
for the native APIs.

Use the same changes object for `edit` and `atomicEdit` (Python `atomic_edit`).
The TypeScript and Python packages expose no free edit functions. Both scopes
accept synchronous actions only. If a promise or awaitable is returned, apply
the failure rules below to writes already made.

- **U1** An explicit synchronous edit on a mutable root delivers one completion batch after its action and
  synchronous effects finish, provided it produced recursive events on that root. Empty scopes and unscoped
  writes deliver no batch. Nested edits on the same root share the outer scope. Overlapping roots have
  independent scopes, each collecting changes visible to its own recursive observer.
- **U2** A batch is a read-only sequence of the root's recursive live changes (E1–E6), including repeated
  writes and observed inverse changes. Each change has the source, property and payload of the live event.
  Order is by first modeled delivery, so an edit precedes another made by its listener even when an ancestor
  saw them in the reverse order (E8–E9). References retain live identity.
- **U3** Subscriptions active at both scope entry and completion receive the same batch, in registration order.
  The recipient list is fixed before delivery. A completion callback can start a fresh edit without changing
  the batch in flight.
- **U4** A failure escaping the action leaves applied changes in place and marks a nonempty batch as failed.
  A failing completion callback leaves the batch status intact. Remaining callbacks run. The first failure
  propagates to the caller, with subsequent failures available for inspection.
- **U5** Immediate delivery (E7–E9) and native recording order (H4) remain intact. An edit scope never
  starts, clears, finishes or publishes a manual recording or journal frame. Direct replay of saved changes
  inside a scope contributes its live events like other writes. An open H6 history uses the outer
  edit boundary independently.
- **U6** An [atomic edit](../../docs/observing-models.md#edit-and-rollback) on a supported generated
  tree has the same completion and history boundary. It defers live delivery until the model is
  committed. A listener failure at this point propagates and leaves the committed changes intact.
  Nested calls on the same root join the outer atomic body. There are no nested savepoints.
  An ordinary ordered, non-unique list with no upper limit retains atomic edit support when
  it declares a lower bound (K5). Validation stays explicit (L2). An edit may clear and
  refill the list or leave a draft below its minimum.
- **U7** A failure escaping the atomic body restores fields, membership, list order, identity and
  inverse links before returning to the caller. It emits no live change or completion and leaves
  recordings, journal operations and both history stacks untouched. An unsupported root rejects
  the call before executing the body.
- **U8** Managed scalar maps restore key order, key presence and nullable values on failure.
  Scalar and reference sets restore membership. Ordered sets restore positions and containment
  sets restore ownership. Equal-looking model instances remain distinct. A successful mixed
  body contributes one history step. Existing journal formats keep their own eligibility rules.
- **U9** A reciprocal link requires the current, new and displaced endpoints to be the atomic
  root or contained under it at the time of the operation. Reject an outside endpoint before
  changing the link. A failed body restores the original pairs and collection positions.
  Successful changes initiated at either end keep the opposite consistent through undo and redo.
  A later assignment in the same step may reuse a released endpoint. A saved step that would
  take a partner away from a newer pairing is stale and must leave that pair alone.
- **U10** Apply K6 to each write in ordinary and atomic edits. Tentative lookups follow renames and moves.
  A key error escaping an atomic body restores the original keys, objects, owners and list positions under U7.
  A successful body gives history one step. Preflight projected keys in replay order and reject a stale step
  before writing if a later entry has claimed a required key.
- **U11** `maintain(property, rule)` registers one synchronous rule on a writable, atomic-eligible
  instance for a scalar value, a single owning containment or an ordinary ordered, non-unique
  list without an upper bound, including containment. Use the model name. Container inverses
  and non-owning single references are ineligible. Reject duplicate rules, unsupported sources and
  registration changes during an atomic edit or rule. Copying and loading omit registrations.
  Run the rule on each fresh local operation with its source, property and ordered change details
  before returning or publishing to observers. A single owning setter delivers one old/new
  identity pair after the links settle, even for equal contents or a split notification (E6).
  Assigning the same identity does nothing. A transfer runs the former slot's implicit removal
  rule before the destination rule. Each sees the completed ownership change. Recursive observation
  of an attached child precedes even a local callback's write to that child (E4, H4).
  Its guarded writes to the local subtree, including
  newly created metadata, participate in the originating action. An active rule cannot re-enter.
  Ordinary failure follows U4. Rule failure invalidates the outer atomic edit under U7 even when
  caught. Observer failure after commit follows U6. Preserve each visible write in events and
  journal operations. Record the source and its dependent writes as one reversible item per
  session. History and direct replay restore the recorded values once without invoking rules.

| Rules | Java | C# | TypeScript | Python |
|---|---|---|---|---|
| U1–U5 | [`EditConformance`](../java/EditConformance.java) | [`EditTests`](../csharp/EditTests.cs) | [edits.ts](typescript/edits.ts) | [edits.py](python/edits.py) |
| U6–U11 | [AtomicEdits](java/AtomicEdits.java) | [AtomicChecks](csharp/AtomicChecks.cs), [KeyedEdits](csharp/KeyedEdits.cs) | [edits.ts](typescript/edits.ts) | [edits.py](python/edits.py) |

The U4 tests move a child and fail after the move. An ordinary edit retains
the new parent. One undo restores the same instance at its original index and
delivers another change. The atomic tests restore the child silently.
The [workbook](models/eu/mihosoft/vmf/portable/validation/vmfmodel/Workbook.java) tests
check list minima, rollback after explicit validation and preservation of redo.
The shared `Roster` and `Directory` fixtures exercise U8 and U9. Java and C# also
publish a mixed membership and reference frame after an empty failed attempt and
replay it on a fresh checkpoint.
[Journal verification](../journal/verification/) also checks failed and successful edits
with a recorder and undo history open.

## Incoming references (extended, preview)

The `reference-usages` module builds on containment traversal, reflection, views and events.
See [finding incoming references](../../docs/reference-usages.md) for examples.

- **I1** A scan visits each distinct owner in the supplied containment tree once, including the root.
  It considers non-owning model references with and without opposites. It skips containment, inverse
  containers and null slots. A target may be outside the tree. Mutable and read-only aliases share
  identity. Content equality alone never matches.
- **I2** Each matching occurrence identifies the owner and property on the supplied view, with a
  zero-based slot only for lists and ordered sets. Null slots still count towards positions.
  Results preserve containment traversal order, property order and ordered positions. Membership and
  positions are fixed at lookup time. Model objects remain live. Where typed properties are
  available, a descriptor selects the same occurrences on both views using the owner and
  logical declaration rules of A4.
- **I3** For a single writer, an open index gives the same result as a fresh scan after a mutator
  returns, including undo, redo, reparenting and detach. This holds at edit completion where supported.
  No such guarantee applies during live delivery. Closing releases the subscription and cached objects,
  is idempotent and prevents new lookups. Neither operation modifies references.

| Rules | Java | C# | TypeScript | Python |
|---|---|---|---|---|
| I1–I3 | [`ReferenceUsageConformance`](../java/ReferenceUsageConformance.java) | [`ReferenceUsageTests`](../csharp/ReferenceUsageTests.cs) | [references.ts](typescript/references.ts) | [references.py](python/references.py) |

<a id="protobuf-extended-preview"></a>

## Protobuf (extended, v1)

The unit of exchange is a self-contained snapshot with a declared root type. The caller and
reader agree on that type out of band. J1–J7, K11, K12 and X1–X5 govern the reconstructed
graph. All four targets exchange bytes in the [shared scenarios](scenarios/protobuf.json).

- **P1** Commit one `vmf-wire.lock` with the declarations of each participating package.
  Tags belong to the concrete message, including flattened inherited properties. Type IDs
  belong to the package and enum numbers to their enum. Allocate from 1 through 536870911,
  excluding 19000–19999 and 2040–2047. Retire removed numbers permanently. Pin a number
  with `@WireTag`. Changing an encoding requires explicit approval or a fresh tag.
  Only `@WireName(format = "protobuf", ...)` overrides a schema identifier.
- **P2** Singular scalar fields have proto3 presence. Map booleans to bool, bytes and
  shorts to sint32, int and long to int32 and int64, char to uint32, float and double to
  their IEEE widths, strings and UUIDs to string. Boxed forms use the same encoding.
  Reject out-of-range values, invalid UTF-8 and unpaired surrogates in strings. A char
  represents one UTF-16 code unit. Preserve signed zero and write canonical quiet NaNs.
  Write UUIDs in lowercase, accepting either case.
- **P3** Write primitives including zero and false, and all non-null singles. An absent
  field keeps its VMF default. For a nullable single cleared to null or an emptied
  collection with a declared default, write its number in packed uint32
  `_vmf_cleared` (2047). Ignore unknown clear numbers. Reject a known field both
  present and cleared. Adding a default leaves its property's encoding unchanged.
- **P4** Use repeated fields for lists and sets. Pack numeric, boolean and enum values.
  Preserve sequence order, enforce scalar bounds and uniqueness, and check keyed
  entries after reference resolution. Ordinary scalar lists accept null items only
  with `@WireNullElements`, where each element is a wrapper and an absent value
  represents null. Reject null model elements. Maps are repeated entry messages in
  insertion order with key 1 and value 2. Require a unique key and omit a null value.
- **P5** Each concrete type has one message with effective properties, substituted
  generic arguments and no inverse container fields. A concrete leaf is direct unless
  marked `@WireExtensible`. Otherwise use a variant containing exactly one known
  oneof member, numbered by concrete type ID. Apply this to roots and nested values.
  An interface-only type has no data message. Reject unknown or empty variants.
- **P6** Embed contained and immutable values. Encode mutable references as strings,
  preserving order and repeats. Use declared IDs or `_vmf_id` (2046) on a referenced
  target without a declared ID. Allocate synthetic decimal IDs in containment order
  skipping all declared IDs. Resolve after construction, restore opposites and reject
  duplicate, unresolved, incompatible or external targets. Writer modes `ids` (default),
  `reject` and `omit` affect content only. For J2 in `ids` mode, embed a shared immutable
  instance or immutable identity-set member once with `_vmf_id` (2046). Allocate these
  IDs after mutable targets. Further uses are messages of the same concrete type
  containing only `_vmf_ref` (2045), a string. Forward references are valid. Reject
  unresolved, cyclic or mistyped aliases, extra alias fields and duplicate definitions.
  Equal, distinct values remain distinct. Ordinary immutable values stay inline.
- **P7** For an external enum stub with `@Annotation(key = "vmf:protobuf:enum", value = "LOW,HIGH")`,
  lock each constant by name. Prefix generated values with the enum name, reserve 0 for
  unspecified and reject 0 and unknown values. Other external values use the host codec's
  JSON tree. `vmf.Value` represents null by an empty message or one of bool, signed 64-bit
  zigzag integer, double, string, list and ordered string-key map. Reject unsupported
  values and integers outside that range.
- **P8** Accept arbitrary field order, interleaved repetitions, unpacked or packed numeric
  sequences and non-minimal varints of at most ten bytes. Skip unknown fields, dropping
  them on rewrite. Reject groups, malformed tags, invalid wire types, repeated single
  fields or oneof selections, truncation and overflow. Check sizes before allocating.
  Enforce configurable byte and depth limits, counting each message including wrappers
  (default depth 100). A failed read returns no model.
- **P9** Emit fields in ascending number order, clear numbers sorted, and no unknown fields.
  Use shortest encodings and one packed block per packed field. Sets follow iteration
  order. Compare unordered sets semantically. Failed writes expose no partial document.

The [v1 compatibility fixtures](../protobuf/v1/) pin canonical bytes outside the generator's update path.
[Public APIs and compatibility policy](../../docs/protobuf-and-grpc.md#v1-compatibility) describe the scope.

Run `./gradlew :vmf:verifyPortableContract` for all four codecs and `:vmf:verifyProtobufCpp`
for a [native consumer](../../docs/protobuf-and-grpc.md#verify-the-contract) using generated messages.
The [two-revision test](../../docs/protobuf-and-grpc.md#test-both-directions-before-deploying-a-schema-change)
checks both directions of P1, P3, P5, P6, P8 and P9 with the same model package and
independently compiled readers. `:vmf:verifyProtobufEvolution` runs in the portable
suite. `:vmf:verifyProtobufEvolutionCpp` also runs in `:vmf:verifyProtobufCpp`.
Run `./gradlew :vmf:verifyProtobufSpike` for the [three handwritten schemas](../protobuf/spike)
and byte fixtures. The pinned compiler reproduced explicit zero, false and empty string,
signed and fixed widths, metadata tags, packed lists, an absent map value, a native map
entry with a zero value, a variant and repeated references. Native map order is outside
the fixture guarantee. VMF defines its own writer order under P9.

## XML (extended)

An XML snapshot document holds what the JSON document of the same model holds (J1 to J7, K11, K12, X1 to X5). This
module says how that content is written as XML. Java writes and reads it with `vmf-jackson` and an `XmlMapper`, C#
with `SnapshotXml` and the generated `WriteXml` and `ReadXml` family.

- **M1** The root element is named by the root object's XML wire name (`@WireName(value = "...", format = "xml")`)
  or, without one, by its qualified type name. Each property is a child element of its object, named by the
  property's XML wire name: `@WireName(value = "...", format = "xml")`, default `@WireName("...")`, legacy
  `vmf:jackson:rename`, or the model property name.
- **M2** A scalar is the text of its element. Primitive values are always written, `0` and `false` included.
  Integers are decimal, and readers accept a sign and leading zeros (`+0007`, `-0007`). Floating-point values are
  decimal text and keep the sign of zero (`-0.0`). `long` keeps all 64 bits, and a `char` is one UTF-16 code unit.
- **M3** An absent element leaves the property at its default. `null` is written where J1 writes it, for a cleared
  property that declares a non-null default, as an empty element with `xsi:nil="true"` (namespace
  `http://www.w3.org/2001/XMLSchema-instance`). An empty string is an empty element (`<name/>` or `<name></name>`),
  which is not `null`.
- **M4** A list is a wrapper element named by the property, with one `item` child per element, in order. An empty
  list is an empty wrapper. An `item` holds the text of a scalar, the fields of a contained object or the id of a
  referenced one. A `null` element of a list that allows `null` is `<item xsi:nil="true"/>`; an empty string is
  `<item/>`.
- **M5** A scalar set is a wrapper with one `member` child per value, and each `member` holds a `value` element. A map
  is a wrapper with one `entry` child per entry, in iteration order. An `entry` holds a `key` and a `value`, or
  `<null>true</null>` in place of the `value` when the value is `null`; maps with `String` keys and maps with other
  keys look the same. Text that XML cannot carry verbatim (a carriage return, a character XML forbids, an unpaired
  surrogate) is written as `key64` or `value64`: the Base64 form of its UTF-16 code units in big-endian order.
  Floating-point members and keys can be `NaN`, `Infinity` and `-Infinity`, and `0.0` and `-0.0` are different
  members and keys. Writers may spell one number differently (`1E+23`, `9.999999999999999E22`); readers restore the
  same value. Readers reject a repeated member or key, also when two spellings denote one number, and reject text that
  is not a number of the declared type, such as `0x1.0p0`, `1e9999`, `+Infinity` or a number with a leading space.
- **M6** A present wrapper replaces a declared collection default (K12), also when it is empty; an absent wrapper
  keeps the default. An empty wrapper may carry `xsi:nil="true"` (or `"1"`) and still reads as an empty collection.
  `xsi:nil="false"` (or `"0"`) on a wrapper changes nothing.
- **M7** A contained object is an element that holds its fields. Where J3 asks for a type name, the object has a
  `vmf-type` child with the type's XML wire name, its default wire name or its qualified name. In a reference-aware
  document a referenced object has a `vmf-id` child, unless its type declares `@Id` (J7), and a reference is the
  target's id as text. A document without ids keeps `vmf-type` where a subtype occurs, and an immutable value is
  written by value (J2).
- **M8** A document written by one target is read by the other into an equal model with the same references. This
  holds for plain documents, for documents with type names and no ids, and for reference-aware documents.
- **M9** Readers skip child elements they do not know, repeated ones and everything inside them included, in every
  kind of document, and keep the known fields and the defaults.
- **M10** A host value type with a codec (X5) appears as the XML that its codec writes, also as list items with
  `null` slots. Its element may carry attributes and text of the codec's own.

| Rule | Java | C# | Exchanged documents and shared fixtures |
|---|---|---|---|
| M1 | [`XmlSnapshotConformance`](../java/XmlSnapshotConformance.java), [`WireNameSerializationTest`](../../targets/java/jackson/src/test/java/eu/mihosoft/vmf/jackson/test/wirename/WireNameSerializationTest.java) | [`XmlSnapshotTests`](../csharp/XmlSnapshotTests.cs), [`WireNameTests`](../csharp/WireNameTests.cs) | `inventory`, `catalog` |
| M2 | [`XmlSnapshotConformance`](../java/XmlSnapshotConformance.java) | [`XmlSnapshotTests`](../csharp/XmlSnapshotTests.cs) | `inventory`, `defaults` |
| M3 | [`XmlSnapshotConformance`](../java/XmlSnapshotConformance.java) | [`XmlSnapshotTests`](../csharp/XmlSnapshotTests.cs) | `defaults` |
| M4 | [`XmlSnapshotConformance`](../java/XmlSnapshotConformance.java), [`XmlNilCollectionsConformance`](../java/XmlNilCollectionsConformance.java) | [`XmlSnapshotTests`](../csharp/XmlSnapshotTests.cs), [`XmlNilCollectionsTests`](../csharp/XmlNilCollectionsTests.cs) | `archive`, `collections` |
| M5 | [`XmlSnapshotConformance`](../java/XmlSnapshotConformance.java) | [`XmlSnapshotTests`](../csharp/XmlSnapshotTests.cs) | `collections` |
| M6 | [`XmlNilCollectionsConformance`](../java/XmlNilCollectionsConformance.java) | [`XmlNilCollectionsTests`](../csharp/XmlNilCollectionsTests.cs) | the same literal documents on both sides |
| M7 | [`XmlSnapshotConformance`](../java/XmlSnapshotConformance.java), [`StableIdAndJournalBindingTest`](../../targets/java/jackson/src/test/java/eu/mihosoft/vmf/jackson/test/stableid/StableIdAndJournalBindingTest.java) | [`XmlSnapshotTests`](../csharp/XmlSnapshotTests.cs), [`StableIdAndAutoJournalBindingTests`](../csharp/StableIdAndAutoJournalBindingTests.cs) | `catalog`, `archive`, `values` |
| M8 | [`XmlSnapshotConformance`](../java/XmlSnapshotConformance.java) | [`XmlSnapshotTests`](../csharp/XmlSnapshotTests.cs) | `inventory`, `defaults`, `catalog`, `archive`, `collections`, `values` |
| M9 | [`XmlSnapshotConformance`](../java/XmlSnapshotConformance.java) | [`XmlSnapshotTests`](../csharp/XmlSnapshotTests.cs) | [`xml-additive-fields.xml`](../fixtures/xml-additive-fields.xml) |
| M10 | [`ExternalXmlAttributeConformance`](../external-binding-java/ExternalXmlAttributeConformance.java) | [`ExternalXmlAttributeTests`](../external-binding-csharp/ExternalXmlAttributeTests.cs) | `external-attributes` |

## YAML (extended)

A YAML snapshot document is the JSON document of the same model (J1 to J7, K11, K12, X1 to X5) written in YAML: the
same fields, the same names, the same nesting. This module says what YAML adds. Java writes and reads it with
`vmf-jackson` and a `YAMLMapper`, C# with `SnapshotYaml` and the generated `WriteYaml` and `ReadYaml` family.

- **Y1** Objects are mappings, lists are sequences, and `@vmf-id` and `@vmf-type` are ordinary keys. A field is named
  by the property's YAML wire name: `@WireName(value = "...", format = "yaml")`, default `@WireName("...")`, legacy
  `vmf:jackson:rename`, or the model property name. References are ids (J2, J7); YAML anchors and aliases are not
  used for identity.
- **Y2** A string stays a string in both directions. Both writers quote string values, so text that looks like a
  number, a boolean or `null` reads back as text, and a key such as `<<` is an ordinary key. An empty string is `""`,
  which is not `null`.
- **Y3** Integers are exact, all 64 bits of `long` included. Floating-point values keep the sign of zero. `NaN`,
  `Infinity` and `-Infinity` are written as these words, plain or quoted, and readers accept both forms. A `char` is a
  string of one UTF-16 code unit, U+0000 and an unpaired surrogate included.
- **Y4** `null` is written where J1 writes it, for a cleared property that declares a non-null default, and reads
  back as `null` instead of the default. A list keeps a `null` element as `null`.
- **Y5** Collections follow K11: a set is a sequence, a map with `String` keys is a mapping whose keys are always
  read as strings, a map with other keys is a sequence of `key` and `value` mappings, and a `null` value is `null`.
  `0.0` and `-0.0` are different members and keys.
- **Y6** Writers use one document of mappings, sequences and scalars, without anchors, aliases or tags. A document
  written by one target is read by the other into an equal model with the same references. This holds for plain
  documents, for documents with type names and no ids, and for reference-aware documents.

| Rule | Java | C# | Exchanged documents |
|---|---|---|---|
| Y1 | [`YamlConformance`](../java/YamlConformance.java), [`WireNameSerializationTest`](../../targets/java/jackson/src/test/java/eu/mihosoft/vmf/jackson/test/wirename/WireNameSerializationTest.java) | [`YamlTests`](../csharp/YamlTests.cs), [`WireNameTests`](../csharp/WireNameTests.cs) | `inventory`, `catalog`, `archive` |
| Y2 | [`YamlConformance`](../java/YamlConformance.java) | [`YamlTests`](../csharp/YamlTests.cs) | `scalars`, `collections`, `defaults` |
| Y3 | [`YamlConformance`](../java/YamlConformance.java) | [`YamlTests`](../csharp/YamlTests.cs) | `scalars`, `collections` |
| Y4 | [`YamlConformance`](../java/YamlConformance.java) | [`YamlTests`](../csharp/YamlTests.cs) | `defaults`, `archive`, `collections` |
| Y5 | [`YamlConformance`](../java/YamlConformance.java) | [`YamlTests`](../csharp/YamlTests.cs) | `collections` |
| Y6 | [`YamlConformance`](../java/YamlConformance.java) | [`YamlTests`](../csharp/YamlTests.cs) | `inventory`, `catalog`, `catalog-value`, `archive`, `collections`, `defaults`, `scalars` |

## Change journal (extended, preview)

A change journal records domain edits relative to a checkpoint. To exchange a
simulation history, choose the [portable profile](#portable-journal-profile)
unless both peers implement the [extended profile](#extended-journal-profile).
For example, all four runtimes can replay a new gauge and changes to its
reading. A recording that edits a map requires the extended profile, even
though all four runtimes support maps in memory.

Both profiles use envelope version `1`. The version alone does not identify
the profile. Agree on the model binding, profile, encoding and checkpoint
position before replay. Both profiles remain in preview and can change between
builds. [Recording examples](../../docs/change-journal.md) show how to use them.
Simulation time, checkpoint storage, network sessions, diff and merge are
outside these rules.

### Portable journal profile

Java, C#, TypeScript and Python implement JP1–JP6. A target claiming this
profile must both write and replay the shared records in JSON and typed
Protobuf. The same operations have the same meaning in both encodings.

- **JP1 — Identity and position.** Identify the model and its positive version,
  root, checkpoint and base sequence. Use stable string IDs for mutable objects.
  Use the binding's type names and the agreed model or wire property names
  for both edits and creations (D3). Frames are consecutive from base + 1.
  Sequences range from 0 to 2^53−1 and list indices from 0 to 2^31−1.
  Model versions range from 1 to 2^31−1.
- **JP2 — Graph and edits.** Record `SET`, `LIST_ADD`, `LIST_REMOVE`, `LIST_SET`,
  `MAP_EDIT`, `TYPED_MAP_EDIT`, `SET_EDIT` and `REF_SET_EDIT` as in D4.
  Use built-in scalars or `REFERENCE` to a mutable object (D5). Exclude
  floating-point map keys and unordered floating-point set members because
  native equality differs on signed zero. Introduce objects with their ID,
  type and complete properties including maps and sets (D6). Resolve forward
  references within the operation. Record owning containment edits and derive
  the container. Replay reciprocal `@Refers` writes through the generated ends
  without duplicating inverse changes. Every reference target belongs to
  the containment graph by frame end.
- **JP3 — Recording.** A published, nonempty group produces one frame.
  Preserve edit order, including a change followed by its reversal. A group
  without operations leaves the sequence unchanged. Verify the captured
  operations by independent replay before returning them. Each runtime
  chooses how to expose a working copy and delimit a group. Publishing a segment
  returns all frames since the last segment, including any pending group, then
  advances the recorder base. No frames means no segment. Reintroduced objects
  missing from the new base need fresh definitions, including on undo.
- **JP4 — Replay.** Reject missing or unsupported versions and gapped frames.
  With an explicit position, check the model ID, model version, checkpoint ID
  and base sequence before resolving the root ID, even for an empty segment.
  Reject unknown objects, invalid property values and conflicting old values.
  Return an independent model on success. Leave the input checkpoint unchanged
  on success and failure. D11 gives the mismatch details.
- **JP5 — JSON.** Use the [Draft-07 journal schema](../../resources/schema/journal-v1.schema.json)
  for document shape. Apply D5's canonical scalar text, including decimal
  `LONG` values and hexadecimal floats, and unsigned integer tokens for
  positions. Reject duplicate keys. Schema validation cannot establish
  binding compatibility, consecutive frames or replay preconditions.
- **JP6 — Typed Protobuf.** Use [`vmf.journal.v1.Journal`](../../resources/schema/journal-v1.proto)
  with one typed alternative per value. Map entries alternate key and value
  on each side. Reject incomplete pairs and duplicate keys. Preserve signed integer widths,
  the sign of floating-point zero, UTF-16 character units and exact references.
  Limit a message to 16 MiB. Write packed indices and read either packed or
  unpacked indices. Reject unknown fields, duplicate singular fields and multiple
  alternatives in one value. Reject unrepresentable records before returning bytes.

The optional [`@PortableJournal` declaration check](../../docs/change-journal.md#check-a-journal-root-during-generation)
catches incompatible model shapes for generated string-ID bindings. It changes
none of the JP1–JP6 checks on data, capture, verification or replay.

Run `./gradlew :vmf:verifyPortableJournals` for both required checks. They use
local artifacts and require no server. A new target must join the writer and
reader exchanges and pass the same checks to claim this profile.

| Required check | Rules exercised | Evidence |
|---|---|---|
| `:vmf:verifyJournalExchange` | JP1–JP5, JP6 scalar and frame checks in the TypeScript and Python packages | [JSON exchange](../journal/exchange.py) in both naming modes, [old recording](../journal/fixtures/panel-0.5.0.json), [graph edits](../journal/stock_cases.py) and [rejections](../journal/rejections.py) |
| `:vmf:verifyProtobufEvolution` | JP1–JP6 across model revisions | [Binary exchange and negative cases](../protobuf/evolution/verify.py), [independent protoc fixture](../journal/fixtures/panel-41.textproto) and [Draft-07 validation](../protobuf/evolution/SchemaCheck.java) |

### Extended journal profile

Java and C# implement JP1–JP6 **and** D1–D12. Their JSON, YAML and XML
codecs additionally support platform-specific floating-point membership,
immutable objects and registered external values. These records
are outside the portable JSON schema and the typed Protobuf format. The full
JSON codecs also accept nonnegative signed 64-bit sequence numbers beyond
JP1's portable range. A valid extended document can therefore be unusable by
a portable reader. Select the portable profile when recording for all four targets.

Run `:vmf:verifyPortableJournals` and `:vmf:verifyCSharpConformance`.
The [rule table](#extended-journal-checks) identifies the paired tests,
including the Java suites. Java and C# must also pass [native compilation
and replay](#native-compilation).

- **D1** A journal names the model it belongs to (an id and a model version, both chosen by the application), the id
  of the root object, its base (the id of the checkpoint it starts from and that checkpoint's sequence number) and an
  ordered list of frames. A frame has a sequence number and an ordered list of operations. The sequence numbers of
  the frames follow the base sequence without gaps. JSON sequences and indices use unsigned
  integer tokens. A gap is malformed even when the base also differs from the receiver's position.
- **D2** The envelope version identifies the grammar and is `1`. Readers reject a document with any other version,
  the versions `2` to `6` of earlier previews included, and a document without one.
- **D3** Every object of the graph has an id that the binding supplies: the value of its `@Id` property for a binding
  derived from the model (J7), or an id that the application assigns. A journal names objects only by id. It names a
  type as the binding does (by default the type's journal wire name: `@WireName(value = "...", format = "journal")`,
  the default `@WireName`, or the qualified name) and a property by its model name unless the binding maps it.
  The opt-in wire property mode uses the journal-specific `@WireName`, default `@WireName`, legacy
  `vmf:jackson:rename`, or model property name, in that order, for both edits and creation records.
- **D4** An operation names its target object, a property, and the values before and after the edit:
  - `SET`: one old and one new value of a single-valued property;
  - `LIST_ADD`, `LIST_REMOVE`, `LIST_SET`: strictly increasing zero-based indices paired with their values. The
    indices of `LIST_ADD` refer to the list after the edit, those of `LIST_REMOVE` and `LIST_SET` to the list before
    it. Ordered sets use these operations too;
  - `MAP_EDIT` and `TYPED_MAP_EDIT`: the affected entries of a map with string keys, or with typed keys, before and
    after. A key in both arrays is replaced, a key only after is added, a key only before is removed. A `null` value
    is present and explicit;
  - `SET_EDIT`: the removed and the added members of a scalar set, two disjoint arrays;
  - `REF_SET_EDIT`: the same for the ids of an unordered reference set.
- **D5** A value is a kind and a text. The scalar kinds are `NULL`, `STRING`, `BOOLEAN`, `BYTE`, `SHORT`, `INT`,
  `LONG`, `FLOAT`, `DOUBLE` and `CHAR`. Integers are in signed decimal notation and a `CHAR` is the unsigned decimal
  value of its UTF-16 code unit. Floating-point values are in Java's hexadecimal notation (`0x1.8p1`, `-0x0.0p0`) or
  one of `NaN`, `Infinity`, `-Infinity`, so every value is exact, the sign of zero included. `REFERENCE` carries the
  id of a mutable object, `IMMUTABLE_REFERENCE` the id of an immutable value, and `EXTERNAL` the text of an external
  value with the id of its codec (D7). Strings and map keys with an unpaired surrogate are rejected.
- **D6** An object that enters the graph is defined exactly once, by a creation record on the operation that
  introduces it: its id, its type and its initial properties. Scalars and lists are in `properties`; maps, typed maps
  and sets are in sections of their own (`mapProperties`, `typedMapProperties`, `setProperties`), complete, also when
  empty. Generated bindings require all stored initial properties, excluding derived containers.
  Later operations name the object by id. An immutable value is created with all its properties, and every
  place that names its id shares the one instance. A definition may refer to an object that is defined later; a cycle
  of immutable definitions and a second definition of one id are rejected.
- **D7** An external value is written by the codec that the binding registers for its type, together with the
  codec's id. `java.uuid/v1` is the codec of UUIDs in both targets. Replay rejects an unknown codec id, a text that is
  not the codec's canonical form and a value that the property cannot hold.
- **D8** A recorder captures the edits of the working model from the checkpoint on. Each published group of edits is
  one frame; edits outside a group become frames of their own, in the order of the native history. Within a frame the
  operations are in the order in which the edits took effect: an edit made by a listener follows the edit that
  triggered it (E9, H4).
- **D9** A recorder returns a frame, and a finished journal, only after it has replayed the frame on a private copy
  of the checkpoint and found that copy equal to the working model. An edit that the recorder did not capture, or a
  model that differs after replay, makes it reject the recording. The edits themselves stay applied to the working
  model.
- **D10** Replaying a journal on a copy of its checkpoint yields a model equal to the recorded working model after
  the last frame: values, containment, both ends of opposite references, shared immutable values, the order of lists
  and of map entries. Every object keeps its id and its type. The checkpoint that was handed to replay is unchanged,
  and two replays return independent models.
- **D11** Replay checks the checkpoint id, the model id and version and the root id against the journal.
  When the caller supplies the checkpoint's sequence, replay also checks it against the journal's base
  sequence before applying any edits. This check also applies to an empty journal.
  Check the model id, model version, checkpoint id and supplied base sequence in that order before
  resolving the root id. A stale position must fail before invoking an application's id lookup.
  On a header mismatch, identify the field, its value in the journal and its value from the binding,
  caller or loaded checkpoint. Each target chooses how to report these details.
  For every operation replay checks the old values at the edited positions, that added keys and members are absent and that
  removed ones are present. A mismatch, an unknown operation kind, type, object id or codec id, an index outside the
  list, or a value that the property cannot hold rejects the journal. Whatever fails, also in a later frame, the
  checkpoint stays unchanged and no model is returned.
- **D12** A journal is written as JSON, YAML or XML, with the same records and the same validation. A document
  written by one target in any of the three formats is read by the other, and all three yield the same operations.
  - JSON: an object with `format` (`"vmf-journal"`), `version`, `model` (`id`, `version`), `root`, `base`
    (`checkpoint`, `sequence`) and `transactions` (each with `sequence` and `operations`).
  - YAML: the same keys and sequences, without aliases.
  - XML: a `vmf-journal` root in place of `format`, lists as wrapper elements
    (`<transactions><transaction>…</transaction></transactions>`), a `null` text as `<text null="true"/>`, and text
    that XML cannot carry verbatim (control characters, carriage returns) as `<text encoding="base64">` holding its
    UTF-8 bytes.

### Extended journal checks

| Rule | Java | C# | Exchanged documents and shared fixtures |
|---|---|---|---|
| D1 | [`JournalConformance`](../java/JournalConformance.java), [`JournalTest`](../../targets/java/jackson/src/test/java/eu/mihosoft/vmf/jackson/test/journal/JournalTest.java) | [`JournalTests`](../csharp/JournalTests.cs) | `journal`; [`scalar-journal.json`](../fixtures/scalar-journal.json) and its [checkpoint](../fixtures/scalar-journal-checkpoint.json) |
| D2 | [`JournalTest`](../../targets/java/jackson/src/test/java/eu/mihosoft/vmf/jackson/test/journal/JournalTest.java) | [`JournalPreviewVersionTests`](../csharp/JournalPreviewVersionTests.cs) | none: each side reads literal envelopes in all three formats |
| D3 | [`JournalBindingConformance`](../java/JournalBindingConformance.java), [`StableIdAndJournalBindingTest`](../../targets/java/jackson/src/test/java/eu/mihosoft/vmf/jackson/test/stableid/StableIdAndJournalBindingTest.java) | [`JournalBindingTests`](../csharp/JournalBindingTests.cs), [`StableIdAndAutoJournalBindingTests`](../csharp/StableIdAndAutoJournalBindingTests.cs) | `creation-journal` (the `application-*` documents) |
| D4 | [`PositionalJournalConformance`](../java/PositionalJournalConformance.java), [`MembershipJournalConformance`](../java/MembershipJournalConformance.java), [`ManagedMapJournalTest`](../../targets/java/jackson/src/test/java/eu/mihosoft/vmf/jackson/test/mapjournal/ManagedMapJournalTest.java) | [`PositionalJournalTests`](../csharp/PositionalJournalTests.cs), [`MembershipJournalTests`](../csharp/MembershipJournalTests.cs) | `positional-journal`, `membership-journal` |
| D5 | [`JournalConformance`](../java/JournalConformance.java), [`JournalTest`](../../targets/java/jackson/src/test/java/eu/mihosoft/vmf/jackson/test/journal/JournalTest.java) | [`JournalTests`](../csharp/JournalTests.cs) | `journal`; [`scalar-journal.json`](../fixtures/scalar-journal.json) |
| D6 | [`CreationJournalConformance`](../java/CreationJournalConformance.java), [`CollectionCreationJournalConformance`](../java/CollectionCreationJournalConformance.java), [`ImmutableJournalTest`](../../targets/java/jackson/src/test/java/eu/mihosoft/vmf/jackson/test/immutablejournal/ImmutableJournalTest.java) | [`CreationJournalTests`](../csharp/CreationJournalTests.cs), [`CreationCollectionJournalTests`](../csharp/CreationCollectionJournalTests.cs) | `creation-journal`, `collection-creation-journal` |
| D7 | [`ExternalValueConformance`](../external-java/ExternalValueConformance.java), [`ExternalValueJournalTest`](../../test-suite/src/test/java/eu/mihosoft/vmftest/journalvalues/ExternalValueJournalTest.java) | [`ExternalValueJournalTests`](../csharp/ExternalValueJournalTests.cs) | `external-journal` |
| D8 | [`ObserverOrderConformance`](../java/ObserverOrderConformance.java), [`MembershipJournalConformance`](../java/MembershipJournalConformance.java), [`JournalConformance`](../java/JournalConformance.java) | [`ObserverOrderTests`](../csharp/ObserverOrderTests.cs), [`MembershipJournalTests`](../csharp/MembershipJournalTests.cs), [`JournalTests`](../csharp/JournalTests.cs) | `membership-journal`, `positional-journal` |
| D9 | [`JournalVerificationTest`](../../test-suite/src/test/java/eu/mihosoft/vmftest/journalvalues/impl/JournalVerificationTest.java), [`JournalConformance`](../java/JournalConformance.java) | [`JournalTests`](../csharp/JournalTests.cs) | none: each side checks its own recorder |
| D10 | [`JournalConformance`](../java/JournalConformance.java), [`PositionalJournalConformance`](../java/PositionalJournalConformance.java), [`MembershipJournalConformance`](../java/MembershipJournalConformance.java), [`CreationJournalConformance`](../java/CreationJournalConformance.java) | [`JournalTests`](../csharp/JournalTests.cs), [`PositionalJournalTests`](../csharp/PositionalJournalTests.cs), [`MembershipJournalTests`](../csharp/MembershipJournalTests.cs), [`CreationJournalTests`](../csharp/CreationJournalTests.cs) | every journal kind above, replayed from the other side's checkpoint |
| D11 | [`JournalConformance`](../java/JournalConformance.java), [`StableIdAndJournalBindingTest`](../../targets/java/jackson/src/test/java/eu/mihosoft/vmf/jackson/test/stableid/StableIdAndJournalBindingTest.java), [`JournalTest`](../../targets/java/jackson/src/test/java/eu/mihosoft/vmf/jackson/test/journal/JournalTest.java), [`PositionalJournalConformance`](../java/PositionalJournalConformance.java) | [`StableIdAndAutoJournalBindingTests`](../csharp/StableIdAndAutoJournalBindingTests.cs), [`JournalTests`](../csharp/JournalTests.cs), [`PositionalJournalTests`](../csharp/PositionalJournalTests.cs) | none: each side checks its own reader |
| D12 | [`JournalConformance`](../java/JournalConformance.java), [`YamlConformance`](../java/YamlConformance.java), [`JournalTest`](../../targets/java/jackson/src/test/java/eu/mihosoft/vmf/jackson/test/journal/JournalTest.java) | [`JournalTests`](../csharp/JournalTests.cs), [`YamlTests`](../csharp/YamlTests.cs), [`JournalPreviewVersionTests`](../csharp/JournalPreviewVersionTests.cs) | `journal` (JSON, XML), `creation-journal` (JSON, XML, YAML), the YAML journal of `yaml` |

## Deliberately unspecified

These differ between languages, or between implementations of one language, and must not be tested
across targets:

- names and API shape: builders or object initializers, getters or properties, list types, convenience default
  traversal strategies when no strategy argument is passed
- exception types and exact message text. D11 specifies which information accompanies a replay header mismatch.
- live listeners added or removed during delivery, live observer exception details, and recordings
  started or stopped inside a listener. U3 and U4 specify the separate edit completion boundary.
- whether a recursive listener sees the container-property event of an object that enters, leaves or
  moves within its subtree during that edit
- adding an object to the containment list that already holds it, duplicate entries created by
  index-based replacement in containment lists, and `null` entries in containment lists
- recordings that cover only one side of a moved object (the previous owner is not covered)
- whether a deep copy shares or copies immutable values, external values and untyped values
- the iteration order of sets, and the position that undo gives a map key it puts back (K1, K10)
- whether putting a value under a present key that already holds an equal value is reported as a change
- whether `0.0` and `-0.0` (or NaN values) are distinct set elements or map keys
- JSON objects of string-key maps with repeated field names
- how a language represents untyped numbers: which integer and floating-point types it uses, whether an
  integral floating-point value such as `2.0` reads back as an integer, and how documents write such a value
- untyped values that are not JSON values (Java writes any value that Jackson can serialize)
- what a construction hook sets on a property that creation with initial values also sets: Java's builders
  set every property, C# and TypeScript only the given ones
- whether several types of an object that bind the same behavior class share one behavior: Java and C# create
  one per object and class, TypeScript one per object and declaring type
- plain documents for models whose subtypes occur where a property declares their supertype
- validation messages, severities and what an issue carries besides its code and path; the order of the issues
  of a property whose constraints come from several declarations (a redeclared property)
- `toString` formats and concrete hash code values; threading

In the extended modules, these differ between Java and C#:

- XML that the rules do not cover when it is read: a repeated known field, a document type declaration, an XML
  namespace or an attribute on a model element, a root element with another name, `vmf-type` or `vmf-id` in a plain
  document, and documents nested deeper than a reader's limit. C# rejects all of them and tests that; what Java does
  is left to its XML parser and is not pinned by a test
- YAML outside plain data when it is read: anchors, aliases, tags, merge keys, repeated keys and several documents.
  C# rejects them and tests that; what Java does is left to its YAML parser
- how a writer spells a value where the rules leave a choice: the decimal form of a floating-point number, quoted or
  plain keys and non-finite numbers in YAML, the order of fields and child elements
- the recorder's API and lifecycle beyond D8 and D9: when and how groups are published, what a callback may do while a
  frame is published, and what a recorder that was closed without finishing leaves behind
- the order of raw or direct platform callbacks relative to the recording (see
  [Portable change journals](../../docs/change-journal.md))

## Not part of the cross-language contract

Target-specific features may exist and are tested by each target's own suite:

- **Optional serialization and interchange APIs (Java and C#)** include generating Draft-07 model schemas,
  feature bundles, model patches, diff and merge, and seeking through a history of checkpoints and journals.
  All four targets can consume the same model schema for a matching JSON profile. JP5 specifies the
  separate schema for portable journal records.
- **Target-specific modeling & collection extras (Java + C#):** builder merge semantics (`applyFrom`, `applyTo`,
  appended collections), reflection writes and static type catalogs, `ModelValidator` application rules and
  reference-following validation, shallow copy, and list `sort` / `removeIf` (`RemoveWhere`) — shallow copy and list
  `sort`/`removeIf` are recorded as candidates for future contract extension.
- **Host-language & platform integrations:** executable/bound defaults (`vmf:csharp:bind-default`,
  `vmf:typescript:bind-default`), C# `INotifyPropertyChanged`, JavaBeans `PropertyChangeListener` and raw VCollections
  listeners, Java `vmfedit`/Gradle/Maven/IntelliJ tooling and TypeScript `installModelBindings(...)`.

The Workshop example additionally exchanges files between Java, C#, TypeScript and Python
(`:vmf:verifyTypeScriptWorkshop`, `:vmf:verifyPythonWorkshop`); the JSON module states and checks the format those
files share.
