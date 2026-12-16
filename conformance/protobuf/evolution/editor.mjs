import assert from "node:assert/strict";
import { readFileSync, writeFileSync } from "node:fs";
import { basename, join } from "node:path";
import { SnapshotProtobuf } from "@mihosoft/vmf-runtime";
import { Inventory, ModelSnapshot } from "./demo/stock/model.g.js";

const { registry } = ModelSnapshot;
for (const path of process.argv.slice(3)) {
    const name = basename(path);
    const input = readFileSync(path);
    const read = () => SnapshotProtobuf.read(input, Inventory, registry);
    if (name.startsWith("reject-")) {
        assert.throws(read, /variant 3/);
        continue;
    }
    const stock = read();
    assert.ok(stock.selected && stock.selected === Array.from(stock.items)[0], path);
    stock.count++;
    writeFileSync(join(process.argv[2], name), SnapshotProtobuf.write(stock, registry));
}
