# Live undo and redo (preview)

Open one `UndoHistory` when the editor opens a document. Close it when the editor closes.
Each ordinary write is undoable. Wrap related writes in `edit` to make them one action.
VMF restores the original objects in place, including the identity of removed children.
The editor needs no IDs, journal binding or separate recorder.

## Publish a document

Suppose `document` is a draft and `appendix` is detached. Publish renames the
document and appends the same object. The three calls below refresh the view
once each. Undo restores the draft and detaches the appendix. Redo puts that
instance back at its recorded position.

### Java

```java
var subscription = document.vmf().changes().afterEdit(batch -> refresh());
try (var history = UndoHistory.open(document, 100)) {
    document.vmf().edit(() -> {
        document.setName("Published");
        document.getChildren().add(appendix);
    });
    if (history.canUndo()) history.undo();
    if (history.canRedo()) history.redo();
} finally {
    subscription.unsubscribe();
}
```

### C#

```csharp
using var history = UndoHistory.Open(document, 100);
using var subscription = document.VmfChanges.AfterEdit(batch => Refresh());
document.Edit(() =>
{
    document.Name = "Published";
    document.Children.Add(appendix);
});
if (history.CanUndo) history.Undo();
if (history.CanRedo) history.Redo();
```

### TypeScript

```ts
import { UndoHistory } from "@mihosoft/vmf-runtime";

const history = UndoHistory.open(document, 100);
const stop = document.vmfChanges.afterEdit(() => refresh());
try {
    document.vmfChanges.edit(() => {
        document.name = "Published";
        document.children.add(appendix);
    });
    if (history.canUndo) history.undo();
    if (history.canRedo) history.redo();
} finally {
    stop();
    history.close();
}
```

### Python

```python
from vmf_runtime import UndoHistory

with UndoHistory.open(document, 100) as history:
    stop = document.vmf_changes.after_edit(lambda batch: refresh())
    try:
        with document.vmf_changes.edit():
            document.name = "Published"
            document.children.add(appendix)
        if history.can_undo:
            history.undo()
        if history.can_redo:
            history.redo()
    finally:
        stop()
```

## Choosing the boundary

