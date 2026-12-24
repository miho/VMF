"""Run the shared scalar workload and inject unreported writes between publications."""
import sys
from unittest import TestCase

from probe.plant.model import Panel, Gauge, ModelSnapshot
from vmf_runtime import ChangeRecorder, Journal, JournalRecorder, UndoHistory


def panel():
    return Panel(id="panel", gauges=[Gauge(id=f"g{i}") for i in range(8)])


mode, targets = sys.argv[1:]
collision = False
full = Journal(ModelSnapshot.registry, "Panel", 1, "base",
               id_of=lambda obj: "g6" if collision and obj.id == "g7" else obj.id)
journal = Journal(ModelSnapshot.registry, "Panel", 1, "base") if mode == "auto" else full
check = TestCase()


def structural():
    root = panel()
    items, first = root.gauges, root.gauges[0]
    child = Gauge(id="added")

    def maintain(_):
        if items[1] is child:
            child.level_mm = 7

    root.vmf_changes.maintain("gauges", maintain)

    def action():
        items.remove_at(0)
        items.insert(1, child)
        assert child.level_mm == 7

    with UndoHistory.open(root) as history, JournalRecorder.open(root, journal) as rec:
        with check.assertRaisesRegex(ValueError, "cancel"), root.vmf_changes.atomic_edit():
            action()
            raise ValueError("cancel")
        assert items[0] is first and child.level_mm == 0 and not history.can_undo and not rec.publish_frame()
        root.vmf_changes.atomic_edit(action)
        assert len(rec.publish_frame()["operations"]) == 3
        assert history.undo() == "applied" and not history.can_undo
        assert items[0] is first and child.level_mm == 0
        assert rec.publish_frame()
        assert history.redo() == "applied" and items[1] is child
        assert journal.replay(panel(), 0, rec.finish())[0].gauges[1].level_mm == 7


def atomic():
    model = panel()
    items = model.gauges
    a, b = items[0], items[1]
    with UndoHistory.open(model) as history:
        a.level_mm = 9
        history.undo()
        changes, seen, batches = model.vmf_changes, [], []
        changes.add_listener(seen.append)
        changes.after_edit(batches.append)
        with JournalRecorder.open(model, journal) as rec, ChangeRecorder.open(model) as log:
            error = ValueError("cancel")
            with check.assertRaises(ValueError) as raised, changes.atomic_edit():
                a.level_mm = 1
                with changes.atomic_edit():
                    a.level_mm = 2
                    b.level_mm = 3
                assert not seen and a.level_mm == 2
                raise error
            assert raised.exception is error
            for invalid in [history.clear, rec.publish_frame]:
                with check.assertRaisesRegex(RuntimeError, "edit"), changes.atomic_edit():
                    a.level_mm = 5
                    invalid()
            assert items[0] is a and items.count == 8 and a.level_mm == b.level_mm == 0
            assert not seen and not batches and not log.changes and rec.publish_frame() is None
            assert history.can_redo and not history.can_undo
            with changes.atomic_edit():
                a.level_mm = 4
                with changes.edit():
                    b.level_mm = 5
                a.level_mm = 6
            assert len(seen) == len(log.changes) == len(rec.publish_frame()["operations"]) == 3
            assert len(batches) == 1 and not history.can_redo
            history.undo()
            assert a.level_mm == b.level_mm == 0 and not history.can_undo
            history.redo()
            assert journal.replay(panel(), 0, rec.finish())[0].gauges[0].level_mm == 6 and b.level_mm == 5



def observer_failure():
    model = panel()
    a, b = model.gauges[0], model.gauges[1]
    error, seen = ValueError("observer"), []

    def fail(_):
        seen.append(b.level_mm)
        if len(seen) == 1:
            raise error

    with UndoHistory.open(model) as history:
        stop = model.vmf_changes.add_listener(fail)
        with check.assertRaises(ValueError) as raised, model.vmf_changes.atomic_edit():
            a.level_mm = 1
            b.level_mm = 2
        stop()
        assert raised.exception is error and seen == [2, 2]
        assert a.level_mm == 1 and b.level_mm == 2
        history.undo()
        assert a.level_mm == b.level_mm == 0


observer_failure()
structural()
atomic()
for fault in ("write", "idle", "finish", "id", "detached", "provider", "copy", "new"):
    root = panel()
    items = root.gauges
    child = items[7]
    rec = JournalRecorder.open(root, full if fault == "provider" else journal)
    items[0].level_mm = 1
    assert rec.publish_frame()
    if fault == "provider":
        collision = True
    elif fault == "detached":
        items.remove_at(7)
        assert rec.publish_frame()
        child.level_mm = 2
        items.add(child)
    elif fault == "id":
        child._vmf_value_id = "g6"
    elif fault == "copy":
        rec._shadow.gauges[7]._vmf_value_level_mm = -0.0
    elif fault == "new":
        added = Gauge(id="g8")
        items.add(added)
        assert rec.publish_frame()
        added._vmf_value_level_mm = -0.0
    else:
        child._vmf_value_level_mm = -0.0
    if fault != "idle":
        items[0].level_mm = 3
    with check.assertRaisesRegex(ValueError, "Uncaptured|Duplicate"):
        rec.finish() if fault == "finish" else rec.publish_frame()
    collision = False
    with check.assertRaisesRegex(RuntimeError, "closed"):
        rec.publish_frame()

root = panel()
gauges = root.gauges


def listener(_):
    if gauges[0].level_mm == -1:
        gauges[1].level_mm = 0.25


gauges[0].vmf_changes.add_listener(listener)
with JournalRecorder.open(root, journal) as recorder, UndoHistory.open(root) as history:
    gauges[0].level_mm = -1
    assert recorder.publish_frame()
    for i, index in enumerate(targets, 1):
        gauge, value = gauges[int(index)], i + 0.125
        with (root.vmf_changes.edit() if i % 2 else root.vmf_changes.atomic_edit()):
            gauge.level_mm = -value
            gauge.level_mm = value
        assert recorder.publish_frame()
        with check.assertRaisesRegex(ValueError, "rollback"), root.vmf_changes.atomic_edit():
            gauge.level_mm = 1000
            raise ValueError("rollback")
        assert recorder.publish_frame() is None
        if i % 17 == 0:
            history.undo()
            assert recorder.publish_frame()
            history.redo()
            assert recorder.publish_frame()
        if i % 31 == 0:
            child = gauges[7]
            gauges.remove_at(7)
            assert recorder.publish_frame()
            gauges.add(child)
            assert recorder.publish_frame()
    text = recorder.finish()
    assert journal.same_state(root, journal.replay(panel(), 0, text)[0])
    print(text)
