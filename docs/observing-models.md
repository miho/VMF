# Observing model changes

Use `vmf().changes()` for VMF change events. A change identifies its source object and
property and carries either old and new property values or the affected list entries.

```java
Changes changes = root.vmf().changes();
var local = changes.addLocalListener(handler);
var subtree = changes.addRecursiveListener(handler);
var titles = changes.addPropertyListener("title", handler, Changes.Scope.RECURSIVE);
var listEdits = changes.addFilteredListener(
        change -> change.listChange().isPresent(), handler, Changes.Scope.RECURSIVE);
```

Local listeners see edits to the root, including its list properties. Recursive listeners
also follow the current containment subtree. A reference property emits changes on its
owner. Adding or removing a reference has no effect on which descendants are observed.
A named listener without a scope observes
the root property. With recursive scope, VMF matches the name on every source object,
including when the root has no property with that name. Keep each subscription and call
`unsubscribe()` when the consumer is done.
Each VMF change subscription removes its own registration. The same callback can
be registered more than once, and calling one handle twice is safe.
Subscriptions from generated ordinary VMF lists also remove a single registration.

Listeners and predicates run synchronously during model change delivery. Filtering limits
which changes reach one listener. Choose local scope when observations only concern the
root. JavaBeans property-change listeners continue to support existing beans integrations.
For an unrelated edit, VMF can skip creating the change when every interested
listener selects a different property by name. Newly generated Java models can
also skip boxing values for plain primitive setters when all VMF scopes and
named JavaBeans listeners can skip the edit. C# checks the property names
across the active observation scopes before creating the scalar notification.
Both runtimes reuse registration order across the local and recursive scopes
on one object. If a callback changes the subscriptions, a nested edit takes
the new order while the current delivery finishes with its original listeners. General listeners, predicates, direct callbacks and
recorders still receive the events they need. Recursive observation follows
containment edits even when no listener selects the containment property.
Recordings and edit batches include changes regardless of subscriber filters.

### Direct property callbacks

JavaBeans listeners and C# `VmfChanges.AddDirectPropertyListener` observe
property assignments on one object and receive its old and new values.
Ordinary direct registrations interleave with model observation in source
order. Named direct callbacks run after those registrations for the
matching property. Each property event captures its direct recipients
before callbacks run. A nested edit or a later inverse-side event captures
its own recipients. Direct and modeled property callbacks on a read-only
model receive its canonical view. If an old or new value is a generated
mutable model, the callback receives that value's canonical read-only view.
This also applies when the declared property type is Object and the payload
comes from another generated model package. Mutable callbacks and ordinary
getters for Object properties preserve the original value. Existing read-only
views, immutable models, and other values retain their identity.

[Shared direct property traces](../conformance/fixtures/direct-property-observers.json)
cover registration order, reentry, observer errors, and starting a recorder
from a callback.

### Collection callback order

Direct and modeled callbacks on both views of an `Object[]` property report each
entry with its exact stored identity, including mutable models from other generated packages.

Ordinary lists and scalar maps interleave direct collection callbacks and
mutable model callbacks in the source's registration order. Obtaining a
read-only collection reserves its relay in that order. Observing the
read-only model can obtain the projection on the listener's behalf.
The projected relay reads its own subscribers when it runs. The
[mixed-list traces](../conformance/fixtures/mixed-list-observers.json) and
[scalar membership traces](../conformance/fixtures/scalar-membership-observers.json)
cover putting a subscription before or after that relay and changing it
during a callback.

An unordered scalar set captures its mutable and projected callback lists
before delivery, then visits the mutable callbacks first. An unordered
identity reference or owning set installs the modeled projection relay
when the first read-only model observer subscribes, independent of when
the set view is read. Ordered keyed relationships
also attach their modeled projection when a read-only model observer
subscribes. The C# direct collection API for those relationships can
independently observe indexed edits. The
[identity-set traces](../conformance/fixtures/model-identity-set-observers.json)
and [keyed and reciprocal traces](../conformance/fixtures/modeled-relationship-set-observers.json)
exercise these positions and reentrant subscription changes.

