from pathlib import Path
import sys

from demo.stock.model import Inventory, ModelSnapshot
from vmf_runtime import SnapshotProtobuf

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
