"""Use generated Python models with the same stdin/stdout contract as the demo JVM and .NET workers."""
import json
import sys

from probe.plant.model import Panel, Gauge, ModelSnapshot
from vmf_runtime import ChangeRecorder, Journal, JournalConflict, JournalRecorder, UndoHistory

action, mode, *args = sys.argv[1:]
journal = Journal[Panel](ModelSnapshot.registry, "Panel", 1, "base", wire_names=mode == "wire")
checkpoint = Panel(id="panel", gauges=[Gauge(id="gauge-0", level_mm=1.5 if action == "conflict" else 0.75)])
initial = ModelSnapshot.write(checkpoint)

if action == "scalars":
    from pathlib import Path
    from eu.mihosoft.vmf.conformance.values.model import ModelSnapshot as Scalars, ScalarSample

    scalar = Journal[ScalarSample](Scalars.registry, "conformance.scalar-journal", 1, "scalar-checkpoint-40",
                                   wire_names=True, id_of=lambda _: "scalar-sample")
    base = Scalars.read(Path(args[0]).read_text(encoding="utf-8"), ScalarSample)
    model, sequence = scalar.replay(base, 40, sys.stdin.buffer.read().decode("utf-8"))
    assert sequence == 42 and model.description == "ready"
    assert model.optional_long == -(2**63) and model.optional_float == 2**-149
    for overflow in (1e40, -1e40):
        try:
            scalar.record_frame(base, 40, lambda sample: setattr(sample, "optional_float", overflow))
        except OverflowError:
            pass
        else:
            raise AssertionError("Finite float32 overflow was recorded")
    for infinity in (float("inf"), float("-inf")):
        text = scalar.record_frame(base, 40, lambda sample: setattr(sample, "optional_float", infinity))
        assert scalar.replay(base, 40, text)[0].optional_float == infinity

    def first(sample):
        sample.description = "inspection \U0001f527"
        sample.optional_long = -(2**63)
        sample.optional_double = -0.0
        sample.surrogate_unit = chr(55296)

    def second(sample):
        sample.optional_double = float.fromhex("0x1.23p45")
        sample.optional_float = 2**-149
        sample.description = "ready"

    frames = []
    for index, change in enumerate((first, second)):
        document = scalar.record_frame(base, 40 + index, change)
        encoded = scalar.record_frame_protobuf(base, 40 + index, change)
        binary, end = scalar.replay_protobuf(base, 40 + index, encoded)
        base, _ = scalar.replay(base, 40 + index, document)
        assert end == 41 + index and scalar.same_state(base, binary)
        frames.append(json.loads(document))
    print(json.dumps(frames))
elif action == "ticks":
    def attach(panel):
        panel.gauges.add(Gauge(id="gauge-1", level_mm=4.15))
        panel.gauges[0].level_mm = 3.45

    def pulse(panel):
        panel.gauges[0].level_mm = 9.5
        panel.gauges[0].level_mm = 3.45

    def unexpected_id(_):
        raise AssertionError("A stale position must fail before reading the model")

    archived = sys.stdin.buffer.read().decode("utf-8")
    for identity, field in (("other", "checkpoint ID"), ("base", "base sequence")):
        probe = Journal[Panel](ModelSnapshot.registry, "Panel", 1, identity, wire_names=True, id_of=unexpected_id)
        try:
            probe.replay(checkpoint, 39, archived)
        except JournalConflict as exc:
            assert field in str(exc)
        else:
            raise AssertionError("Accepted a stale checkpoint")
    replayed, end = journal.replay(checkpoint, 40, archived)
    ticks = []
    current, sequence = checkpoint, 40
    for tick in (attach, lambda _: None, pulse, lambda panel: setattr(panel.gauges[1], "level_mm", 1.25)):
        encoded = journal.record_frame_protobuf(current, sequence, tick)
        binary, position = journal.replay_protobuf(current, sequence, encoded)
        try:
            journal.replay_protobuf(current, sequence - 1, encoded)
        except JournalConflict:
            pass
        else:
            raise AssertionError("Accepted a stale binary position")
        text, current, sequence = journal.record_frame_with_result(current, sequence, tick)
        assert position == sequence and journal.same_state(binary, current)
        ticks.append(json.loads(text))
    assert sequence == end == 43 and ModelSnapshot.write(current) == ModelSnapshot.write(replayed)
    print(json.dumps({"ticks": ticks, "replayed": json.loads(ModelSnapshot.write(replayed))}))
