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
a model listener to skip recomputing derived writes already in the step.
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
includes every captured write. `transactions` contains the nonempty groups you
published. Closing releases both collections. A saved transaction survives close.
Trying to publish another transaction on a closed recorder throws an exception.
Several recorders can run independently on one root. An `edit` never publishes
a manual transaction.

## Migration

Regenerate models with the same 0.7 generator and runtime. In particular,
earlier Python and TypeScript container setters call a module-level function
that 0.7 has removed. Replace imports of `edit`, `atomicEdit` and `atomic_edit`
with calls on the model's changes object.

| Intent | Java | C# | TypeScript | Python |
|---|---|---|---|---|
| Group live writes | `root.vmf().edit(action)` | `root.Edit(action)` | `root.vmfChanges.edit(action)` | `root.vmf_changes.edit(action)` |
| Roll back on body failure | `root.vmf().atomicEdit(action)` | `root.AtomicEdit(action)` | `root.vmfChanges.atomicEdit(action)` | `root.vmf_changes.atomic_edit(action)` |

The old free function `edit(root, action)` performed rollback. To retain that
intent, choose the second row. Python also supports `with root.vmf_changes.atomic_edit():`.
Check the [supported trees and root restrictions](observing-models.md#edit-and-rollback)
before migrating. In particular, keep the setup of listeners and recorders outside
an atomic edit. An unsupported root rejects the call before running the action.

Use `UndoHistory` for editor commands and `ChangeRecorder` for explicit
transactions. They replace the deprecated `start`, `stop` and history
lists on the change stream. A journal has its own publication boundaries.
A successful edit can be one undo step even when its changes share a
journal segment with several other steps.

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
