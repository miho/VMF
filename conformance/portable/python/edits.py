"""Exercise edit completion U1-U5 against generated models, alongside typescript/edits.ts."""

import gc
import weakref

import vmf_runtime as vmf
from eu.mihosoft.vmf.portable.equality.model import ListChild, ListChildProperties, ListModel, Reference
from eu.mihosoft.vmf.portable.collections.model import Catalog
from eu.mihosoft.vmf.portable.tree.model import Box, Node

if not __debug__:
    raise RuntimeError("Enable Python assertions for conformance checks")


def values(batch: vmf.EditBatch) -> list[str]:
    return [change.new_value for change in batch.changes]


def move() -> None:
    left, right, child, external = ListModel(), ListModel(), ListChild(), Reference()
    child.parent = left
    child.reference = external
    roots = (left, right, child)
    live: list[list[vmf.ModelChange]] = [[], [], []]
    batches: list[list[vmf.EditBatch]] = [[], [], []]

    def settled(i: int, batch: vmf.EditBatch) -> None:
        assert not roots[i].vmf_changes.is_editing and child.parent is right and child.name == "Final"
        batches[i].append(batch)

    for i, root in enumerate(roots):
        root.vmf_changes.add_listener(live[i].append)
        root.vmf_changes.after_edit(lambda batch, position=i: settled(position, batch))

    with left.vmf_changes.edit(), right.vmf_changes.edit():
        with child.vmf_changes.edit():
            child.parent = right
            child.name = "Final"
            external.name = "Outside"
        assert len(batches[2]) == 1 and not batches[0] and not batches[1]

    for i in range(len(roots)):
        events = batches[i][0].changes
        assert len(batches[i]) == 1 and isinstance(events, tuple) and len(events) == len(live[i])
        assert all(e.source is not external and e is original for e, original in zip(events, live[i]))
    removal = batches[0][0].changes[0]
    assert removal.kind == "remove" and isinstance(removal.values, tuple) and removal.values[0] is child
    assert any(e.kind == "add" and e.values and e.values[0] is child for e in batches[1][0].changes)
    assert any(e.property == "parent" and e.new_value is right for e in batches[2][0].changes)


def causal(record: bool) -> None:
    root, child = ListModel(), ListChild()
    changes = root.vmf_changes
    child.parent = root
    child.name = "A"
    live: list[str] = []
    batches: list[vmf.EditBatch] = []
    stop = changes.after_edit(batches.append)
    changes.add_listener(lambda event: live.append(event.new_value))

    def restore(event: vmf.ModelChange) -> None:
        if event.new_value == "B":
            child.name = "A"

    def rename() -> int:
        child.name = "B"
        assert changes.is_editing and not batches
        return 42

    off = child.vmf_changes.add_listener(restore)
    if record:
        changes.start()
    with changes.edit():
        result = changes.edit(rename)
    off()
    assert result == 42 and live == ["A", "B"] and values(batches[0]) == ["B", "A"]
    selected = ListChildProperties.name.select(batches[0].changes[0])
    assert selected is not None and selected.source is child and selected.new_value == "B"
    assert changes.is_recording == record and len(changes.history) == (2 if record else 0)
    if record:
        changes.stop()
        first, second = changes.history
        with changes.edit():
            second.undo()
            first.undo()
        with changes.edit():
            first.redo()
            second.redo()
        assert len(batches) == 3 and all(values(b) == ["B", "A"] for b in batches)
    stop()
    with changes.edit():
        child.name = "Unobserved"
    assert len(batches) == (3 if record else 1)


def subscriptions() -> None:
    root = ListModel()
    changes = root.vmf_changes
    batches: list[vmf.EditBatch] = []

    def collect(batch: vmf.EditBatch) -> None:
        cancel()
        batches.append(batch)

    with changes.edit():
        changes.after_edit(collect)
        with changes.edit():
            root.name = "Too early"
    root.name = "Unscoped"
    with changes.edit():
        pass
    assert not batches
    off = changes.after_edit(batches.append)
    cancel = changes.after_edit(batches.append)
    with changes.edit():
        root.name = "First"
        off()
        off()
        changes.after_edit(batches.append)
    assert len(batches) == 2 and batches[0] is batches[1]
    with changes.edit():
        root.name = "Second"
    assert len(batches) == 4 and batches[2] is batches[3]


