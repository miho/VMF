# Portable change journals

**Feature preview.** Choose the profile that every reader of your recording supports.

| Profile | Targets | Edits | Formats |
|---|---|---|---|
| [Portable (JP1–JP6)](../conformance/portable/CONTRACT.md#portable-journal-profile) | Java, C#, TypeScript, Python | Scalars, mutable references, creation, lists, maps, sets and reciprocal links | JSON and typed Protobuf |
| [Extended (D1–D12)](../conformance/portable/CONTRACT.md#extended-journal-profile) | Java, C# | Also immutable objects, platform-specific membership and registered codecs | JSON, YAML and XML |

A simulation can record a new gauge, its calibration map and a change to its
reading in the same frame. Readers of the earlier preview can still exchange
the original operations. Upgrade both ends before using collection operations.

Both profiles use envelope version `1`. The format can change during preview,
even between builds with the same version number. Readers reject other envelope
versions, including `2` through `6` from earlier previews.

For JSON, YAML or XML written by **VMF 0.4.0**, Java provides an explicit migration path.
Call `VMFJournalCodec.importV04(document, format)` on a copy. The importer accepts the scalar and list
records emitted by that release, including version 2 for registered external values such as UUIDs.
Replay the result against the original checkpoint with the same model binding and codecs. Verify the
result before persisting a new document with `VMFJournalCodec.write`. Keep the original until the migrated
copy has replayed successfully. Ordinary reads remain strict, and editing a version number alone bypasses
the compatibility checks.

## Check a journal root during generation

Add `@PortableJournal` to the root declaration when all four targets need to
exchange edits using generated string IDs. The same check runs before Java,
C#, TypeScript or Python source generation.

```java
import eu.mihosoft.vmf.core.*;

@PortableJournal
interface Panel {
    @Id String getId();
    @Contains Gauge[] getGauges();
}

interface Gauge {
    @Id String getId();
    double getReading();
}
```

Remove the ID from `Gauge` and the generator names the type that needs it.
It checks concrete subtypes, inherited properties and reachable references,
including cycles. Derived containers need no separate binding. Use built-in
scalar keys and values for managed maps. Floating-point **keys** and unordered
floating-point **set members** are outside the portable profile because targets
disagree on signed zero. Floating-point **values** remain supported. Immutable
objects and external values require the extended profile. Omit the annotation
for custom identity bindings or to leave this choice to the application.

The check cannot inspect instance data. A duplicate or missing ID, a reference
outside the tree or a stale checkpoint still fails at runtime. The annotation
does not start a recorder, verify individual edits or change the wire format.

## Record a live model

In 0.7.0-SNAPSHOT, open `JournalRecorder` on the same root you edit in Java, C#, TypeScript or Python.
Save a checkpoint first. Each call to `publishFrame` verifies the pending writes on a private model
and returns the frame, or an empty result if there were no writes. The starting sequence defaults to
zero. Pass the current sequence when continuing a recording.

| Action | Java | C# | TypeScript | Python |
|---|---|---|---|---|
| Start | `JournalRecorder.open(live, binding, id)` | `JournalRecorder<T>.Open(live, registry, binding, id)` | `JournalRecorder.open(live, journal)` | `JournalRecorder.open(live, journal)` |
| Publish a group | `publishFrame()` | `PublishFrame()` | `publishFrame()` | `publish_frame()` |
| Return the next segment and continue | `publishSegment()` | `PublishSegment()` | `publishSegment()` | `publish_segment()` |
| Publish pending writes and close | `finish()` | `Finish()` | `finish()` | `finish()` |
| Discard pending writes and close | `close()` | `Dispose()` | `close()` | `close()` |

Use the existing model binding for your language. TypeScript and Python keep the registry,
model version, checkpoint ID and naming rules together in `Journal`. Their `finish` returns JSON
ready for `journal.replay`. Use `finishProtobuf()` or `finish_protobuf()` for binary output.
Java and C# return a `ChangeJournal` for their existing codecs and replayers.

**A frame groups writes. A segment packages one or more verified frames for replay.**
Publishing a segment includes earlier frames marked since the last segment and
any pending writes. With no frames the result is empty and the sequence stays
put. Otherwise the recorder continues at the last returned sequence. `finish`
returns only the remaining frames. TypeScript and Python can also return bytes
with `publishSegmentProtobuf()` and `publish_segment_protobuf()`.

A segment needs the model **at its base sequence** and the same checkpoint ID.
It contains no snapshot. For example, remove a step at position 7, publish,
then undo and publish again. A reader starting with the diagram at 8 can
restore the step from the second segment alone. The recorder includes fresh
definitions for reintroduced objects. Keep the returned bytes or document
until you have saved or sent them. Publication performs no I/O.

For example, move a step and undo the move in the [Replay editor](https://miho.github.io/VMF-Tutorials/replay/).
The outer `edit` groups the two coordinate writes for [UndoHistory](undo-history.md).
Publish after the move and after undo to preserve both actions, even if a new edit clears redo.
A single publication after both actions keeps the writes together in one frame.

```ts
const history = UndoHistory.open(live);
const recorder = JournalRecorder.open(live, journal);
try {
    live.vmfChanges.edit(() => { step.x += 80; step.y += 40; });
    recorder.publishFrame();
    history.undo();
    const text = recorder.finish(); // Two frames. The second undoes the first.
    const { model, sequence } = journal.replay(checkpoint, 0, text);
} finally {
    recorder.close();
    history.close();
}
```

Keep one journal recorder per root. Publish after synchronous delivery, for example in an
edit completion callback. A single frame can depend on definitions from earlier frames.
To send each action separately, call `publishSegment()` after each action. The
[Replay editor](https://github.com/miho/VMF-Tutorials/blob/master/editor/recording.ts)
keeps the recorder open across deletion and undo. The undo segment includes the restored
objects' definitions, so a reader can apply it to the diagram just after deletion.

Closing leaves applied writes on the live model. If verification fails, the session closes
without returning the invalid journal. Start from a known checkpoint before retrying.
On all four targets, a failed [atomic edit body](observing-models.md#edit-and-rollback)
discards its pending journal writes. Publish only after the edit has returned.

A managed map, a set or a reciprocal link can participate in the same atomic
edit on all four targets. Call [`requireValid`](model-validation.md#check-an-edit)
inside the body to check application data. Publish after the action succeeds.
Use `@PortableJournal` to check declarations for four-language replay.

### What a publication verifies

Opening a recorder creates a private copy. Publishing replays the pending operations there,
including old-value checks, before comparing the result to the live graph. Keep the recorder
open across edits so it can reuse the copy and the last verified correspondence.

For example, when a gauge reading changes, VMF can reuse the verified IDs and relationships
of a generated model with string `@Id` properties and ordinary scalar fields. It reads both
graphs independently of the notification stream. It checks the exact identity and order
of relationship targets and rechecks changed scalar values. No sampled checks or hashes
stand in for equality. These guard reads still grow with model size.

Structural edits, changed IDs, custom ID functions and unsupported property shapes use full
verification. This matters when an object is edited while detached. The root can miss that
write, so publication must catch any mismatch when the object returns. An empty publication
also verifies the model. Finishing always performs a full comparison. The same rules apply to
undo and redo. Loading an external journal still validates every frame independently.

## Java bindings and codecs

`VMFJournalCodec` reads and writes JSON, YAML and XML. `VMFJacksonModule` also supports
`ChangeJournal` through `ObjectMapper`, `YAMLMapper` and `XmlMapper`. `JournalReplayer`
resolves IDs in a copy of a checkpoint and returns the replayed root.

### Zero-boilerplate binding with `@Id`

If your model types declare a stable identifier property with `@Id` (`String` or `java.util.UUID`; see [Stable IDs and reflection](stable-ids-and-reflection.md)), create the `JournalBinding` in a single line — no manual `id`/`type`/`create` switches required:

```java
// Automatic binding derived from @Id, @WireName (format = "journal" or default), and generated model metadata:
JournalBinding binding = JournalBinding.forModel("example.document", 1, Document.class);
// Optional: .withWirePropertyNames(), .withSimpleTypeNames(), .withTypeAlias(...), .withValueCodecs(...)

Document checkpoint = loadCheckpoint();
String checkpointId = verifiedCheckpointId();
Document working = checkpoint.vmf().content().deepCopy();
ChangeJournal journal;
try (JournalRecorder recorder = JournalRecorder.open(working, binding, checkpointId, 0)) {
    working.setTitle("Revised document");
    working.getItems().add(Item.newBuilder().withId("item-1").build());
    recorder.publishFrame();
    journal = recorder.finish();
}

String json = VMFJournalCodec.write(journal); // or objectMapper.writeValueAsString(journal) with VMFJacksonModule
Document result = JournalReplayer.replay(loadCheckpoint(), binding, checkpointId, VMFJournalCodec.read(json));
```

In C#, the equivalent one-liner is `ModelSnapshot.CreateJournalBinding("example.document", 1)` (or `JournalBinding.ForModel("example.document", 1, ModelSnapshot.Registry)`). Models that do not use `@Id`, or need custom per-application ID strategies, can still implement `JournalBinding` explicitly.

`JournalRecorder.open` owns its frame boundaries. It leaves the document's earlier manual
history and version tracking alone. Use `publishFrame()` to verify a group, then `finish()`
to publish pending changes and return all frames since the last segment, or the whole
journal if you never called `publishSegment()`. Plain `close()` discards
the pending group and leaves applied changes on the model. The recorder verifies each
boundary against a private replay graph. Edit a child after reattaching it so the root
can observe its changes.

The deprecated `JournalRecorder.start` and C# `Start` retain the original coupling
to the manual recording APIs during migration. Move the frame boundary to the recorder
before switching to `open` or `Open`. Trying to control a private recording through
the legacy change stream fails immediately.

`recordFrame` and C# `RecordFrame` run the callback once in a private session. They return
a verified journal and leave the legacy transaction list untouched. A tool that previously
read that list after the call can use [ChangeRecorder.capture](undo-history.md#save-a-transaction)
around the call to retain a native transaction too.

```java
ChangeJournal journal = JournalRecorder.recordFrame(working, binding, checkpointId, baseSequence, model -> {
    model.setTitle("Revised document");
    model.getItems().add(Item.newBuilder().withId("item-1").build());
});
```

Use model mutators inside the callback and leave starting, clearing and publishing the recording to the helper. Already-applied edits stay on the working graph after a failure. A throwing callback skips native publication of its pending group. A successful no-op returns an empty journal. Store the journal and publish the resulting application state at your own durability boundary. Replay and shadow verification invoke model mutation logic, so keep external side effects outside model setters and factories used by replay.

### Record a simulation run

Start from an identified checkpoint of the **domain model**. Keep the model revision,
binding, checkpoint ID and starting sequence with the recording. Run each simulation
step on the model's writer and publish its edits together. Keep a separate mapping
from simulation time to frame sequence when timing matters. A tick with no recorded
change can advance time without producing a frame.

To inspect a run, load the matching checkpoint and replay the recorded frames into
a copy. The journal captures model changes. Keep solver state, random inputs and
device readings needed to restart the simulation separately unless they are part
of the model. For exchange across all four targets, use the
[portable records](#portable-journal-formats). While the format is in
preview, retain the matching reader and verify archived recordings before upgrading.

For a sequence of ticks, keep one recorder and its shadow graph open. Call `publishFrame()` after each group to get a verified portable frame. An empty result means the group had no portable operations. `finish()` verifies the final state and returns the frames since the last segment.

```java
try (JournalRecorder recorder = JournalRecorder.open(working, binding, checkpointId, baseSequence)) {
    working.setTitle("First revision");
    Optional<ChangeJournal.Frame> first = recorder.publishFrame();

    working.setTitle("Second revision");
    Optional<ChangeJournal.Frame> second = recorder.publishFrame();

    ChangeJournal journal = recorder.finish();
}
```

Publish from the model's writer after the edit methods return. Inspect the returned frame or use live listeners to observe the model. A verification failure closes the recorder and leaves applied edits on the working graph. The application owns persistence and recovery.

A live observer can throw after the model has applied an edit. If that exception escapes
the editing callback of `recordFrame`, the helper returns no journal. With a writer-owned
session, the writer can catch the exception, inspect the graph, then publish the pending
changes through the usual verification step. Retrying a list edit can apply it twice.
For callback ordering during reparenting and nested edits, see
[observing model changes](observing-models.md).

### Resume at a known frame

Store the last verified sequence with the checkpoint. Supply that position when
loading the next segment, even if its first edit has the expected old value.
For example, a gauge can briefly rise and return to its original reading in
frame 42. A reader still at 41 could otherwise apply frame 43 and miss the pulse.

```java
Document next = JournalReplayer.replay(checkpoint, binding, checkpointId, expectedBaseSequence, journal);
```

```csharp
var next = JournalReplayer.Replay(checkpoint, binding, checkpointId, expectedBaseSequence,
    journal, ModelSnapshot.Registry);
```

The Java and C# sequence overloads are available in VMF 0.6.0.
The original overloads accept the journal's own starting sequence.
With an explicit position, all four runtimes check the model ID, model version,
checkpoint ID, expected base sequence and root ID in that order. A stale
position fails before the application has to look up the root ID. Even an empty
segment must start at the expected sequence. All readers check consecutive
frame numbers and the old values at edited positions.

Advance the saved position by the number of frames **after** successful replay.
An idle tick can leave it unchanged. Keep simulation time separately. Verify
the checkpoint ID when loading the graph. The application supplies this ID,
which can be a digest of the checkpoint bytes. The envelope version identifies
the wire grammar. The model version identifies the model and binding.

For long runs, finish the recorder periodically and save a fresh checkpoint
with a new ID at the last verified position. Start the next recorder there.
This bounds the history held by one recorder. Release any older segments and
native histories you no longer need in memory. Keep the same stable IDs for
objects that survive across checkpoints. See [adjacent segments](#export-adjacent-segments).

The local `:vmf:verifyJournalExchange` check replays a
[0.5.0 .NET recording](../conformance/journal/fixtures/panel-0.5.0.json) in
all four runtimes. It starts at sequence 40 with one gauge at 0.75 mm. Four
ticks create a second gauge, leave the panel idle, raise and restore the first
reading, then change the second reading. TypeScript and Python reproduce the
operations and frame boundaries, including the idle tick. This test covers
the shared V1 JSON subset. Other preview documents can still require their
original reader.

Regenerating a model can change its mutation behavior. Older generated one-to-many `@Refers` lists could retain the former owner's entry after a list-side move. An older journal containing just the destination addition will remove that former entry when replayed with regenerated models. Keep the matching generated model and binding version for exact replay of affected archived histories, or migrate those histories explicitly. The fixed generator records the removal and addition in order using the existing journal format.

### Use binary checkpoints with recorded edits

A [Protobuf snapshot](protobuf-and-grpc.md#v1-compatibility) can hold the model
at a frame boundary. Keep its checkpoint ID, sequence and model binding alongside
the bytes. Decode the snapshot with the agreed root type, then replay the matching
journal segment. A native data consumer can read the resulting snapshot using
ordinary generated Protobuf types.

A source rename must preserve both the snapshot field number and the journal
key. Keep the JSON wire name too when editors depend on it. The [Panel test](../conformance/protobuf/evolution/README.md#replay-a-recording-on-a-renamed-property)
keeps `@WireTag(2)`, the JSON name `level_mm` and the journal name `reading`
when `levelMm` becomes `heightMm`. Use wire property names on both sides.
Changing the units, value type or meaning of a reading needs an explicit model
revision or conversion. A successful snapshot decode alone cannot establish
that an old edit is valid for a new model.

## Portable journal formats

All four targets support `SET`, `LIST_ADD`, `LIST_REMOVE`, `LIST_SET`,
`MAP_EDIT`, `TYPED_MAP_EDIT`, `SET_EDIT` and `REF_SET_EDIT`. Maps carry the
affected entries on each side so a missing key differs from a present null.
Map additions append. When native undo restores a key in the middle, the
writer can remove and reinsert the following entries within the same frame
to preserve iteration order.
Unordered sets carry removed and added members. Ordered sets use list positions.
The generated setter maintains reciprocal links. Record only the initiating edit
and any displacement needed to reproduce it. Use a
[model schema](model-validation.md#share-a-model-schema-with-editors) to
validate a JSON snapshot. Use these two shared files for edit records.

| Document | Schema | Use |
|---|---|---|
| Journal JSON | [Draft-07](../resources/schema/journal-v1.schema.json) | Editor completion and structural validation of the portable subset |
| Journal Protobuf | [`vmf.journal.v1.Journal`](../resources/schema/journal-v1.proto) | Typed edit records for all models, including generated C++ and Rust data readers |

The JSON schema checks the envelope, operation shape, value tags and text
forms. Replay checks the model binding, sequence continuity, index order,
scalar ranges, identity and expected old values. An editor can associate the
schema externally. Adding `$schema` to a journal would add an unknown field.

The Protobuf message stores values in a `oneof`. Integers retain their signed
width, floats use IEEE 754 values, and a character uses one UTF-16 code unit.
IDs and property keys stay as strings. Each binary document is bounded to 16 MiB.
For both portable formats use sequences from 0 to 2^53−1 and list indices
from 0 to 2^31−1. The binary writer rejects unsupported operations, creation
properties and values before returning any bytes. A native reader must check the version and edit kinds before
interpreting the data. A Protobuf library alone cannot validate a model edit.

| Target | Write a binary journal | Read it |
|---|---|---|
| Java (`vmf-protobuf`) | `VMFJournalProtobuf.write(journal)` | `VMFJournalProtobuf.read(bytes)` |
| C# | `JournalProtobuf.Write(journal)` | `JournalProtobuf.Read(bytes)` |
| TypeScript | `journal.recordFrameProtobuf(base, sequence, edit)` | `journal.replayProtobuf(base, sequence, bytes)` |
| Python | `journal.record_frame_protobuf(base, sequence, edit)` | `journal.replay_protobuf(base, sequence, data)` |

Java and C# return a `ChangeJournal` for the normal sequence-aware replayer.
In TypeScript and Python these callback methods record one frame on a copy. Use
[live recording](#record-a-live-model) for an existing model or a sequence of frames.
The JSON and binary entry points use the same binding.
Neither format stores simulation time or includes a model snapshot.

## TypeScript and Python JSON preview

Both runtimes can record a synchronous edit as one V1 JSON frame and replay
a sequence of frames. The opt-in [sync packages](../advanced/sync/transport/README.md)
use the same documents over gRPC. The following examples use the generated
[Panel model](../examples/journal-interop/src/main/vmf/probe/plant/vmfmodel/Panel.java)
with a checkpoint containing one gauge.

```ts
import { Journal } from "@mihosoft/vmf-runtime";
import { Gauge, Panel, ModelSnapshot } from "./probe/plant/model.g.js";

const base = Object.assign(new Panel(), { id: "panel" });
base.gauges.add(Object.assign(new Gauge(), { id: "gauge-0", levelMm: 0.75 }));
const journal = new Journal<Panel>(ModelSnapshot.registry, "Panel", 1, "base", { wireNames: true });
const text = journal.recordFrame(base, 0, panel => { panel.gauges.at(0).levelMm = 3.45; });
const { model, sequence } = journal.replay(base, 0, text);
```

```python
from vmf_runtime import Journal
from probe.plant.model import Panel, Gauge, ModelSnapshot

base = Panel(id="panel", gauges=[Gauge(id="gauge-0", level_mm=0.75)])
journal = Journal[Panel](ModelSnapshot.registry, "Panel", 1, "base", wire_names=True)

def edit(panel: Panel) -> None:
    panel.gauges[0].level_mm = 3.45

text = journal.record_frame(base, 0, edit)
model, sequence = journal.replay(base, 0, text)
```

In each case `base` still holds 0.75, `model` holds 3.45 and `sequence` is 1.
The callback receives a private copy. The recorder verifies its operations
by replaying them independently before returning the document. An edit with
no operations leaves the sequence unchanged. Supply the expected sequence
on every replay. A `JournalConflict` means a well-formed header or old value
disagrees with the checkpoint. An invalid version, a wrong value kind or
a noncanonical scalar fails validation before that comparison.

Use `recordFrameWithResult` or `record_frame_with_result` when you also need
the verified model and sequence. TypeScript returns `{ text, model, sequence }`
and Python returns `(text, model, sequence)`. The verified model is independent
of both the checkpoint and the callback's working copy.

- Use mutable objects with unique, stable string `@Id` values. Alternatively
  supply a deterministic `idOf` or `id_of` function that also works on copies.
  Every reference target must belong to the containment tree by frame end.
- Both readers accept the portable operations above with
  scalar values or references, including creation records and forward
  references. They use model property names by default. In wire mode
  the gauge's `levelMm` becomes `reading`. Its JSON snapshot key remains
  `level_mm`. Journal type names use journal aliases in either mode.
- A containment edit updates the derived `@Container` property automatically.
  Only the owning edit appears in the journal. Detach a child before moving
  it to a new owner. Creations resolve both scalar and reference keys before
  attaching entries. A multi-index `LIST_SET` can reorder a unique list.
- This subset covers strings, booleans, UTF-16 characters, signed integers
  and exact hexadecimal floats. Sequences and indices must be nonnegative
  integers bounded by the [portable limits](#portable-journal-formats). A JSON `LONG` retains all 64 bits as decimal text.
  Finite values that overflow a `FLOAT` are rejected. Explicit positive
  and negative infinity remain valid.
- Use Java or C# for the full D1–D12 preview. Immutable definitions, external
  codecs, platform-specific collection membership, XML and YAML journals
  are outside this subset. The JSON exchange has no automatic migration or
  persistent history store.

Run `./gradlew :vmf:verifyPortableJournals` locally. The
[packaged exchange](../conformance/journal/exchange.py) checks JSON in both naming
modes. The [schema evolution test](../conformance/protobuf/evolution/README.md)
checks typed Protobuf across all 16 writer and reader combinations and
validates JSON against Draft-07. Neither check needs a service or Sync.
Run `:vmf:verifyCSharpConformance` for the additional Java and C# records.

## Live edits and portable replay

`ChangeRecorder.changes()` exposes live `Change` objects for observation and undo on the original model. Each change refers to the actual affected object. `Change.apply()` takes that object, or the corresponding affected object for a plain value edit. VMF rejects model-valued changes applied to a different instance before assigning any values. Use a `JournalRecorder` from the starting checkpoint for replay on another graph, including edits to nested objects, containment changes, and references.

For a writable scalar on a nongeneric role, the corresponding object can be
another generated implementation of that role. When the value differs, the
target emits its own change. Undo on the original change still acts on its
original object.

The same role can receive recorded edits to scalar lists, maps, and sets.
The edit uses the receiving collection's current values and bounds. Undo
uses the collection that originally recorded the edit.

An ordinary model-list change whose recorded values are all null can also
apply its positions to a writable owner's ordinary list with the same model
property name, even when the element types differ. The receiving list
validates its own bounds and null rules, reports its own displaced values,
and updates its own inverse links.

`VMFJacksonModule` rejects serialization and deserialization of live `Change` objects, but supports `ChangeJournal` directly in JSON, YAML, and XML (`ObjectMapper`, `YAMLMapper`, and `XmlMapper`), producing and reading the same canonical version 1 envelope as `VMFJournalCodec`. Use `VMFJournalCodec.write()` and `VMFJournalCodec.read()` when you want standalone encoding/decoding without configuring a mapper (including hardened DOM parsing for untrusted XML). The envelope preserves ordered transaction sequences and stores stable IDs for affected objects and reference payloads.

The deprecated `ModelDiff.apply(source, diff)` accepts changes bound to the original source. Pass that same source as the first argument. Use a change journal for recorded edits that need to replay from an independent checkpoint.

### Runtime behavior contract

The [portable rules](../conformance/portable/CONTRACT.md#portable-journal-profile)
apply in all four languages. The [extended rules](../conformance/portable/CONTRACT.md#extended-journal-profile)
also cover Java and C# transactions and their richer document formats.
The recorder lifecycle and native listener APIs differ by target.

For modeled VMF change listeners (`vmf().changes()` / `VmfChanges` / `vmfChanges`), all targets follow the portable
contract rules **`E7`–`E9` and `H4`**: listeners on one object run in registration order (`E7`), changes reach the
changed object before ancestors nearest first (`E8`), edits made inside a listener take effect and deliver immediately
(`E9`), and **native history records a listener's edit after the edit that triggered it (`H4`)**, so undoing recorded
changes in reverse order restores the starting state even when a listener edits the same property (avoiding the
reentrant-edit recording inversion seen in EMF's `ChangeRecorder`). Portable journal frames likewise replay the
initiating edit before any nested listener edit.

Raw/direct platform callbacks — JavaBeans `PropertyChangeListener`, C# `AddDirectPropertyListener`, and raw collection
listeners (`VList.addChangeListener` / C# collection `AddListener`) — are outside the modeled listener contract. They
run in source registration order around modeled relays, and an edit made from an earlier raw/direct callback before a
modeled recorder relay runs can appear ahead of the initiating edit in native history (Java+C# conformance pins this
target-specific detail; see [Collection callback order](observing-models.md#collection-callback-order)).

For a modeled or direct callback that opens a recorder during delivery: an already registered recorder relay sees
subsequent edits; a portable recorder opened inside a callback takes its checkpoint from the committed state visible in
that callback and records only later commits.

With deprecated Java and C# recording, stopping inside a scalar callback publishes only
the changes already recorded. The triggering edit is still pending. Stop after the setter
returns to include it. A private journal session rejects a call to stop the legacy recording
immediately. A legacy journal session checks for incomplete history at `finish()` or `Finish()`.

For a reciprocal list edit, a recorder opened inside a source or inverse
callback starts from the graph visible in that callback. When both ends
are already linked, the checkpoint includes that link. The recorder
captures subsequent edits. Copying this checkpoint preserves repeated
list slots, null slots, and the identity membership on the opposite end.
The [paired reciprocal tests](../conformance/opposite-java/ReciprocalConformance.java)
exercise both callback positions and both traversal orders through V1
JSON, XML, and YAML.

1. **Mutation commit.** Use the point where a mutation takes effect to establish
   its order relative to any nested edits. For example, a source-list removal
   must precede an observer's edit to a sibling at its shifted index. Capture
   the operands against the state for that mutation. Preserve the order of
   the live notifications and the native history described in
   [observing model changes](observing-models.md).
2. **Notification completion.** Associate each captured edit with the
   corresponding native history entry. Attaching a single contained child
   records its initial state before a listener can edit it. If that listener
   sets the child's name, the frame contains both the attachment and the
   subsequent rename, in that order. A new model object may also be initialized
   during the notification that introduces it. Its creation definition includes
   initialization that occurs before those mutations become visible to the
   recording. Once an edit to that object is captured separately, the
   definition supplies the state required by that edit's precondition. An
   unrelated nested introduction leaves a pending definition open for further
   initialization. References to pending objects use their stable IDs.
3. **Frame preparation and verification.** Use the edits in the selected native
   group and put the portable operations in the order required to replay their
   effects and preconditions. Move a frozen definition earlier within the frame
   only when an earlier operation or definition requires it. Each new ID has
   one definition. Shared identities, opposite ends, and mutable reference
   cycles must survive replay. Publish a frame after the mutators return and
   verification against an independent replay graph succeeds. A capture or
   verification failure prevents a verified portable frame from being returned
   and leaves the live graph available to inspect.

The Java and C# runtimes use an internal capture component for these phases.
The recorder owns the recording session, maps model properties and IDs to
wire values, and verifies frames on a private graph. A backend can implement
the phases at different points in its mutation and delivery code as long as
the specified callback trace, target's native history, and portable replay results hold.

The Java and C# conformance gate exercises both producers and both readers
with generated models. These cases can be reused to qualify a new runtime.

| Exchange scenario | What the tests check |
| --- | --- |
| Nested scalar in the Java and C# `ObserverOrder` tests | Child and ancestor callbacks see the same sequence. The recording group determines native history order, and both runtimes replay the two writes in mutation order. |
| Scalar list and ordered scalar set followed by a callback's scalar write | The list enters native history after its recording group's callbacks. A later observer sees that entry, and V1 replays the list commit before the scalar write in either registration order. |
| Managed scalar map and unordered scalar set followed by a callback's scalar write | Native history follows the recording relay. With the prepared VCollections dependency, Java V1 retains the collection commit before callback edits even when the callback precedes the recording relay. |
| A direct managed map or unordered scalar set callback edits the same collection | C# and Java with prepared VCollections replay the original edit before the reentrant edit. The map retains the intermediate key value, and the set records both membership changes. |
| Membership journal `scalar-list` and positional journal nested list, slot, and membership | Native history preserves its established order. A portable frame retains the initiating edit before the nested edit that depends on it, including aliases and inverse links after replay. |
| Ordinary containment `transfer-source-*` | Source removal precedes the nested replacement that uses the shifted list. Destination addition restores ownership in the same frame. The cases cover local, recursive, and direct collection observers. |
| Ordinary containment unordered-set reentry | When an adoption callback moves the same child again, the portable frame replays the first adoption before its nested removal. Both observer scopes preserve native callbacks and end with the child held by the final owner. |
| Reciprocal source reassignment | When an observer on the former owner replaces a sibling at its shifted index, a portable frame removes the departing endpoint before that edit. Both setter-driven and list-driven cases cover local, recursive, and direct collection callbacks. |
| Creation journal `independent-observer-init`, `dependent-observer-init`, and `cross-*` | Independent and dependent introductions freeze at the appropriate boundary. Replay checks later writes, shared identity, and cycles. The `cross-*` cases exchange JSON, YAML, and XML. |
| Collection creation | Managed map and set entries retain their initial values, including present nulls and typed keys. |
| Scalar journals and `PublishFrame` tests | Frame grouping and sequence numbers survive exchange. Invalid replay preconditions are rejected. Writes and uncaught failures during verified publication prevent a frame from being returned. |

Run `./gradlew :vmf:verifyCSharpConformance` to generate and exchange these
fixtures. The task writes the documents under `conformance/build/interchange`.
The [multi-target design](multi-target-codegen.md#adding-a-target-language) describes
how to qualify portable capabilities for another backend.

## Seek through history

Use `JournalHistory` from `vmf-runtime`. The previous Java name `History` remains a deprecated alias. Pass it a checkpoint and its journal as Java objects. It copies the checkpoint on registration and returns a fresh model on each seek.

```java
JournalHistory<Document> history = new JournalHistory<>(binding);
history.addSegment(checkpointId, checkpoint, journal);
Document atSequenceOne = history.seek(1);
```

Supply segments from one timeline. Each covers its base sequence through its final transaction. `seek` uses the latest checkpoint whose segment covers the requested sequence and replays the required prefix. `Transaction.undo()` remains the live operation on a recorded transaction. Applications can supply checkpoints and journals entirely in memory or load them using the optional `vmf-jackson` module.

### Export adjacent segments

Use `compose` when a checkpoint rotation splits one timeline into several journals.
Register the verified checkpoints as for `seek`. Pass the IDs that your application
guarantees refer to the same logical objects across the entire timeline.

```java
var history = new JournalHistory<Rack>(binding);
history.addSegment("c0", initialRack, firstJournal);
history.addSegment("c3", emptyRack, nextJournal);
ChangeJournal combined = history.compose(Set.of("b"));
Rack result = JournalReplayer.replay(initialRack, binding, "c0", combined);
```

In C# with `Mihosoft.Vmf.Runtime` 0.5.0-preview.4 or later, use the same binding mode.

```csharp
var history = new JournalHistory<Rack>(binding, ModelSnapshot.Registry);
history.AddSegment("c0", initialRack, firstJournal);
history.AddSegment("c3", emptyRack, nextJournal);
ChangeJournal combined = history.Compose(["b"]);
var result = JournalReplayer.Replay(initialRack, binding, "c0", combined, ModelSnapshot.Registry);
```

Suppose the first journal adds meter `b` at 2.5, changes its reading to 3.75 and
removes it. The next journal starts from the empty rack and introduces `b` at 5.75.
Replay from `c0` still holds the detached meter. Composition replaces the second
definition with a checked edit from 3.75 to 5.75 and a reference to `b` in frame 4.
If the initial checkpoint already contained `b`, no creation is needed.

Composition uses every registered segment in sequence order. Each must replay
independently, begin exactly where the previous one ends and agree with its final
graph. A gap, overlap, unlisted ID collision, change of concrete type or edit to
an immutable value fails the export. An empty set allows only fresh IDs. Ordinary
replay still rejects duplicate definitions, including duplicates within a segment.

The result uses the earliest checkpoint and the existing V1 format. Composition
checks the graph after each rewritten frame on private copies. The original
checkpoints and journals stay available for seeking or retrying. Use the same
property key mode for all segments and readers. The [shared tests](../conformance/java/JournalCompositionConformance.java)
exchange both modes in JSON, YAML and XML.

## External values

VMF graph copies share external values and external list elements. Journals and history accept external values when the binding supplies a codec for their exact runtime class. The standard registry includes `java.util.UUID` with the wire codec ID `java.uuid/v1`.

To add a value type, keep a registry on the binding and return it from `valueCodecs()`.

```java
private static final JournalValueCodecs VALUES = JournalValueCodecs.standard()
        .withImmutable("example.distance-mm/v1", Distance.class, Distance::toWire, Distance::fromWire);

@Override
public JournalValueCodecs valueCodecs() {
    return VALUES;
}
```

Registration asserts deep immutability, including everything reachable through the value. The encoder and decoder must be deterministic and side-effect free. The canonical Unicode text must round-trip to an equal value of the same exact class. Keep the codec ID and encoding stable for readers of existing journals and supply the same registry for recording, replay, and seeking. An immutable quantity can encode its magnitude and unit in its own codec. To use mutable input, convert it to an immutable value before storing it in the journaled model. Journal codecs run in the core runtime. Checkpoint serialization uses its own configuration, such as a Jackson module for the model's value types.

With an in-memory checkpoint from a generated model, Java and C# can record,
replay, and seek using the journal codec for the external value. Reading or
writing a checkpoint document uses the snapshot codec configured for that
value.

## Journal document formats

The default `write(journal)` and `read(document)` overloads use canonical JSON. Pass `VMFDocumentFormat.YAML` or `VMFDocumentFormat.XML` to select another format. The journal and its model checkpoint may use different formats.

```java
String yaml = VMFJournalCodec.write(journal, VMFDocumentFormat.YAML);
ChangeJournal fromYaml = VMFJournalCodec.read(yaml, VMFDocumentFormat.YAML);

String xml = VMFJournalCodec.write(journal, VMFDocumentFormat.XML);
ChangeJournal fromXml = VMFJournalCodec.read(xml, VMFDocumentFormat.XML);
```

YAML uses the same envelope keys, value types, and ordered sequences as JSON. Quote strings that resemble numbers, booleans, or null when editing a journal by hand. Journals reject YAML aliases.

XML uses a `vmf-journal` root in place of the `format` field. Lists use explicit wrappers such as `<transactions><transaction>…</transaction></transactions>`. Creation properties are ordered `property` elements with `name` and `values` children. Null text uses `<text null="true"/>`. Strings that XML cannot preserve verbatim, such as control characters or carriage returns, use an `encoding="base64"` attribute and UTF-8 bytes. The XML reader rejects document type declarations.

All three formats encode the same version 1 records and use the same validation rules.

## Version 1 JSON

```json
{
  "format": "vmf-journal",
  "version": 1,
  "model": { "id": "document", "version": 1 },
  "root": "doc-1",
  "base": { "checkpoint": "checkpoint-40", "sequence": 40 },
  "transactions": [
    {
      "sequence": 41,
      "operations": [
        {
          "kind": "SET",
          "target": "doc-1",
          "property": "title",
          "indices": [],
          "before": [{ "kind": "STRING", "text": "Draft" }],
          "after": [{ "kind": "STRING", "text": "Revised document" }],
          "created": []
        }
      ]
    }
  ]
}
```

- Transactions have consecutive sequence numbers. In JSON, write sequences and indices
  as unsigned integer tokens. For zero use `0`. Readers reject `-0`, `0.0` and `0e0`
  in those positions. Operation order is the order of the array.
- `SET` takes one old and one new value. List operations pair strictly increasing zero-based `indices` with their values. `LIST_ADD` indices are in the resulting list. `LIST_REMOVE` and `LIST_SET` indices are in the preceding list.
- `REFERENCE` values store persistent IDs in `text`. Scalar tags are `NULL`, `STRING`, `BOOLEAN`, `BYTE`, `SHORT`, `INT`, `LONG`, `FLOAT`, `DOUBLE`, and `CHAR`. `NULL` uses JSON null. Other values use JSON strings. Integers use signed decimal notation, `CHAR` uses an unsigned decimal UTF-16 code unit, and floating-point values use Java's exact hexadecimal spelling with `NaN`, `Infinity`, and `-Infinity` for special values.
- A `created` entry contains `id`, `type`, and `properties`, keyed by stable property name. Scalar initial properties have a singleton value array. List properties have an ordered value array. Creation records allocate new objects at their first introduction. Link values use IDs for both new and existing objects.
- With generated bindings, include every stored initial property, including the model ID,
  defaults and empty collections. Omit derived container links. The creation ID alone
  cannot substitute for a missing property. Custom Java and C# factories can still
  supply initial values for omitted mutable fields.

The journal supports forward replay of mutable generated VMF graphs with stable IDs, containment, internal references, scalars, lists, managed maps and sets. References must resolve within the containment tree at each transaction boundary. The binding handles concrete factories and stable property keys.

## External values

An external value includes its registered codec ID. For example, a UUID journal value is `{"kind":"EXTERNAL","text":"980e13c6-84a0-49d6-821d-737269635aef","codec":"java.uuid/v1"}`. The replayer resolves the codec through the supplied binding. Codecs are identified by wire IDs supplied by the application. Replay rejects unknown codec IDs, noncanonical payloads, and values that cannot be assigned to the model property.

## Managed maps

A managed map edit stores the affected entries before and after one native map mutation. The wire key is a string and the value uses the built-in scalar tags. Keys and string values follow the journal’s Unicode validation, which rejects unpaired UTF-16 surrogates. Each key appears at most once in each entry array. A key present in both arrays is replaced. An addition only has an after entry and a removal only has a before entry. A present null has an explicit `NULL` value. The following operation replaces a present null and adds a second key in the same edit.

```json
{
  "kind": "MAP_EDIT",
  "target": "device-1",
  "property": "readings",
  "beforeEntries": [
    { "key": "temperature", "value": { "kind": "NULL", "text": null } }
  ],
  "afterEntries": [
    { "key": "temperature", "value": { "kind": "INT", "text": "21" } },
    { "key": "humidity", "value": { "kind": "INT", "text": "42" } }
  ]
}
```

Replay checks the old values and the absence of newly inserted keys before applying the edit. Every after value must match the declared map value type. Entry arrays preserve the order supplied by the recorded map event. When allocating a newly introduced object, the creation record carries a `mapProperties` array of records with `name` and `entries` fields. Each record contains the complete initial map, including an empty array for an empty managed map. Scalar and list properties continue to use the `properties` field.

Map edits identify entries by key. Native undo restores the previous mappings. For the Java insertion-ordered implementation, undoing a removal can append the restored key after entries that survived the removal. Forward journal replay from the recorded checkpoint preserves the insertion order of the edited map, and the recorder verifies this order against its replay shadow at transaction boundaries.

### Typed keys, unordered sets, and keyed model entries

A `SET_EDIT` names the target and property and gives two arrays of typed scalar values, `before` for removed members and `after` for added members. Membership must be unique and the arrays must be disjoint. Replay requires all removed members to be present and all added members to be absent. Set equivalence ignores iteration order. Ordered unique lists retain the positional list operations.

A `TYPED_MAP_EDIT` uses `beforeEntries` and `afterEntries`. Each entry contains a `typedKey` and a `value`, both in the journal's existing `kind` and `text` scalar format. For example, an integer key of 7 is encoded as `{"kind":"INT","text":"7"}`. Null map values remain distinct from missing keys. Floating-point keys require the extended profile because targets disagree on the distinction between positive and negative zero. New object snapshots may carry `typedMapProperties` with named entry arrays and `setProperties` with named member arrays.

A keyed containment list persists its entry objects in list order. The lookup uses the recorded entry properties, so a key edit and an entry move remain ordinary property and list changes. Give each mutable entry its own stable journal ID and keep business keys separate from journal IDs when allowing key edits. Mutable reference targets must belong to the checkpoint containment tree at publication boundaries.

### Unique model references

Ordered reference edits use the existing list operations with target IDs and positions. Unordered edits use `REF_SET_EDIT`. Its `before` and `after` arrays contain the distinct IDs removed and added. Its `indices` array is empty. A newly attached target can carry creation records. Replay accepts an equivalent unordered checkpoint that enumerates members in a different order and rejects missing or already-present targets.

### Application type and property bindings in C#

C# bindings can use `WithObjectTypes(getType, create)` to give creation
records application type names and use an application factory. The registered C#
model types still come from the snapshot registry. Mutable factories must return
a fresh instance with the specified journal ID and type. An optional immutable
factory may register the object returned by its initializer under an application
ID before returning that same object. Checkpoint IDs must already survive the
ordinary checkpoint copy.

Pass `WithPropertyName(getPropertyName)` to supply the inbound half of a custom
property mapping. The incoming wire key must round-trip through the outbound
property key, as in Java. An inbound alias alone cannot migrate a journal. C#
bindings without an inbound mapping still resolve keys by scanning the model's
outbound keys. Journal bindings do not change snapshot type or field names.

### Immutable references

Use reference-mode checkpoints when a model shares immutable objects. The snapshot preserves aliases within the document. For journal replay, `JournalBinding.id(object)` must return the same ID after loading that checkpoint. Two different notes can have equal contents and still need distinct IDs. A persisted ID field or an application identity table can supply them.

The journal writes an immutable target as `{"kind":"IMMUTABLE_REFERENCE","text":"note-3"}`. A new target carries a creation record with its complete properties. Replay builds nested values first, then shares the resulting instance wherever that ID occurs.

If the existing `create(type, id)` factory returns an immutable prototype for the wire type, VMF obtains its generated builder automatically. A binding that keeps IDs outside the model can register the completed instance during construction.

```java
@Override
public VObject createImmutable(String type, String id, Function<Builder, VObject> initialize) {
    if (!type.equals("note")) throw new IllegalArgumentException("Unknown immutable type " + type);
    VObject note = initialize.apply(Note.newBuilder());
    idsByInstance.put(note, id); // an IdentityHashMap
    return note;
}
```
