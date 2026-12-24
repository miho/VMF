from pathlib import Path
import sys

from demo.stock.model import Inventory, ModelSnapshot
from vmf_runtime import Journal, SnapshotProtobuf

if sys.argv[1] == "--segments":
    from segments import run
    run(Path(sys.argv[2]), sys.argv[3])
    sys.exit(0)

if sys.argv[1] == "--record":
    from probe.plant.model import Panel, Gauge, ModelSnapshot as Plant

    def attach(panel):
        panel.gauges.add(Gauge(id="gauge-1", level_mm=4.15))
        panel.gauges[0].level_mm = 3.45

    base = SnapshotProtobuf.read(Path(sys.argv[2]).read_bytes(), Panel, Plant.registry)
    journal = Journal[Panel](Plant.registry, "Panel", 1, "base", wire_names=True)
    Path(sys.argv[3]).write_bytes(journal.record_frame_protobuf(base, 40, attach))
    sys.exit(0)

if sys.argv[1] == "--replay":
    from probe.plant.model import Panel, ModelSnapshot as Plant
    _, _, source, checkpoint_id, position, document, output, *snapshot = sys.argv
    checkpoint = SnapshotProtobuf.read(Path(source).read_bytes(), Panel, Plant.registry)
    journal = Journal[Panel](Plant.registry, "Panel", 1, checkpoint_id, wire_names=True)
    if document.endswith(".pb"):
        result, _ = journal.replay_protobuf(checkpoint, int(position), Path(document).read_bytes())
    else:
        result, _ = journal.replay(checkpoint, int(position), Path(document).read_text(encoding="utf-8"))
    Path(output).write_bytes(SnapshotProtobuf.write(result, Plant.registry))
    if snapshot:
        Path(snapshot[0]).write_text(Plant.write(result), encoding="utf-8")
    sys.exit(0)

for file in sys.argv[2:]:
    path = Path(file)
    reject = path.name.startswith("reject-")
    try:
        stock = SnapshotProtobuf.read(path.read_bytes(), Inventory, ModelSnapshot.registry)
    except ValueError as ex:
        if reject and "variant 3" in str(ex):
            continue
        raise
    if reject or stock.selected is None or stock.selected is not stock.items[0]:
        raise AssertionError(path)
    stock.count += 1
    (Path(sys.argv[1]) / path.name).write_bytes(SnapshotProtobuf.write(stock, ModelSnapshot.registry))
