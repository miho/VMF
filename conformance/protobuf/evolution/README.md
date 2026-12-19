# Editing snapshots and resuming recordings across schema revisions

Run `./gradlew :vmf:verifyProtobufEvolution` or
`./gradlew :vmf:verifyProtobufEvolutionCpp` from the checkout.
See the [compatibility guide](../../../docs/protobuf-and-grpc.md#test-both-directions-before-deploying-a-schema-change)
for the expected results and native tools.

[GenerateVersions.java](GenerateVersions.java) recreates the first lock,
checks that an incompatible update leaves it intact, then retires the changed
field on a copy. Both results must match the checked-in locks. Keep the v1
declarations, lock and archived bytes in [verify.py](verify.py) fixed when
changing the generator. The two versions deliberately have identical
qualified names. Compile and run them separately.

## Replay a recording on a renamed property

The [original Panel](../../../examples/journal-interop/src/main/vmf/probe/plant/vmfmodel/Panel.java)
and [revised Panel](v2/Panel.java) share a journal binding. The revised model
renames `levelMm` to `heightMm` and keeps the JSON name `level_mm`.
Field number 2 keeps the Protobuf value
readable. The journal alias `reading` keeps both the creation and the subsequent
edits readable. The new `location` field on the root survives replay.

The [.NET 0.5.0 document](../../journal/fixtures/panel-0.5.0.json) is historical.
The binary starting point is a new encoding of the matching model at sequence 40.
The generator assigns tags on the original declaration, then updates that
mapping for the revision in the build directory. The fixed starting bytes in `verify.py`
guard against tag drift. Each Java, C#, TypeScript and Python reader replays
the entire recording on both revisions. All 16 writer and reader pairs resume
after frame 41 and again after frame 42. Frame 42 changes a reading and puts it
back. The checkpoints therefore have identical model bytes and distinct
positions. The driver checks the output of every step against `protoc`.
Only the derived suffixes get new checkpoint IDs.

[SchemaCheck](SchemaCheck.java) writes the Draft-07 schema for each model revision
to `core/build/protobuf/evolution/schemas/<version>/Panel.schema.json`. The same
file validates JSON from all four runtimes. The journal fixtures use the
[shared edit schema](../../../resources/schema/journal-v1.schema.json).

All four writers must match the [typed first frame](../../journal/fixtures/panel-41.textproto)
encoded by `protoc`. Java and C# encode the archived operations. TypeScript and
Python record live edits. All 16 writer and reader pairs replay the resulting
bytes on the revised model. The [JP6 checks](../../portable/CONTRACT.md#portable-journal-profile)
also feed valid extended JSON to Java and C#. Their binary writers must reject
an unordered set edit, a creation carrying a set, a registered external value
and a sequence beyond the portable range without returning partial bytes.
The optional C++ consumer reads the typed value
directly from the generated `vmf.journal.v1.Journal` message.

The VMF editors accept `--replay input.pb checkpoint-id sequence journal.json output.pb`.
Use a `.pb` journal for binary replay or append a filename for JSON snapshot output.
The optional C++ editors accept `--panel input.pb output.pb`. They consume the
final snapshot, change one reading to negative zero and preserve the new field,
even when the original schema treats it as unknown.

## Adding an inventory editor

1. Build one executable or script for each revision and register its command
   and environment in `clients()`. The test driver passes an output directory
   followed by the paths of the input snapshots.
2. Read each `demo.stock.Inventory`. Check that the selected item is the
   first contained item by identity. Increment the count once and write the
   result under its input filename in the output directory.
3. For an input named `reject-*`, confirm the unknown variant and continue
   without writing a reply. Fail the process on any other error.
4. Use the VMF projection for model runtimes. For a native editor that
   preserves unknown fields, verify the reply with the original descriptor,
   as the [C++ example](editor.cpp) does.

The driver exchanges every sender's output with each editor of the other
revision. It checks each reply independently with `protoc`, then has the
original sender open, edit and save it again.