A shallow copy can share the physical list with its original. The list
delivers one direct edit, and each observed model owner receives its own
modeled change. Reciprocal lists capture the source routes before
repairing the inverse. The initiating route records native history.
The opposite route can deliver its own live notifications.

### Delivery, mutation and failure

Live callbacks run inside the mutator. During reparenting, a source-list removal listener
can still see the old parent. By the time the destination-list addition reaches its listeners,
the new parent has been assigned. Read the graph after the mutator returns for its completed
state. Recursive membership is reconciled after delivery, including when a callback throws.
While VMF is updating parent links, a nested attempt to overwrite the pending scalar
containment slot or mutate the destination list raises `IllegalArgumentException`.
The destination list can be edited again from its ordinary post-update notification.
For opposite references, a competing scalar setter can also be rejected while its
partner link is pending. A reciprocal notification runs after the inverse is installed.

A throwing live model observer reports a failure to the mutating caller. VMF continues
delivery to the other live model observers and completes the containment bookkeeping.
The first unchecked observer failure
propagates with later failures available through `getSuppressed()`. Applied writes remain
on the graph. Inspect the result before deciding whether to retry.

Modeled VMF listeners follow the [portable contract](../conformance/portable/CONTRACT.md) rules `E7`–`E9` and `H4`:
listeners on one object run in registration order (`E7`), a change reaches the changed object's listeners before its
ancestors' recursive listeners nearest first (`E8`), a listener's edit takes effect and delivers immediately (`E9`),
and native recording records a listener's edit **after** the edit that triggered it (`H4`), so reverse-order undo
restores the prior state. Keep observers read-only when the application requires a portable journal with a prescribed
write order, and note that raw/direct callbacks (JavaBeans `PropertyChangeListener`, C# `AddDirectPropertyListener`,
and raw `VList` listeners) are outside `E7`–`E9`/`H4` and run in source registration order around modeled relays.
Publish a verified journal frame from the writer after the mutators have returned.
[Portable change journals](change-journal.md)

Regenerate previously generated model sources with the matching VMF generator and
runtime to obtain these containment and opposite-reference protections and the
updated raw list notification behavior.

## Explicit edit completion

