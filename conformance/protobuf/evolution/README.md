# Editing an inventory across schema revisions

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

## Adding an editor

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