def atomic() -> None:
    root = ListModel()
    changes = root.vmf_changes
    batches: list[vmf.EditBatch] = []
    changes.start()
    changes.after_edit(batches.append)
    with changes.edit():
        with vmf.atomic_edit(root):
            root.name = "A"
            root.name = "B"
        try:
            with changes.edit():
                root.name = "C"
                raise RuntimeError("handled")
        except RuntimeError:
            assert root.name == "C"
    changes.stop()
    assert len(batches) == 1 and not batches[0].failed and values(batches[0]) == ["A", "B", "C"]
    assert len(changes.history) == 2 and len(changes.history[0].changes) == 2


def failures() -> None:
    root = ListModel()
    changes = root.vmf_changes
    batches: list[vmf.EditBatch] = []
    live, completion = RuntimeError("live"), ValueError("completion")

    def fail_live(event: vmf.ModelChange) -> None:
        raise live

    def fail_completion(batch: vmf.EditBatch) -> None:
        raise completion

    off = changes.add_listener(fail_live)
    first = changes.after_edit(fail_completion)
    changes.after_edit(batches.append)
    try:
        with changes.edit():
            root.name = "Partial"
    except RuntimeError as error:
        assert error is live and vmf.ModelChanges.suppressed_errors(error) == (completion,)
    else:
        raise AssertionError("Missing live failure")
    assert root.name == "Partial" and batches[0].failed and batches[0].failure is live
    off()
    try:
        with changes.edit():
            root.name = "Success"
    except ValueError as error:
        assert error is completion
    else:
        raise AssertionError("Missing completion failure")
    assert not batches[1].failed and not changes.is_editing
    first()
    try:
        with changes.edit(), vmf.atomic_edit(root):
            root.name = "Rolled back"
            raise RuntimeError("atomic")
    except RuntimeError as error:
        assert str(error) == "atomic"
    else:
        raise AssertionError("Missing rollback failure")
    assert root.name == "Success" and len(batches) == 2

    def reenter(batch: vmf.EditBatch) -> None:
        if root.name == "Outer":
            root.name = "Unscoped"
            with changes.edit():
                root.name = "Inner"
            assert values(batch) == ["Outer"]

    changes.after_edit(reenter)
    with changes.edit():
        root.name = "Outer"
    assert len(batches) == 4 and values(batches[3]) == ["Inner"]
    try:
        with changes.edit():
            root.name = "Applied"
            raise RuntimeError("partial")
    except RuntimeError as error:
        assert batches[4].failure is error and root.name == "Applied"
    else:
        raise AssertionError("Missing action failure")


def live_history() -> None:
    root, child, external = ListModel(), ListChild(), ListModel()
    changes = root.vmf_changes
    history = vmf.UndoHistory.open(root)
    batches: list[vmf.EditBatch] = []
    cursors: list[bool] = []
    inverse: list[bool] = []
    fresh: list[bool] = []

    def observe(event: vmf.ModelChange) -> None:
        if event.property == "parent":
            inverse.append(event.is_replay)
            if event.is_replay:
                external.name = "derived" + str(len(inverse))

    def complete(batch: vmf.EditBatch) -> None:
        batches.append(batch)
        cursors.append(history.can_undo)

    child.vmf_changes.add_listener(observe)
    external.vmf_changes.add_listener(lambda event: fresh.append(event.is_replay))
    changes.after_edit(complete)
    with changes.edit():
        child.parent = root
        child.name = "Inspect"
    assert history.undo() == "applied" and child.parent is None
    try:
        with vmf.atomic_edit(root):
            root.name = "discard"
            raise RuntimeError("rollback")
    except RuntimeError:
        assert history.can_redo and not history.can_undo and not root.name
    assert history.redo() == "applied" and child.parent is root
    assert cursors == [True, False, True]
    assert not any(c.is_replay for c in batches[0].changes)
    assert all(c.is_replay for batch in batches[1:] for c in batch.changes)
    assert inverse == [False, True, True] and fresh == [False, False]
    try:
        with changes.edit():
            child.name = "Applied"
            raise RuntimeError("partial")
    except RuntimeError as error:
        assert batches[3].failure is error and history.undo() == "applied" and child.name == "Inspect"

    def fail(event: vmf.ModelChange) -> None:
        raise RuntimeError("observer")

    off = changes.add_listener(fail)
    try:
        history.redo()
    except RuntimeError as error:
        assert str(error) == "observer" and history.can_undo and not history.can_redo and child.name == "Applied"
    else:
        raise AssertionError("Missing listener failure")
    off()
    history.close()


