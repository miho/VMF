# Recover a workflow and synchronize edits over gRPC

The TypeScript workflow editor connects to a Python diagram editor. It downloads
the current workflow, adds an Inspect step between Pack and Ship and sends the changes.
The diagram editor renames Ship to Dispatch and draws an arrow back to the
first step. Both editors see the cycle. Each keeps its own selection and layout.

This **snapshot preview** uses one authoritative server. It accepts
[multiple authenticated writers](#edit-with-two-authenticated-writers) or
a single anonymous editor on plaintext loopback. Keep one writer per client file.
All four example clients can start without a local copy by calling `GetCheckpoint`.

| Target | Starting from a checkpoint | Catching up an existing session |
|---|---|---|
| [Java](java/WorkflowClient.java) | `JournalSession.fromCheckpoint` | `session.recover(value)` |
| [C#](csharp/Program.cs) | `JournalSession<T>.FromCheckpoint` | `session.Recover(value)` |
| [TypeScript](client.ts) | `JournalSession.fromCheckpoint` | `session.recover(value)` |
| [Python](../tests/recovery.py) | `JournalSession.from_checkpoint` | `session.recover(value)` |

When configured with a database, the [Python example server](server.py) uses
the `persist` hook to save the workflow, private diagram, edit count and the
writer's last request and reply in one SQLite transaction. Each sync package leaves
storage and transport to the application.

## Run the checks

Use JDKs 11 and 17, .NET 10, Python 3.12 with pip, Node 24 with npm and
OpenSSL 3 or newer on PATH for temporary certificates.
Start Gradle with JDK 17. On Windows use `gradlew.bat`.

```sh
./gradlew :vmf:verifySyncGrpc
./gradlew :vmf:verifySync
./gradlew :vmf:verifyPackedSync
./gradlew :vmf:verifyPackedSyncGrpc
./gradlew :vmf:verifySyncAot
```

The first task compiles the service schema with `protoc` and runs the following checks.

- **Live editors.** The [TypeScript client](client.ts) downloads a graph,
  retries after losing a reply, catches up an offline replica and continues
  editing at sequence 2. Its selected vertex stays at the same coordinates.
  [Java](java/WorkflowClient.java) and [C#](csharp/Program.cs) each start two
  editors at sequence 40. One misses two frames, recovers at 42 and sends a
  fresh edit. The two editors agree on the cycle and all values at 43.
- **Restarts.** The [recovery test](../tests/recovery.py)
  forces one SQLite write failure and restarts the server twice after abrupt
  termination. Python retries the last request after a simulated lost reply.
  Fresh Java and C# clients start at sequences 2 and 3 respectively. A Python
  session catches up after missing three frames and the final edit reaches
  sequence 5. Only the local database survives each server restart.
- **Client recovery.** The [process test](../tests/client_recovery.py)
  kills the Python client before sending and after a server commit. It restarts
  both ends, retries the original request, tests failed writes and archives an
  unresolved edit after another request has displaced the cached reply.
  It also checks read-only inspection, a definite refusal and a replacement
  server database with the same initial graph.
- **Cross-language recovery.** The [shared test](../tests/durable_clients.py)
  stops the RPC before the server applies the proposal and again after commit
  but before acknowledgment. At each boundary it verifies the saved document
  and kills the client. Every runtime retries every writer's file. The test
  checks one server edit, graph identity, failed confirmation and archive
  writes, stale writers, removed files and damaged records.
- **Authenticated writers.** The [mutual TLS test](../tests/secure_writers.py)
  waits for all four client processes to submit at sequence 0 before letting
  any proposal commit. One wins and the other three archive their original
  edits after explicit resolution. All four converge at sequence 2.
  Another check kills each client after commit and before acknowledgment.
  The authority restarts with a new CA and new keys. Each client rejects
  the old trust configuration, recovers its own reply and catches up to
  sequence 5. The test also checks rollback, stale authority writes,
  certificate identity, writer removal and cross-language retries.

The second task runs the local mapping checks and exercises the
[Java](../../../conformance/sync/JournalSessions.java) and
[C#](../../../conformance/sync/JournalSessions.cs) sessions without a network.
The third installs local npm packages and Python wheels into an isolated
consumer. Together they check recovery, graph isolation, retries and cyclic
creation against the [portable session contract](../../../conformance/portable/CONTRACT.md#journal-sessions-preview).

Run `./gradlew :vmf:verifyJournalExchange` separately for the [portable journal
checks](../../../conformance/journal/exchange.py). They use the runtime packages alone.

### Verify the installed clients

`verifyPackedSyncGrpc` reruns the authenticated scenarios against an
[independent Java consumer](maven/build.gradle) and [fresh installations](../tests/packed_transport.py)
of the three NuGet packages, three npm tarballs and three wheels. Java
resolves staged Maven POMs and jars. The Python server uses the same
installed wheels as the Python client. No registry upload is involved.

`verifySyncAot` requires the [native toolchains](../../../conformance/aot/README.md).
It runs the same packaged scenarios with the Java client compiled by
GraalVM Native Image and the C# client compiled by .NET NativeAOT.
Node and Python still run their normal clients. The JVM and managed .NET
checks run separately so both execution modes have to work.

## Checkpoint contract

The [service](sync.proto) exposes two calls.

| RPC | Payload | When to use it |
|---|---|---|
| `GetCheckpoint` | `CheckpointRequest` → `WorkflowCheckpoint` | Bootstrap a client or catch up after missing frames. |
| `Exchange` | Stream of `JournalPacket` in each direction | Send one proposal at a time and verify its reply. |

The [workflow model](../../../examples/sync/src/main/vmf/probe/workflow/vmfmodel/Workflow.java)
defines the editable state. The [transport declarations](../src/main/vmf/probe/workflow/vmfmodel/WorkflowCheckpoint.java)
wrap it in a typed Protobuf checkpoint. The `state` field contains
a complete VMF workflow. The `model`, `version`, `root`, `checkpoint` and
`sequence` fields identify its journal position. This example pins the model
to `Workflow` version 1 and root ID `workflow`. A new server generates a
history ID and stores it in SQLite before serving its first checkpoint. The
ID survives restarts, including a restart before the first edit. For a legacy
database, the server validates the stored checkpoint and retains its history
ID. Two old databases using `plan-1` cannot be distinguished by history ID alone.

The loopback clients trust the first download and pin its history ID. A
durable client resumes with the ID on disk. A fresh server database gets a
different ID even when it starts with the same graph. Preserve the old client
file and explicitly bootstrap a new file to join that history. A copy of the
same database retains its ID. Never run two authorities on forks of one history.

The server captures the graph and position under one lock. A request for an
unknown root returns `NOT_FOUND`. Activity codes are stable IDs. Change the
title to rename an activity. The [local mapping](../../../examples/sync/python/workflow_demo.py)
reconciles the private diagram with the workflow.

The existing [JournalPacket](../src/main/vmf/probe/transport/vmfmodel/JournalPacket.java)
still carries one UTF-8 [V1 JSON journal](../../../docs/change-journal.md#typescript-and-python-json-preview)
in field 1. The workflow and packet schemas have separate wire locks. Use
`:vmf:updateSyncWireLock` only for intentional schema changes.

## Recover an existing session

The client supplies its own model binding, pinned history ID and expected root ID.
Each adapter converts the received workflow and position into a
`JournalCheckpoint`. All targets accept sequences from 0 through
9,007,199,254,740,991 so JavaScript can represent them exactly.

Java accepts V1 reader and writer functions. This example uses the optional
`vmf-jackson` module. The sync library itself depends only on the VMF runtime.

```java
var binding = JournalBinding.forModel("Workflow", 1, Workflow.class);
var first = download();
var session = JournalSession.fromCheckpoint(binding, first.checkpoint(), "workflow", first,
        VMFJournalCodec::read, VMFJournalCodec::write);
boolean changed = session.recover(download());
```

C# uses the generated registry and the runtime's `JournalJson` codec.

```csharp
var binding = ModelSnapshot.CreateJournalBinding("Workflow");
var first = await Download();
var session = JournalSession<Workflow>.FromCheckpoint(
    ModelSnapshot.Registry, binding, first.Checkpoint, "workflow", first);
bool changed = session.Recover(await Download());
```

In [TypeScript](../../../targets/typescript/sync/README.md) and
[Python](../../../targets/python/sync/README.md) the journal already holds the history ID.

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
  verified reply. Use `reject()` only for a definite refusal. If the retry
  window has expired, [inspect and resolve the outstanding edit](#restart-a-client).
- Reconcile the recovered model with the local view by stable IDs. An old
  model object belongs to the previous snapshot. The example preserves
  diagram vertex identity and layout through the mapping.

## Restart a client

A durable client keeps a `JournalClientState` containing a committed
`JournalCheckpoint` and the exact pending V1 document. Start with a trusted
checkpoint and a null document. Use `openClient` (`OpenClient` in C#,
`open_client` in Python) to save the initial record before returning.
On later starts, load the current pair from storage and use the resume
method below with the same arguments. Resuming validates both parts and
reconstructs any staged edit by replaying one frame privately. It never writes
the record, calls the original edit or sends a request. The store still has
to commit every subsequent change before the session publishes it.

| Target | Resume with the local record and a synchronous store | Accept an inspected checkpoint |
|---|---|---|
| [Java](../../../conformance/sync/JournalSessions.java) | `JournalSession.resumeClient(binding, history, root, saved, reader, writer, store)` | `session.resolvePending(latest)` |
| [C#](../../../conformance/sync/JournalSessions.cs) | `JournalSession<Workflow>.ResumeClient(registry, binding, history, root, saved, store)` | `session.ResolvePending(latest)` |
| [TypeScript](../../../conformance/sync/packed-journal.ts) | `JournalSession.resumeClient(journal, root, saved, store)` | `session.resolvePending(latest)` |
| [Python](workflow_client.py) | `JournalSession.resume_client(journal, root, saved, store)` | `session.resolve_pending(latest)` |

Implement `store(next, unresolved)` as one atomic transaction. Replace the
active record with `next`. When `unresolved` is present, also archive that
old checkpoint and pending request. If either write fails, roll back and
throw. C# requires `true` on success. TypeScript and Python also accept
`false` to signal failure. Java wraps storage I/O failures in
`UncheckedIOException`. Keep one writer per client and use a separate
receiver session for incoming proposals.

1. `prepare` saves the proposal before returning it for transmission.
   `checkpoint()` continues to show the committed graph.
2. After a disconnect, resend the saved text verbatim, including whitespace.
   Confirm the verified reply. If saving the confirmation fails, the original
   request remains pending and can be retried.
3. If a later edit by the same writer has displaced the saved reply, a stale request
   can mean either that the server already applied it or that it never
   arrived. Inspect both versions. Explicit resolution accepts a strictly
   newer checkpoint and archives the pending edit with its base. Review that
   archive before deciding whether to create a fresh proposal.

### Resume a SQLite file in another language

The [C#](csharp/WorkflowStore.cs), [Java](java/WorkflowStore.java),
[TypeScript](workflow-store.ts) and [Python](workflow_client.py) clients use the
same SQLite format. The example applications supply Microsoft.Data.Sqlite,
SQLite JDBC, Node 24's `node:sqlite` and Python's `sqlite3` respectively.
The sync libraries have no SQLite dependency.

Run `:vmf:verifySyncGrpc` first and [start the server](#restart-the-server).
From the repository root, replace `ADDRESS` with its printed address. Use a
new path for the first client, separate from the server database. Run these
commands in order to pass one editor between four processes. Use the Python
path from the server instructions for the last command.

```sh
dotnet advanced/sync/transport/csharp/bin/Release/net10.0/WorkflowClient.dll ADDRESS client.sqlite rename Wrap
./gradlew :vmf:runJavaSyncClient --args="ADDRESS client.sqlite rename Bundle"
node advanced/sync/build/bridge/app/js/client.js ADDRESS client.sqlite rename Seal
python advanced/sync/transport/workflow_client.py ADDRESS client.sqlite inspect
```

All clients support the same five editing and recovery commands. The Python
`inspect` command reads every client's file. On Windows, JDK 11 can lose
characters outside the system code page in command-line arguments. The
native Java example embeds a [UTF-8 manifest](java/workflow-client.manifest)
for this reason. The recovery test checks multilingual titles after
restart and catch-up in all four languages. The stored documents use UTF-8.

The active row contains a local revision, the typed Protobuf checkpoint,
the exact pending document or SQL NULL, and a SHA-256 digest. Hash the
eight-byte big-endian checkpoint length, checkpoint bytes and one marker
byte (0 for idle, 1 for pending), followed by the pending UTF-8 bytes if
present. This detects accidental damage. Protect the file against tampering.
Writes reserve a transaction, check the last loaded revision and increment
it once. Explicit resolution copies the original row into `unresolved` before
replacing it in that same transaction. Use one writer at a time.

To continue in Python with the same file, run the following commands.

```sh
python advanced/sync/transport/workflow_client.py ADDRESS client.sqlite rename Wrap
python advanced/sync/transport/workflow_client.py ADDRESS client.sqlite inspect
```

`inspect` reads the local revision, committed state, pending request and archive
without creating or changing the database. It then fetches the remote state.
The local revision counts successful saves. The server sequence counts frames.

- Use `retry` for an outstanding proposal or `catch-up` for an idle client.
- Use `reject 2` only after a **definite refusal** of the request at local
  revision 2. This discards the proposal without archiving it. The command
  requires the inspected revision and an unchanged authoritative checkpoint.
  A lost reply or a stale-request error alone is insufficient evidence.
- Use `accept-remote 4 --revision 2` only if you inspected server sequence 4
  and the pending request at local revision 2. Substitute the values shown
  by `inspect`. If either has changed, inspect again before deciding. A
  successful replacement keeps the original record in `ClientStore.archived()`.

Protect both databases as local model data.

## Save a result before acknowledging it

The receiver's synchronous persistence callback gets a detached checkpoint
and the exact reply. Capture the request in the callback and save all three
together. A thrown exception aborts publication. In C#, TypeScript and Python,
returning false also aborts publication. C# requires an explicit true result
after a successful commit. TypeScript and Python also accept an ordinary
return with no value. Never supply an asynchronous store.

```java
String reply = session.receive(request, this::respond,
        (next, text) -> store.save(next, request, text));
```

```csharp
string reply = session.Receive(request, Respond,
    (next, text) => store.TrySave(next, request, text));
```

Use synchronous edits and storage callbacks. The session keeps one retry
in memory. An application that accepts multiple writers must identify the
caller before using that retry. The Python server persists one reply per writer.

## Restart the server

After running `:vmf:verifySyncGrpc`, set the Python path in both terminals
from the repository root. In PowerShell, use the following command.

```powershell
$env:PYTHONPATH = @(
  "targets/python/runtime/src", "targets/python/sync/src", "advanced/grpc/python/src", "core/build/grpc/python",
  "examples/sync/python", "advanced/sync/build/bridge/generated/python",
  "advanced/sync/build/generated/python/workflow", "examples/sync/build/local/python/diagram"
) -join [IO.Path]::PathSeparator
```

In the first terminal run `python advanced/sync/transport/server.py server.sqlite`.
It prints its ephemeral loopback address. Reuse the same SQLite file after a
restart. An empty store starts with Pack and Ship at sequence 0.

The example stages the diagram, verifies the proposal and reply on private
graphs, and calls the synchronous `persist` hook before publishing either
edit. The hook receives a detached checkpoint and the reply. A SQLite
transaction saves the Protobuf bytes, the private drawing, the edit count
and the writer's exact last request and reply together. A failed write returns
`UNAVAILABLE` without advancing either editor. After a restart, the latest
identical request gets its saved reply without another diagram edit.
Both writers reserve the transaction with `BEGIN IMMEDIATE`. If a database
disappears while a writer is running, its next save fails without creating
a replacement file.
The store is local to one server and contains private model data.

Malformed journals return `INVALID_ARGUMENT`. Conflicting old values, a wrong
checkpoint or a stale sequence return `FAILED_PRECONDITION`. Each RPC message
must fit within 4 MiB. The server checks the resulting snapshot and reply
before saving.

## Edit with two authenticated writers

The server still binds to loopback. Use the Python path from
[Restart the server](#restart-the-server) in each terminal. The
[demo helper](demo_certificates.py) creates a new private directory with
one-day test certificates for the server, Alice and Bob. It discards the CA
private key. Keep the directory outside the checkout.

```powershell
$keys = Join-Path $env:TEMP "vmf-example-keys"
python advanced/sync/transport/demo_certificates.py $keys
python advanced/sync/transport/server.py secure.sqlite --tls-dir "$keys/server" --writer alice --writer bob
```

In another terminal set `$keys` to the same directory and replace `ADDRESS`
with the printed `https://localhost:PORT` address, including the scheme.
The same environment variable works for all four clients.

```powershell
$keys = Join-Path $env:TEMP "vmf-example-keys"
$env:VMF_SYNC_TLS_DIR = "$keys/alice"
python advanced/sync/transport/workflow_client.py ADDRESS alice.sqlite rename Wrap
$env:VMF_SYNC_TLS_DIR = "$keys/bob"
node advanced/sync/build/bridge/app/js/client.js ADDRESS bob.sqlite rename Seal
$env:VMF_SYNC_TLS_DIR = "$keys/alice"
dotnet advanced/sync/transport/csharp/bin/Release/net10.0/WorkflowClient.dll ADDRESS alice.sqlite catch-up
```

Alice should now see Seal at sequence 3. The first edit includes the diagram's
reply frame. To reproduce a conflict, have both clients run `catch-up` first,
then run two different `rename` commands from that same base. The first valid
commit wins. The second gets `FAILED_PRECONDITION` and keeps its proposal on
disk. [Inspect it](#restart-a-client) before accepting the newer remote state
and archiving the outstanding edit. The service never merges offline changes.

- The clients verify the server name and CA. They need `ca.pem`, `client.pem`
  and `client.key`. A TLS address requires credentials. To use the anonymous
  loopback demo, unset `VMF_SYNC_TLS_DIR` and use the printed `127.0.0.1:PORT`.
- The server uses [gRPC mutual TLS](https://grpc.io/docs/guides/auth/) with
  `ca.pem`, `server.pem` and `server.key`. Both RPCs require exactly one
  certificate subject alternative name matching an allowed writer, such as
  `URI:urn:vmf:writer:alice`. A trusted but unlisted identity gets
  `PERMISSION_DENIED`. Request metadata cannot select a writer.
- Use a distinct identity per editor. A retry must use the same identity and
  exact journal bytes. The latest reply for that identity survives other
  writers' edits and restarts. Confirming it restores the original position.
  Run `catch-up` to see subsequent edits. A newer commit by the same writer
  replaces its receipt. Never reassign a writer name to a different editor.
- Opening a database with TLS requires TLS on future starts. Before upgrading
  an anonymous database, resolve any pending request. Its anonymous reply
  cannot be claimed by an authenticated writer. Keep one authority per file.

These are local test credentials. The example has no certificate revocation
service, automatic rotation or per-operation roles. Protect the PEM keys and
the databases, and remove the test keys when finished.

### Retry retention and certificate rotation

The SQLite authority retains **one exact request and reply per writer name**
for the lifetime of the workflow history. There is no time limit. Only a
successful new proposal by that writer replaces the pair. A failed commit,
another writer's edit or a restart leaves it intact. Removing a name from
the allowlist denies both RPCs and preserves its reply on disk. Restoring
access restores that retry. Storage grows with the number of distinct
writers that have committed, including disabled writers.

The stable identity is the authorized certificate name. A renewed key with
the same name can resume the same client file. Never issue that name to
another editor. To replace the CA and all keys in this example, follow these steps.

1. Stop the authority and disconnect the clients. Preserve the server
   database and every client database, including any pending requests.
2. Generate a second private directory with the demo helper. For a real
   provisioning system, preserve each writer's URI and the server DNS name.
3. Restart the server with its existing database, the new server directory
   and the desired writer allowlist. Point each client at its new directory
   and the newly printed address. The example reads credentials on startup.
4. Run `retry` for pending proposals, then `catch-up`. A successful retry
   confirms the original position, which may be behind other writers.

Replacing a leaf certificate alone leaves older valid certificates from
the same trusted issuer usable. The rotation test replaces the trust root
as well. It checks refusal of the old client key against the new authority
and refusal of the new server by clients still trusting only the old CA.