- For one refresh after a command, use [edit completion](observing-models.md#explicit-edit-completion).
  Completion works independently of history. A batch includes inverse notifications and can contain
  several events for a single writable change.
- For an editor, open live history once on the root. The outer edit groups same-root nested edits
  and synchronous listener writes into one step. A standalone mutation, including a containment
  move, makes one step with its immediate effects. It emits ordinary events and no completion batch.
  The editor can explicitly wrap such a mutation in an edit to request completion.
- For a custom tool, use [ChangeRecorder](#save-a-transaction) to inspect changes or keep a transaction.
  A recorder sees undo and redo as additional mutations. Clearing a recorder leaves the editor cursor alone.
- For durable replay open a [JournalRecorder](change-journal.md#record-a-live-model) on the same
  model in any of the four languages. Publish a frame when the edits belong together. Undo and
  redo add new writes to the journal. Replaying a journal leaves the live cursor alone.

### What a recorder sees during undo

Start with the title **Draft** and open both sessions. Each row is one command.
The recorder stays open for the entire example.

| Command | Title | Next Undo | Next Redo | Change appended to the recorder |
|---|---|---|---|---|
| Rename to Ready | Ready | Restore Draft | None | Draft → Ready |
| Rename to Published | Published | Restore Ready | None | Ready → Published |
| Undo | Ready | Restore Draft | Restore Published | Published → Ready |
| Rename to Revised | Revised | Restore Ready | None | Ready → Revised |

The recorder now contains four changes. Publishing once would give the caller one
transaction containing all four. The editor has two undo steps left. Its abandoned
redo branch has gone away. For a typical editor, open only `UndoHistory`.

## Stack behavior

Only one undo history may be open on the same mutable root. Share the handle between views
of that document. Parent and child roots can have separate histories. Omit the positive
step limit for an unbounded session. Each step retains references to affected objects.
The oldest step expires at capacity. `clear` drops both stacks and keeps tracking.
Closing detaches the session and drops both stacks. After close, both availability
checks return false and both moves return the empty result. Opening another history starts empty.

The availability checks include current replay preconditions. Each move checks them again.

| Java `UndoHistory.Result` | C# `UndoResult` | TypeScript and Python | Effect |
|---|---|---|---|
| `APPLIED` | `Applied` | `"applied"` | Move the step before completion observers run. |
| `EMPTY` | `Empty` | `"empty"` | No step in this direction. |
| `STALE` | `Stale` | `"stale"` | Leave both stacks and the model untouched. |

For example, undo an insertion into A and then attach that child to B outside the
observed root. Redo is stale. Detach it from B and retry, or clear the obsolete
history. If B is inside the observed root, the new edit already discarded the redo
branch. A history on another overlapping root sees replay as an ordinary edit.
If undo renames a child and then detaches it, the parent's history captures both
changes. Undoing that step on the parent restores the same child and its name.

Undo and redo open an edit scope. Call them outside an active edit or live delivery.
A completion callback sees the updated stack and may start another command. Use
`change.isReplay()`, `change.IsReplay`, `change.isReplay` or `change.is_replay` in
an ordinary listener to recognize history navigation.
For dependent model writes, [register a rule](observing-models.md#maintain-dependent-properties)
instead. It works during atomic editing and automatically skips replay.
The flag covers inverse links too. Writes initiated by a listener are fresh events.
The moving stack ignores writes during its own replay. A listener that changes the
model during replay can invalidate the next write.

A failed edit leaves its applied changes undoable when their preconditions hold.
An empty scope preserves both stacks. On all four targets, a failed body in an
[atomic edit](observing-models.md#edit-and-rollback) silently restores the supported tree
and preserves both stacks. This includes map entries, ordered and unordered
membership and both ends of a reciprocal link. Undo is a separate observable
action. For example, a failed atomic reassignment restores both previous
partners silently. Undoing a successful reassignment sends notifications.
The replay check accounts for links that earlier operations in the same step
will release. If a separate action has since taken a required partner, the
saved transaction is stale.
An exception interrupting replay can leave partial changes.
The stack clears both directions and throws with the original cause. Java and C#
deliver changes during replay. TypeScript and Python first apply the sequence,
then notify. When notification fails after the move, or a completion callback
fails on any target, the moved cursor stays in place and the error propagates.

## Save a transaction

A transaction is a saved sequence of changes. It can replay in either direction.
The caller decides when to use it. A history additionally chooses the next transaction,
manages the redo branch and enforces a capacity.

```java
var saved = ChangeRecorder.capture(document, () -> {
    document.setName("Published");
    document.getChildren().add(appendix);
});
saved.undo();
boolean restored = saved.redo();
```

C# uses `ChangeRecorder.Capture(root, action)`. TypeScript and Python use
`ChangeRecorder.capture(root, action)` and return a `ModelEdit`. The action runs
synchronously. Its applied writes survive an exception. Open a capture outside the
atomic edit so it can observe the committed writes.
During an atomic block, each recorder and history follows its own tree. If a
child moves, each parent captures the changes made while it owned the child.
Rolling back the block discards those pending changes.

For several groups, open a `ChangeRecorder` and call `publishTransaction()`
(`PublishTransaction()` or `publish_transaction()`) after each group. `changes`
lists the captured operations. A [maintenance rule](observing-models.md#maintain-dependent-properties)
can add dependent writes to an operation. The recorder exposes one item for
the source and replays its dependent writes with it. For example, undoing
a rename can also restore the previous approval. Undoing a child replacement
restores the original child and reverses the rule's edits to the incoming
child, even though that child is now detached. Open history on a common
ancestor to capture both sides of a transfer. Listeners still see individual
changes. `transactions` contains the nonempty groups you
published. Closing releases both collections. A saved transaction survives close.
Trying to publish another transaction on a closed recorder throws an exception.
Several recorders can run independently on one root. An `edit` never publishes
a manual transaction.

## Migration

**Moving from 0.6 to 0.7** starts with a clean build. Use the same version
of the generator, build plugin, runtime and any Sync package. Regenerate the
models for each target you use, including generated code checked into source
control. Earlier Python and TypeScript container setters can import a function
that no longer exists.

**Check what a failed command should do.** Suppose Publish has added an
appendix when the approval check fails. Choose the first row if the appendix
should stay and the user can undo the command. Choose the second if nobody
should see the attempted change. Both calls group a successful command into
one undo step when history is open.

| Intent | Java | C# | TypeScript | Python |
|---|---|---|---|---|
| Group live writes | `root.vmf().edit(action)` | `root.Edit(action)` | `root.vmfChanges.edit(action)` | `root.vmf_changes.edit(action)` |
| Roll back on body failure | `root.vmf().atomicEdit(action)` | `root.AtomicEdit(action)` | `root.vmfChanges.atomicEdit(action)` | `root.vmf_changes.atomic_edit(action)` |

- **Java and C#** keep the 0.6 grouping behavior. Keep the existing call for
  live edits. Choose `atomicEdit` or `AtomicEdit` if an exception escaping
  the action must restore the model.
- **TypeScript and Python** exposed a free `edit(root, action)` in 0.6 that
  performed rollback. To retain rollback on a supported tree, replace it
  with the **second** row and remove the import. For Python's
  `with edit(root):` use `with root.vmf_changes.atomic_edit():`.
  Remove free `atomicEdit` or `atomic_edit` imports from earlier 0.7 snapshots too.

[Check which trees support rollback](observing-models.md#edit-and-rollback).
An unsupported root rejects the call before running the action. Open history,
recorders and subscriptions beforehand. Keep the body synchronous. To reject
invalid data, [check validity inside the action](model-validation.md#check-an-edit).
A listener failure during delivery after commit leaves the model committed.

Open `UndoHistory` once per editor document. If you previously used
`start`, `stop` and the history lists to inspect changes or publish your
own transactions, use [`ChangeRecorder`](#save-a-transaction).
[`JournalRecorder`](change-journal.md#record-a-live-model) sets separate
publication boundaries for replay. A segment can span several undo steps.

**Check your migration** by making Publish fail after adding the appendix.
A live edit keeps the child and reports a failed completion batch. An atomic
edit restores the original children, emits no batch and preserves any pending
redo. Run the same case in [Java](https://miho.github.io/VMF-Tutorials/#java-04d),
[C#](https://miho.github.io/VMF-Tutorials/#cs-04d),
[TypeScript](https://miho.github.io/VMF-Tutorials/#ts-04d)
or [Python](https://miho.github.io/VMF-Tutorials/#py-04d).

## Replaying a saved change directly

Checked replay also works when live history has never been opened.
VMF checks affected properties in replay order, including earlier detachments
within a move. A stale later change prevents the first write. Listener effects
after the checks can still interrupt a sequence.

For example, save the addition of `y` to `[x]`, undo it, then append `z`. Redoing
the saved transaction would insert `y` ahead of `z`, so VMF rejects it as stale.
Redo of an addition and undo of a removal both check the list length at the
point of insertion, including earlier changes in the same transaction. With
live history, appending `z` already clears the redo branch.

- Java provides `isUndoable()`, `undo()`, `isRedoable()` and `redo()` on native
  `Change` and `Transaction`. A stale undo does nothing and stale redo returns
  `false`. `Change.apply(target)` retains its general-purpose application semantics.
  Use checked redo to replay against the original state.
- C# provides `CanUndo`, `CanRedo`, `Undo()` and `Redo()` on changes and transactions.
  A stale move returns `false`.
- TypeScript and Python expose `canUndo` and `canRedo` or `can_undo` and `can_redo`
  on a recorded `ModelEdit`. A stale `undo()` or `redo()` throws an error
  (`ValueError` in Python).

See the [portable history rules](../conformance/portable/CONTRACT.md#history-optional)
and [executable scenarios](../conformance/portable/scenarios/history.json).