def release_steps() -> None:
    root = ListModel()
    history = vmf.UndoHistory.open(root, 1)
    child = ListChild()
    child.parent = root
    child.parent = None
    ref = weakref.ref(child)
    del child
    gc.collect()
    assert ref() is not None
    root.name = "evict"
    gc.collect()
    assert ref() is None

    history.clear()
    child = ListChild()
    child.parent = root
    assert history.undo() == "applied"
    ref = weakref.ref(child)
    del child
    history.close()
    gc.collect()
    assert ref() is None


def atomic_moves() -> None:
    try:
        with Catalog().vmf_changes.atomic_edit():
            raise AssertionError("Unsupported root entered the body")
    except RuntimeError as error:
        assert "supported generated" in str(error)
    root, left, right, child = Node(), Node(), Node(), Node(name="Draft")
    root.children.add(left)
    root.children.add(right)
    child.parent = left
    batches: list[vmf.EditBatch] = []
    observed: list[str] = []
    root.vmf_changes.after_edit(batches.append)
    left.vmf_changes.add_listener(lambda e: observed.append("left:" + str(child.name)) if e.property == "name" else None)
    right.vmf_changes.add_listener(lambda e: observed.append("right:" + str(child.name)) if e.property == "name" else None)
    with vmf.UndoHistory.open(root) as history:
        with root.vmf_changes.atomic_edit():
            child.name = "Moving"
            child.parent = right
            with root.vmf_changes.atomic_edit():
                child.name = "Moved"
            assert not batches and not observed
        assert observed == ["left:Moved", "right:Moved"] and len(batches) == 1
        assert history.undo() == "applied" and not history.can_undo
        assert child.parent is left and child.name == "Draft"
        assert history.redo() == "applied" and child.parent is right and child.name == "Moved"
    last = Box()
    inner = Box(inner=last)
    outer = Box(inner=inner)
    with vmf.UndoHistory.open(outer) as history:
        try:
            with outer.vmf_changes.atomic_edit():
                outer.inner = last
                raise RuntimeError("cancel")
        except RuntimeError as error:
            assert str(error) == "cancel"
        assert last.outer is inner and inner.outer is outer and not history.can_undo
        with outer.vmf_changes.atomic_edit():
            outer.inner = last
        assert last.outer is outer and inner.outer is None
        assert history.undo() == "applied" and inner.inner is last and outer.inner is inner


def failed_move() -> None:
    root, left, right, child = Node(), Node(), Node(), Node(name="Draft")
    root.children.add(left)
    root.children.add(right)
    original = left.children
    for item in (Node(), child, Node()):
        original.add(item)
    changes = root.vmf_changes
    batches: list[vmf.EditBatch] = []
    moves: list[int] = []
    left.vmf_changes.add_listener(lambda _: moves.append(len(original)), "local")
    changes.after_edit(batches.append)
    error = RuntimeError("cancel")

    def move() -> None:
        child.name = "Moved"
        child.parent = right
        assert child.parent is right and right.children[0] is child and not batches
        raise error

    with vmf.UndoHistory.open(root) as history, vmf.ChangeRecorder.open(root) as recorder:
        try:
            with changes.atomic_edit():
                move()
        except RuntimeError as caught:
            assert caught is error
        assert not moves and not batches and not history.can_undo and not recorder.changes
        assert child.parent is left and original[1] is child and child.name == "Draft"
        try:
            changes.edit(move)
        except RuntimeError as caught:
            assert caught is error
        assert moves == [2] and len(batches) == 1 and batches[0].failure is error
        assert child.parent is right and child.name == "Moved"
        assert history.undo() == "applied" and not history.can_undo and moves == [2, 3]
        assert child.parent is left and original[1] is child and child.name == "Draft"
        assert history.redo() == "applied" and child.parent is right and child.name == "Moved"
        assert len(batches) == 3