Use the [`edits` preview](../conformance/portable/CONTRACT.md#edit-completion-extended-preview)
when a view should refresh once after several synchronous writes. In the
[Workshop model](../examples/csharp-workshop/src/main/vmf/eu/mihosoft/vmf/example/workshops/vmfmodel/Workshop.java),
both workshops belong to `site`. At completion the station has left its former workshop,
belongs to `right` and has its final name.

```java
var subscription = site.vmf().changes().afterEdit(batch -> {
    batch.failure().ifPresent(this::showError);
    refresh(site, batch.changes());
});
try {
    site.vmf().edit(() -> {
        station.setWorkshop(right);
        station.setName("Inspection");
    });
} finally {
    subscription.unsubscribe();
}
```

```csharp
using Mihosoft.Vmf.Runtime;

using var subscription = site.VmfChanges.AfterEdit(batch =>
{
    if (batch.Failure is { } error) ShowError(error);
    Refresh(site, batch.Changes);
});
site.Edit(() =>
{
    station.Workshop = right;
    station.Name = "Inspection";
});
```

In TypeScript and Python the completion scope belongs to the mutable root's
change handle. The [TypeScript](../examples/csharp-workshop/typescript/scenarios.ts)
and [Python](../examples/csharp-workshop/python/scenarios.py) Workshop examples
use it to refresh once after a station moves and a second station arrives.

```ts
const changes = site.vmfChanges;
const stop = changes.afterEdit(batch => {
    if (batch.failed) showError(batch.failure);
    refresh(site, batch.changes);
});
try {
    changes.edit(() => {
        station.workshop = right;
        station.name = "Inspection";
    });
} finally {
    stop();
}
```

```python
changes = site.vmf_changes

def completed(batch):
    if batch.failed:
        show_error(batch.failure)
    refresh(site, batch.changes)

stop = changes.after_edit(completed)
try:
    with changes.edit():
        station.workshop = right
        station.name = "Inspection"
finally:
    stop()
```

Python also accepts `changes.edit(action)`. Both languages return the result
of a synchronous action. Keep asynchronous work outside the scope. Read
`changes.isEditing` or `changes.is_editing` to check the selected root.

See [edit and rollback](#edit-and-rollback) for the difference between grouping
live writes and rolling them back on failure.

Use one writer and a synchronous action. Place the scope around the whole operation.
Opening a scope inside a listener covers only its own action. An unscoped write still reaches immediate
listeners and active recorders. Only explicit, nonempty edits produce completion
callbacks. Nesting an edit on the same root extends the current batch. A different
root has its own boundary even if the two trees overlap. An edit on a child alone
does not open a scope on its parent.

The batch contains the root's recursive live events, including each write in
`A → B → A`. They appear in order of first modeled delivery. If a child listener
reacts to `B` by restoring `A`, an ancestor's live callback can see `A` before `B`,
while the batch retains `B` followed by `A`. Reparenting above reports removal
from the old owner, addition to the new owner and the rename. An inverse event
appears only if the recursive observer sees it. During a move the child's container
event can fall between detach and reattachment. Changes on an object reached only
by reference stay outside the batch. The list is fixed and its model objects remain
live. Holding a batch can keep detached objects alive.

If the action or a live listener throws out of the scope, applied writes remain.
A nonempty batch carries that failure. A failure caught inside the action counts
as handled. The scope closes before completion callbacks begin. A callback can
start a fresh explicit edit, delivering its own completion immediately, or make
an unscoped write. Guard against feedback loops. Subscribers active both at
entry and completion run in registration order from a fixed snapshot. If one
throws, later subscribers still run and see the original batch status. The
caller receives the first failure, including any action failure, and can inspect
later completion errors with Java `getSuppressed()`, C# `ModelChanges.GetSuppressedObserverExceptions`,
TypeScript `changes.suppressedErrors(error)` or Python `changes.suppressed_errors(error)`.
TypeScript also supports primitive throws. Use `batch.failed` to distinguish a
thrown `undefined` from success. Inspect secondary errors for a primitive on
the same root before starting its next scope.

Java and C# activate recursive observation with the first subscription and release
it with the last unless another listener, recorder or open undo history needs it.
TypeScript and Python collect events during observed scopes using their existing
containment links. Only an observed scope buffers a completion batch.

For [live undo and redo](undo-history.md), open an `UndoHistory` on the root. It groups
the writable changes of each outer edit into one step. Managed undo and redo each
open their own scope. Direct replay of a saved change inside an action contributes
ordinary live events to its batch. Edit scopes leave manual recordings and journal
frame boundaries under the caller's control.

For a live filtered count and validation warnings, see [incremental queries](incremental-queries.md).
The optional libraries use `isEditing()` in Java, `IsEditing` in C#, `isEditing` in TypeScript
and `is_editing` in Python to recognize grouped writes on their selected root. The flag clears
before completion callbacks begin.

During insertion callbacks, other listeners may still be initializing a child. In Java and C#,
use `changes.whenObservationReady(action)` or `changes.WhenObservationReady(action)` to wait for
the outermost containment delivery on that stream and its recursive subscriptions. In TypeScript
and Python, `changes.whenObservationReady(action)` and `changes.when_observation_ready(action)`
wait for the outermost live listener delivery on that stream. These callbacks run synchronously
even if a listener fails. An idle stream invokes them immediately.

## Edit and rollback

Use **`edit`** to group an action such as a drag. Use **`atomicEdit`** when a
later check can reject the whole action. Both give a nonempty successful edit
one completion batch and one undo step if history is open. Pick one call.

| Target | Group live writes | Group with rollback |
|---|---|---|
| Java | `root.vmf().edit(publish)` | `root.vmf().atomicEdit(publish)` |
| C# | `root.Edit(Publish)` | `root.AtomicEdit(Publish)` |
| TypeScript | `root.vmfChanges.edit(publish)` | `root.vmfChanges.atomicEdit(publish)` |
| Python | `with root.vmf_changes.edit():` | `with root.vmf_changes.atomic_edit():` |

Suppose publishing moves a child to another parent in the same tree. A capacity
check then fails. The body sees the new name and parent in either case.

```java
Runnable publish = () -> {
    child.setName("Approved");
    child.setParent(published);
    if (!fits(published)) throw new IllegalStateException("No room");
};
root.vmf().atomicEdit(publish);
```

| What happens | `edit` | `atomicEdit` |
|---|---|---|
| Live listeners | Receive changes as they happen | Receive individual changes after commit and see the completed model |
| Exception escapes the body | The rename and move remain. A nonempty batch reports failure. | VMF restores the name, original list position, child identity and parent link. No change notification or completion batch. |
| History on failure | Applied changes form a step and can replace the redo branch. | Undo and redo stay where they were. |
| Recorder on failure | Captures applied changes. A later undo is observable too. | The failed attempt contributes no recorded changes or journal operations. |
| Listener throws after commit | Applied changes remain. | Committed changes remain. The error propagates. |

### Read a delegated query

A title might need approval again after a rename. Put the read in a delegated
method and make the promise explicit in the shared model declaration.

```java
@DelegateTo(className = "example.Approval", query = true)
boolean hasApproval();
```

The implementation can read `approvedBy` from its caller. Direct and reflective
calls see the tentative state inside an atomic edit and the restored state after
rollback. VMF guards generated writes during initialization, binding and the
call, including outside edits. Keep the entire implementation synchronous and
free of side effects. VMF cannot undo changes to host state, caches or I/O.

The default is `query = false`. Every effective delegated method must opt in.
An inherited method keeps its declaration. An override makes a fresh promise.
An unmarked override on a possible child type rules out the containing root,
even when the list is empty. A type-level construction hook also rules it out.
A type with an effective query has fixed per-instance behavior. Install host
bindings before use. Clones and loaded objects resolve the default behavior.

### Maintain dependent properties

Use a rule when a write changes the meaning of another stored value. For
example, invalidate approval on **every** rename, even when an editor writes
the title directly. Register the rule on the instance before editing.

| Target | Registration |
|---|---|
| Java | `var rule = doc.vmf().changes().maintain("name", c -> doc.setApprovedBy(""));` |
| C# | `using var rule = doc.VmfChanges.Maintain("name", c => doc.ApprovedBy = "");` |
| TypeScript | `const off = doc.vmfChanges.maintain("name", () => { doc.approvedBy = ""; });` |
| Python | `off = doc.vmf_changes.maintain("name", clear_approval)` |

Python's `clear_approval(change)` assigns `doc.approved_by = ""`. To stop,
unsubscribe the Java subscription, dispose the C# registration or call
`off()` in TypeScript or Python. Registrations belong to one instance.
Register them again on an editable copy or after loading a snapshot.

A rule gets the local change, including the owner, model property name and
the operation's values and positions. For a list of parsed numbers, removing
index 1 from `[1, 2.0, .5, 3.]` removes the spelling `2.0`. Removing index 1
again removes `.5`. The first rule finishes before the second removal starts.

For a single `@Contains` property, register on the owner. For example, a rule
on `call.rest` can add a leading space to a newly attached parameter. By the
time the rule runs, `call.rest` already points to that parameter and its parent
link is set. The next line of the edit sees the corrected text.

| Assignment | What the rule receives |
|---|---|
| Attach or clear | The child and a null value on the empty side |
| Replace A with B | One pair of old and new identities, even if A and B have equal contents |
| Assign A again | No call |
| Move A from X to Y | X's removal rule first, then Y's assignment rule, after the move |

The old and new values are available through `change.propertyChange().orElseThrow()`
in Java, `OldValue` and `NewValue` in C#, `oldValue` and `newValue` in TypeScript,
and `old_value` and `new_value` in Python. Native listeners can still receive a
removal and an insertion separately. A recursive observer follows the new
subtree before a local listener can edit it.

- Each generated, atomic-eligible owner supports one synchronous rule per
  writable scalar value, single contained child or ordinary ordered,
  non-unique, unbounded list, including containment lists. Use the original
  model property name on every target. Container inverses and non-owning
  references are ineligible. Unsupported sources and duplicate registrations
  fail up front.
- Write through generated setters and collections on the owner or its
  contained objects. A rule can initialize new metadata before attaching it.
  Keep reciprocal endpoints inside the subtree. A rule may trigger another
  rule. Re-entering an active rule fails.
- An ordinary write runs its rule before delivering the changes. A rule
  failure leaves applied writes in place. In an atomic edit a rule failure
  aborts the outer edit even if the body catches it. Public atomic callbacks
  run after commit and must stay read-only.
- `UndoHistory` and `ChangeRecorder` treat a maintained operation as one reversible
  item. Replay restores the recorded writes without running rules again.
  Listeners and journals still receive individual changes. A journal reader
  reconstructs the stored values without any registrations.

Use `afterEdit` to react to a **completed** action. A write there starts a
new action. A maintenance rule participates in the original one.

### Validate before commit

A draft can be incomplete in either kind of edit. For a Publish command,
call [`requireValid`](model-validation.md#check-an-edit) as the last line
of the atomic body and catch the validation error outside. The diagnostics
describe the rejected state. The live model, undo position and journal
remain where they started. Ordinary `edit` leaves the writes visible.
[Compare the same failed publish in the candidate tutorials](https://github.com/miho/VMF-Tutorials/blob/stabilize-0.7/start/java/lessons/04d.md).

For example, a sheet can declare `@Multiplicity(lower = 2)` on its row list.
An atomic edit can clear the list and refill it. If only one row remains,
`requireValid()` throws and the escaping error restores the original rows
in order. Omit the check to keep the one-row draft.

### Maps, sets and two-way references

The same call covers managed maps, scalar sets, ordered sets, sets of model
references and containment sets. A failed body restores a map's key order
and distinguishes a missing entry from a present entry with a null value.
Ordered sets recover their positions. Sets of model objects preserve identity,
even if two members have the same content. Moving a child back restores its
original owner and the inverse parent link.

A `@Keyed(by = "sku")` containment list or set identifies each child by its
SKU. Both `edit` and `atomicEdit` check keys at each write. An attached child
needs a non-null key unique among its siblings in that property. A rename
updates the lookup immediately. A move into a conflicting collection fails
while the child still belongs to the old owner.

For example, rename item A to C and then try to move it to a stock that
already has C. An ordinary edit keeps the rename. If the error escapes an
atomic edit, the old owner again finds the original item under A, in its
original position. No listener sees C. Catching the error inside the body
keeps the successful rename. To exchange two keys, use an unused temporary
key for the first rename.

Scalar keys compare by value. For floating-point keys, positive and negative
zero are distinct and all NaNs count as one key. Reference keys compare by
object identity. Undo and redo check the keys at each step before writing.
If another child has claimed the old key, undo is stale.

For a two-way reference (`@Refers`), choose a root that contains both ends.
For example, if Alice is paired with Bob and Carol with Dan, pairing Alice
with Carol changes four people. VMF checks all four before changing the link.
An exception escaping the body restores both pairs. A successful body gives
history one action to undo.

- Attach a new object under the root before linking it. Unlink it before
  detaching it. The root itself is a valid endpoint.
- An endpoint in another document, including a partner that would lose a link,
  causes the operation to throw. Let the exception escape to roll back earlier
  writes in the body. An ordinary one-way reference has no opposite to update.

### Boundaries in the snapshot

- Regenerate the model and use the matching runtime. The generator checks the
  root and its possible contained types. The shared profile covers mutable
  generated trees with primitive and string fields, plain references, ordinary
  lists, managed scalar collections, the sets and maps above, and single or
  multi-valued containment. Add, remove, replace, reorder and reparent within
  one tree. Ordinary lists may declare a minimum size. Non-unique lists of
  model objects with a finite upper bound remain outside the profile, as do
  `@SyncWith`, construction hooks, unmarked delegates, open generic types and
  immutable types. [Delegated queries](#read-a-delegated-query) can opt in. An unsupported
  root rejects the call before the body runs. `@PortableJournal` checks a
  separate contract.
- VMF tracks model writes without cloning the tree. A runtime may save the
  original contents of a touched map or set. Use one synchronous writer.
  This provides no isolation from concurrent readers. Application state,
  files and network calls are outside the model. Validation stays explicit.
- Nested atomic calls on the same root join the outer atomic body. An
  exception escaping that body triggers rollback. Catching an inner failure
  lets the remaining writes commit unless a maintenance rule failed.
  An ordinary edit inside the atomic body
  shares its grouping. A surrounding ordinary edit cannot undo an already
  successful atomic call if the surrounding code later throws.
- Install listeners and open history, recorders and journals before the call.
  Keep them in place until it returns. Publish journal frames separately.
  Live notification callbacks during atomic delivery must be read-only.
  Use an outer `afterEdit` callback to start a new action.
- Java and C# also expose these calls on the changes object. Python accepts a
  callable or a synchronous `with` block. Both scopes require synchronous
  work. Await external work before entering the scope and apply its result
  inside. Returning a promise or awaitable from a TypeScript or Python action
  raises an error. Ordinary edits retain writes made before that error.
  An atomic body rolls back those writes. VMF cannot cancel scheduled work.

Regenerate models with the matching generator and runtime. Java uses the public
set event API from VCollections `0.3.8`. When upgrading Python or TypeScript,
[replace module-level edit functions](undo-history.md#migration).

Try the same failing publish in [Java](https://miho.github.io/VMF-Tutorials/#java-04d),
[C#](https://miho.github.io/VMF-Tutorials/#cs-04d),
[TypeScript](https://miho.github.io/VMF-Tutorials/#ts-04d) and
[Python](https://miho.github.io/VMF-Tutorials/#py-04d).

## Reflecting on property declarations

Call `model.vmf().reflect().propertyMetadata()` or
`ModelType.type().reflect().propertyMetadata()` to inspect names, type information and
annotations. Each call returns a detached immutable snapshot in reflection order.
Use `properties()` or `propertyByName(...)` when you need reflective value access or a
subscription bound to a property on a model instance.

## Traversing a model graph

Graph traversal and writable cursors are part of the [portable contract](../conformance/portable/CONTRACT.md#traversal-optional)
(`traversal` module, rules `G1`–`G6`) across Java, C#, TypeScript, and Python:

- **Java:** `root.vmf().content().stream(strategy)` and `root.vmf().content().iterator(strategy)` (default
  `UNIQUE_NODE`) return a `Stream<VObject>` or writable `VIterator` (`set`, `add`, `isAddSupported`);
  `VIterator.of(root, traversalListener, strategy)` supplies paired enter/exit callbacks.
- **C#:** `ModelSnapshot.Reflection.Traverse(root, strategy)` (default `UniqueProperty`),
  `Visit(root, onEnter, onExit, strategy)` (default `UniqueNode`), `OpenContainmentCursor(root)`, and
  `OpenGraphCursor(root, strategy)` (default `UniqueNode`) provide read-only traversal, visitors, and writable cursors.
- **TypeScript:** `ModelSnapshot.traverse(root, strategy)` (default `"uniqueNode"`),
  `ModelSnapshot.visit(root, onEnter, onExit, strategy)`, `ModelSnapshot.openContainmentCursor(root)`, and
  `ModelSnapshot.openGraphCursor(root, strategy)` provide the same traversal strategies, visitors, and writable cursors.
- **Python:** `ModelSnapshot.traverse(root, strategy)` (default `"unique_node"`),
  `ModelSnapshot.visit(root, on_enter, on_exit, strategy)`, `ModelSnapshot.open_containment_cursor(root)`, and
  `ModelSnapshot.open_graph_cursor(root, strategy)` provide them under PEP 8 names.

All four targets walk containment and reference edges depth first in VMF property order (`F1`), skip inverse
`@Container` edges and `null` slots, visit `@Immutable` values at every occurrence, and support read-only views for
read-only traversal (`G1`–`G3`). Pass the strategy explicitly whenever comparing traversal output across languages:
`CONTAINMENT_TREE`/`ContainmentTree`/`"containmentTree"`/`"containment_tree"`,
`UNIQUE_NODE`/`UniqueNode`/`"uniqueNode"`/`"unique_node"`, or
`UNIQUE_PROPERTY`/`UniqueProperty`/`"uniqueProperty"`/`"unique_property"`.
