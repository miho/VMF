# Synchronize a workflow with a diagram over gRPC

A workflow editor adds an Inspect step between Pack and Ship. A separate Python
process shows the new step as a vertex. The diagram editor changes Ship to
Dispatch and draws an arrow back to the first step. The workflow editor receives
the label and the link as a journal reply. The two editors keep their own layout.

This is a **snapshot preview** for a pair of cooperating editors. Both start
from the same workflow checkpoint. One editor proposes changes at a time.

## Run it

From the checkout use JDKs 11 and 17, .NET 10, Python 3.12 with pip and Node 24
with npm. Start Gradle with JDK 17. On Windows use `gradlew.bat`.

```sh
./gradlew :vmf:verifySyncGrpc
./gradlew :vmf:verifyPackedSync
```

The first task compiles the service with `protoc` and runs the following checks.

- **Journal exchange.** Each of Java, C#, TypeScript and Python records a gauge
  attachment and a reading change. Every runtime replays every writer's original
  JSON, first with model property names and then with journal wire names. The
  [driver](../../../conformance/sync/exchange.py) also checks an old-value conflict
  after the insert and feeds malformed journals to both new readers. Both
  replay and reproduce the [scalar journal](../../../conformance/fixtures/scalar-journal.json)
  with a 64-bit integer, signed zero, a subnormal float and a UTF-16 code unit.
  All four readers apply the same containment swap. The [Stock cases](../../../conformance/sync/stock_cases.py)
  check keyed creation, derived containers, moves, duplicate rejection and
  sparse permutations in TypeScript and Python.
- **Live editors.** The [TypeScript client](client.ts) sends proposals to a
  [Python server](server.py) over a bidirectional stream. It discards the first
  reply, reconnects, retries, removes Inspect and tests a stale request.
  The [Java](java/WorkflowClient.java) and [.NET](csharp/Program.cs) clients
  each use a fresh server, rename Pack and verify the reverse update and cycle.
  The server binds to an ephemeral loopback port and stops after each client.

The second task installs the local npm packages and Python wheels into an
isolated consumer. Python proposes a cycle with a forward reference.
TypeScript replaces one of the activities. Both readers preserve the cycle.

## What crosses the network

Only the [workflow](../src/main/vmf/probe/workflow/vmfmodel/Workflow.java)
is shared. Its root ID is `workflow`, its model is `Workflow` version 1 and
its checkpoint is `plan-1` at sequence 0. Activity codes are stable IDs.
Change the title to rename an activity. The Python process reconciles its
private diagram with the received workflow and uses the existing
[local mapping](../python/workflow_demo.py) to propagate edits back.

The [service](sync.proto) sends a generated [JournalPacket](../src/main/vmf/probe/transport/vmfmodel/JournalPacket.java)
in each direction. Its locked Protobuf field 1 holds one UTF-8
[V1 JSON journal](../../../docs/change-journal.md#typescript-and-python-json-preview).
The outer schema and the inner journal grammar have separate compatibility rules.
Use `:vmf:updateSyncWireLock` only for intentional envelope changes.

| Step | Sender | Receiver |
|---|---|---|
| Propose | `prepare` edits a private working copy. The visible checkpoint stays at 0. | Replay the proposal against sequence 0 and check old values. |
| Respond | Keep the exact pending request until the reply validates. | `receive` records the diagram's reply against sequence 1. Commit both edits at 2 and cache the reply. |
| Confirm | `confirm` replays the reply against the proposed state. The visible model advances to 2. | An identical retry of the latest request returns the cached reply without invoking the editor again. |
| Continue | A new proposal starts at 2. | If there is no reply edit, return a journal with an empty transaction array at 3. |

The Python and TypeScript `JournalSession` APIs live in the optional sync
packages. The [runtime journal APIs](../../../docs/change-journal.md#typescript-and-python-json-preview)
are usable without gRPC. Java and .NET use their existing recorders on
private working copies and validate the reply sequence before replay.
A session checks the initial sequence and checkpoint on construction.
It keeps the independently verified replay, so retaining an object from an
edit callback cannot modify the session's committed graph.

## Failure and lifetime

- A malformed header or incorrectly encoded old value fails with
  `INVALID_ARGUMENT`. Conflicting well-formed old values,
  a wrong checkpoint or stale sequence fail with `FAILED_PRECONDITION`.
  These failures leave the committed model and diagram intact.
- After a lost reply or deadline, resend the exact `pending` document.
  Use `reject()` only after a definite refusal. If the receiver restarted or
  advanced beyond its one-reply window, reload a common checkpoint.
- Each session has one writer and lives in memory. Serialize access and keep
  response callbacks synchronous. Stage external effects separately until
  replay succeeds. The example stages a private diagram before publishing it.
- A session copies and verifies graphs for each exchange. Applications must
  provision the same initial checkpoint and keep packets within the 4 MiB
  receive limit. Durable deduplication, offline merge, concurrent writers,
  checkpoint transfer and authentication are outside this preview. The
  example uses plaintext loopback only.