elif action == "record":
    def edit(panel):
        panel.gauges.add(Gauge(id="gauge-1", level_mm=float(args[1])))
        panel.gauges[0].level_mm = float(args[0])

    live = journal.copy_checkpoint(checkpoint, 0)
    with JournalRecorder.open(live, journal) as recorder:
        edit(live)
        text = recorder.finish()
    assert text == journal.record_frame(checkpoint, 0, edit)
    print(text)
elif action == "live":
    from unittest import TestCase

    check = TestCase()
    live = journal.copy_checkpoint(checkpoint, 40)
    first = live.gauges[0]
    child = Gauge(id="second", level_mm=1)

    def follow_up(_):
        if first.level_mm == 2:
            first.level_mm = 3

    first.vmf_changes.add_listener(follow_up)
    with UndoHistory.open(live) as history, ChangeRecorder.open(live) as changes:
        with JournalRecorder.open(live, journal, 40) as recorder:
            with check.assertRaises(RuntimeError):
                JournalRecorder.open(live, journal)
            assert recorder.publish_frame() is None
            with check.assertRaisesRegex(ValueError, "rollback"), live.vmf_changes.atomic_edit():
                live.gauges.add(Gauge(id="second", level_mm=10))
                raise ValueError("rollback")
            assert recorder.publish_frame() is None
            with live.vmf_changes.edit():
                with live.vmf_changes.atomic_edit():
                    live.gauges.add(child)
                    child.level_mm = 4
                first.level_mm = 2
            frame = recorder.publish_frame()
            assert frame["sequence"] == 41 and len(frame["operations"]) == 4
            frame["operations"].clear()
            assert history.undo() == "applied"
            assert recorder.publish_frame()["sequence"] == 42
            assert history.redo() == "applied"
            text = recorder.finish()
            with check.assertRaises(RuntimeError):
                recorder.finish()
        replay, end = journal.replay(checkpoint, 40, text)
        assert end == 43 and replay.gauges[0].level_mm == 3 and replay.gauges[1].level_mm == 4
        assert journal.same_state(replay, live)
        assert len(changes.publish_transaction().changes) == 12
        before = journal.copy_checkpoint(live, 0)
        with JournalRecorder.open(live, journal) as binary:
            first.level_mm = 5
            assert journal.same_state(journal.replay_protobuf(before, 0, binary.finish_protobuf())[0], live)
        failed = JournalRecorder.open(live, journal)
        first.id = "changed"
        with check.assertRaisesRegex(ValueError, "changed ID"):
            failed.finish()
        with JournalRecorder.open(live, journal):
            first.level_mm = 6
        assert first.level_mm == 6 and history.undo() == "applied"
    print(text)
elif action == "invalid":
    for group, documents in json.load(sys.stdin).items():
        for bad in documents:
            try:
                journal.replay(checkpoint, 0, bad)
            except ValueError as exc:
                assert isinstance(exc, JournalConflict) == (group == "conflicts"), (group, exc, bad)
                assert ModelSnapshot.write(checkpoint) == initial
            else:
                raise AssertionError(f"Accepted {group} journal {bad}")
else:
    text = sys.stdin.buffer.read().decode("utf-8")
    try:
        model, sequence = journal.replay(checkpoint, 0, text)
        assert action == "replay" and sequence == 1
        assert model.gauges[0] is not journal.replay(checkpoint, 0, text)[0].gauges[0]
        print(ModelSnapshot.write(model))
    except JournalConflict:
        if action != "conflict":
            raise
        print(initial)
assert ModelSnapshot.write(checkpoint) == initial
