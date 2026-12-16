# VMF Protobuf v1 compatibility fixtures

The catalog is the Java Workshop snapshot from the 0.5.1 development line.
It includes explicit false and zero, negative zero, packed signed 64-bit values,
UTF-8, an empty tag, and a contained tool with three references to its identity.
The item is the same tool sent independently with declared root `Item`. The
variant wraps a `Tool` and no ID is necessary for this message.

These are unframed messages. Keep the fixtures independent of schema and test
regeneration. A reader must still read these bytes and the canonical writer
must reproduce them. Add a separate corpus for an incompatible revision.
`:vmf:verifyProtobufJava` checks both directions, then passes the pinned catalog
to the other readers including generated C++. The portable scenarios cover
additional byte vectors, including immutable aliases and cleared defaults.