def deferred_capture() -> None:
    root, other, child = ListModel(), ListModel(), ListChild()
    child.parent = root
    child.name = "Draft"

    def detach() -> None:
        child.name = "Published"
        root.children.remove_at(0)

    with vmf.UndoHistory.open(root) as history, vmf.ChangeRecorder.open(root) as recorder, \
            vmf.ChangeRecorder.open(other) as unrelated:
        try:
            with vmf.atomic_edit(other):
                detach()
                raise RuntimeError("rollback")
        except RuntimeError as error:
            assert str(error) == "rollback"
        assert not history.can_undo and not recorder.changes and child.parent is root
        vmf.atomic_edit(other, detach)
        assert not unrelated.changes
        assert sum(c.property == "name" for c in recorder.changes) == 1
        recorder.clear()
        assert history.undo() == "applied" and child.parent is root and child.name == "Draft"
        recorder.clear()
        assert history.redo() == "applied" and child.parent is None
        saved = recorder.publish_transaction()
    saved.undo()
    assert root.children[0] is child and child.name == "Draft"
    root.children.add(ListChild())
    move = vmf.ChangeRecorder.capture(root, lambda: root.children.move(0, 1))
    move.undo()
    move.redo()
    assert root.children[1] is child


def replay_across_parents() -> None:
    root, left, right, child = Node(), Node(), Node(), Node()
    root.children.add(left)
    root.children.add(right)
    left.children.add(child)
    child.name = "old"
    rename = vmf.ChangeRecorder.capture(child, lambda: setattr(child, "name", "new"))

    def move_and_rename() -> None:
        rename.undo()
        right.children.add(child)
        rename.redo()

    sequence = vmf.ChangeRecorder.capture(root, move_and_rename)
    with vmf.ChangeRecorder.open(left) as a, vmf.ChangeRecorder.open(right) as b:
        sequence.undo()
        assert [c.new_value for c in a.changes if c.property == "name"] == ["new"]
        assert [c.new_value for c in b.changes if c.property == "name"] == ["old"]


def sessions() -> None:
    root = ListModel()
    root.name = "start"
    def modify() -> None:
        root.name = "one"
        root.name = "two"

    with vmf.UndoHistory.open(root, 2) as history:
        try:
            vmf.UndoHistory.open(root)
        except RuntimeError:
            pass
        else:
            raise AssertionError("Only one undo owner per root")
        with vmf.atomic_edit(root):
            try:
                vmf.ChangeRecorder.capture(root, modify)
            except RuntimeError:
                assert root.name == "start"
            else:
                raise AssertionError("A capture cannot finish before atomic delivery")
        with vmf.ChangeRecorder.open(root) as recorder:
            tx = vmf.ChangeRecorder.capture(root, modify)
            assert history.undo() == "applied" and root.name == "one"
            assert len(recorder.changes) == len(recorder.publish_transaction().changes) == 3
            assert not recorder.publish_transaction().changes and len(recorder.transactions) == 1
        assert history.redo() == "applied"
    with vmf.UndoHistory.open(root) as fresh:
        history.close()
        assert not fresh.can_undo
        tx.undo()
        assert root.name == "start" and fresh.can_undo
    tx.redo()
    assert root.name == "two"
    # Retaining disposed sessions must not retain the document.
    ref = weakref.ref(root)
    del tx, root
    gc.collect()
    assert ref() is None


atomic_moves()
failed_move()
deferred_capture()
replay_across_parents()
release_steps()
sessions()
live_history()
move()
causal(False)
causal(True)
subscriptions()
atomic()
failures()
