"""Run the shared scalar workload and inject unreported writes between publications."""
import sys
from unittest import TestCase

from probe.plant.model import Panel, Gauge, ModelSnapshot
from vmf_runtime import atomic_edit, Journal, JournalRecorder, UndoHistory


def panel():
    return Panel(id="panel", gauges=[Gauge(id=f"g{i}") for i in range(8)])


mode, targets = sys.argv[1:]
collision = False
full = Journal(ModelSnapshot.registry, "Panel", 1, "base",
               id_of=lambda obj: "g6" if collision and obj.id == "g7" else obj.id)
journal = Journal(ModelSnapshot.registry, "Panel", 1, "base") if mode == "auto" else full
check = TestCase()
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
        with root.vmf_changes.edit():
            gauge.level_mm = -value
            gauge.level_mm = value
        assert recorder.publish_frame()
        with check.assertRaisesRegex(ValueError, "rollback"), atomic_edit(root):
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
