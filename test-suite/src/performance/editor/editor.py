"""One warmed sample per workload in a fresh Python process."""
from contextlib import nullcontext
import json
import sys
import time

from probe.plant.model import Panel, Gauge, ModelSnapshot
from vmf_runtime import UndoHistory, Journal, JournalRecorder


def run(operation, size, count):
    root = Panel(id="panel", gauges=[Gauge(id=f"g{i}") for i in range(size)])
    x, y = root.gauges[0], root.gauges[size - 1]
    single, cycle = operation == "write", operation == "undo-redo"

    def move():
        with root.vmf_changes.edit():
            x.level_mm += 1
            y.level_mm += 1

    binding = Journal(ModelSnapshot.registry, "Panel", 1, "start")
    recorder = JournalRecorder.open(root, binding) if operation == "edit-journal" else nullcontext()
    with UndoHistory.open(root, 100) as history, recorder as journal:
        if cycle:
            move()
        start = time.perf_counter_ns()
        for _ in range(count):
            if cycle:
                if history.undo() != "applied" or history.redo() != "applied":
                    raise RuntimeError("History refused a move")
            elif single:
                x.level_mm += 1
            else:
                move()
                if journal:
                    journal.publish_frame()
        elapsed = time.perf_counter_ns() - start
        if journal:
            assert len(json.loads(journal.finish())["transactions"]) == count
        expected = 1 if cycle else count
        assert x.level_mm == expected and y.level_mm == (0 if single else expected)
        assert history.undo() == "applied"
        assert x.level_mm == expected - 1 and y.level_mm == (0 if single else expected - 1)
        return elapsed


for spec in sys.argv[1:]:
    op, n, repetitions = spec.split(":")
    run(op, int(n), max(2, int(repetitions) // 4))
    print(run(op, int(n), int(repetitions)))
