import assert from "node:assert/strict";
import { readFileSync, writeFileSync } from "node:fs";
import { basename, join } from "node:path";
import { Journal, SnapshotProtobuf } from "@mihosoft/vmf-runtime";
import { Inventory, ModelSnapshot } from "./demo/stock/model.g.js";

if (process.argv[2] === "--segments") {
    const { run } = await import("./segments.mjs");
    run(...process.argv.slice(3));
    process.exit(0);
}

if (process.argv[2] === "--record") {
    const { Panel, Gauge, ModelSnapshot: plant } = await import("./probe/plant/model.g.js");
    const checkpoint = SnapshotProtobuf.read(readFileSync(process.argv[3]), Panel, plant.registry);
    const journal = new Journal(plant.registry, "Panel", 1, "base", { wireNames: true });
    const data = journal.recordFrameProtobuf(checkpoint, 40, panel => {
        panel.gauges.add(Object.assign(new Gauge(), { id: "gauge-1", levelMm: 4.15 }));
        panel.gauges.at(0).levelMm = 3.45;
    });
    writeFileSync(process.argv[4], data);
    process.exit(0);
}

if (process.argv[2] === "--replay") {
    const { Panel, ModelSnapshot: plant } = await import("./probe/plant/model.g.js");
    const [source, id, position, document, output, snapshot] = process.argv.slice(3);
    const checkpoint = SnapshotProtobuf.read(readFileSync(source), Panel, plant.registry);
    const journal = new Journal(plant.registry, "Panel", 1, id, { wireNames: true });
    const { model } = document.endsWith(".pb")
        ? journal.replayProtobuf(checkpoint, Number(position), readFileSync(document))
        : journal.replay(checkpoint, Number(position), readFileSync(document, "utf8"));
    writeFileSync(output, SnapshotProtobuf.write(model, plant.registry));
    if (snapshot) writeFileSync(snapshot, plant.write(model));
    process.exit(0);
}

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
