# Recover a workflow and synchronize edits over gRPC

The TypeScript workflow editor connects to a Python diagram editor. It downloads
the current workflow, adds an Inspect step between Pack and Ship and sends the changes.
The diagram editor renames Ship to Dispatch and draws an arrow back to the
first step. Both editors see the cycle. Each keeps its own selection and layout.

This **snapshot preview** uses one authoritative server and one writer at a time.
All four example clients can start without a local copy by calling `GetCheckpoint`.

| Target | Starting from a checkpoint | Catching up an existing session |
|---|---|---|
| [Java](java/WorkflowClient.java) | `JournalSession.fromCheckpoint` | `session.recover(value)` |
| [C#](csharp/Program.cs) | `JournalSession<T>.FromCheckpoint` | `session.Recover(value)` |
| [TypeScript](client.ts) | `JournalSession.fromCheckpoint` | `session.recover(value)` |
| [Python](../../../conformance/sync/recovery.py) | `JournalSession.from_checkpoint` | `session.recover(value)` |

When configured with a database, the [Python example server](server.py) uses
the `persist` hook to save the workflow, private diagram, edit count and last
request and reply in one SQLite transaction. Each sync package leaves
storage and transport to the application.

## Run the checks

Use JDKs 11 and 17, .NET 10, Python 3.12 with pip and Node 24 with npm.
Start Gradle with JDK 17. On Windows use `gradlew.bat`.

```sh
./gradlew :vmf:verifySyncGrpc
./gradlew :vmf:verifySync
./gradlew :vmf:verifyPackedSync
```

The first task compiles the service schema with `protoc` and runs the following checks.

- **Live editors.** The [TypeScript client](client.ts) downloads a graph,
  retries after losing a reply, catches up an offline replica and continues
  editing at sequence 2. Its selected vertex stays at the same coordinates.
  [Java](java/WorkflowClient.java) and [C#](csharp/Program.cs) each start two
  editors at sequence 40. One misses two frames, recovers at 42 and sends a
  fresh edit. The two editors agree on the cycle and all values at 43.
- **Restarts.** The [recovery test](../../../conformance/sync/recovery.py)
  forces one SQLite write failure and restarts the server twice after abrupt
  termination. Python retries the last request after a simulated lost reply.
  Fresh Java and C# clients start at sequences 2 and 3 respectively. A Python
  session catches up after missing three frames and the final edit reaches
  sequence 5. Only the local database survives each server restart.
- **Journal exchange.** The [driver](../../../conformance/sync/exchange.py)
  runs all 16 writer and reader combinations for both model and journal wire
  names, checks a multi-index swap and distinguishes malformed documents from
  conflicts. TypeScript and Python reproduce the [scalar journal](../../../conformance/fixtures/scalar-journal.json)
  and run the [Stock cases](../../../conformance/sync/stock_cases.py) for keyed
  creation, derived containers, moves, duplicates and permutations.

The second task runs the local mapping checks and exercises the
[Java](../../../conformance/sync/JournalSessions.java) and
[C#](../../../conformance/sync/JournalSessions.cs) sessions without a network.
The third installs local npm packages and Python wheels into an isolated
consumer. Together they check recovery, graph isolation, retries and cyclic
creation against the [portable session contract](../../../conformance/portable/CONTRACT.md#journal-sessions-preview).

## Checkpoint contract

The [service](sync.proto) exposes two calls.

| RPC | Payload | When to use it |
|---|---|---|
| `GetCheckpoint` | `CheckpointRequest` → `WorkflowCheckpoint` | Bootstrap a client or catch up after missing frames. |
| `Exchange` | Stream of `JournalPacket` in each direction | Send one proposal at a time and verify its reply. |

The [workflow model](../src/main/vmf/probe/workflow/vmfmodel/Workflow.java)
defines the checkpoint as a typed Protobuf message. The `state` field contains
a complete VMF workflow. The `model`, `version`, `root`, `checkpoint` and
`sequence` fields identify its journal position. This example pins the model
to `Workflow` version 1, root ID `workflow` and checkpoint ID `plan-1`.
The checkpoint ID identifies a common history. Keep it stable as the sequence
advances. Use a new ID when replacing the history and explicitly bootstrap
new sessions for that history.

The server captures the graph and position under one lock. A request for an
unknown root returns `NOT_FOUND`. Activity codes are stable IDs. Change the
title to rename an activity. The [local mapping](../python/workflow_demo.py)
reconciles the private diagram with the workflow.

The existing [JournalPacket](../src/main/vmf/probe/transport/vmfmodel/JournalPacket.java)
still carries one UTF-8 [V1 JSON journal](../../../docs/change-journal.md#typescript-and-python-json-preview)
in field 1. The workflow and packet schemas have separate wire locks. Use
`:vmf:updateSyncWireLock` only for intentional schema changes.

## Recover an existing session

The client supplies its own model binding, history ID and expected root ID.
Each adapter converts the received workflow and position into a
`JournalCheckpoint`. All targets accept sequences from 0 through
9,007,199,254,740,991 so JavaScript can represent them exactly.

Java accepts V1 reader and writer functions. This example uses the optional
`vmf-jackson` module. The sync library itself depends only on the VMF runtime.

```java
var binding = JournalBinding.forModel("Workflow", 1, Workflow.class);
var session = JournalSession.fromCheckpoint(binding, "plan-1", "workflow", download(),
        VMFJournalCodec::read, VMFJournalCodec::write);
boolean changed = session.recover(download());
```

C# uses the generated registry and the runtime's `JournalJson` codec.

```csharp
var binding = ModelSnapshot.CreateJournalBinding("Workflow");
var session = JournalSession<Workflow>.FromCheckpoint(
    ModelSnapshot.Registry, binding, "plan-1", "workflow", await Download());
bool changed = session.Recover(await Download());
```

In [TypeScript](../../../typescript-sync/README.md) and
[Python](../../../python-sync/README.md) the journal already holds the history ID.

```ts
const session = JournalSession.fromCheckpoint(journal, "workflow", await fetchCheckpoint());
const changed = session.recover(await fetchCheckpoint());
```

```python
session = JournalSession.from_checkpoint(journal, "workflow", from_wire(packet))
changed = session.recover(from_wire(newer_packet))
```

- `checkpoint()` returns a detached copy of committed state and its position.
  A pending proposal stays private.
- `recover` validates the graph before installing it and returns true for a
  newer checkpoint. An identical checkpoint returns false and retains the
  last retry. A rollback, a different graph at the same sequence, a different
  history or an invalid graph fails without changing the session.
- A session with a pending proposal refuses recovery. After a deadline or
  disconnect, reconnect and resend the exact `pending` document. Confirm a
  verified reply. Use `reject()` only for a definite refusal. Keep unresolved
  local intent separately if the retry window has expired. Inspect the
  authoritative state before deciding whether to reapply it.
- Reconcile the recovered model with the local view by stable IDs. An old
  model object belongs to the previous snapshot. The example preserves
  diagram vertex identity and layout through the mapping.

## Save a result before acknowledging it

The receiver's synchronous persistence callback gets a detached checkpoint
and the exact reply. Capture the request in the callback and save all three
together. A thrown exception aborts publication. C# also requires an explicit
success result. Return `true` only after the save completes.

```java
String reply = session.receive(request, this::respond,
        (next, text) -> store.save(next, request, text));
```

```csharp
string reply = session.Receive(request, Respond,
    (next, text) => store.TrySave(next, request, text));
```

Use synchronous edits and storage callbacks. The session keeps one retry
in memory. An application that needs retries after restart restores the
last request and reply alongside its checkpoint, as the Python server does.

## Restart the server

With the generated models and packages on the same Python path as
`:vmf:verifySyncGrpc`, run `python examples/sync/transport/server.py PATH_TO_DATABASE`.
It prints its ephemeral loopback address. Reuse the same SQLite file after a
restart. An empty store starts with Pack and Ship at sequence 0.

The example stages the diagram, verifies the proposal and reply on private
graphs, and calls the synchronous `persist` hook before publishing either
edit. The hook receives a detached checkpoint and the reply. A SQLite
transaction saves the Protobuf bytes, the private drawing, the edit count
and the exact last request and reply together. A failed write returns
`UNAVAILABLE` without advancing either editor. After a restart, the latest
identical request gets its saved reply without another diagram edit.
The store is local to one server and contains private model data.

Malformed journals return `INVALID_ARGUMENT`. Conflicting old values, a wrong
checkpoint or a stale sequence return `FAILED_PRECONDITION`. Each RPC message
must fit within 4 MiB. The server checks the resulting snapshot and reply
before saving. This loopback example uses plaintext. Authentication, multiple
writers, offline merge, client-side persistence and an unbounded retry log
are outside this preview.
