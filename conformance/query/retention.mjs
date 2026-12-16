// Run in a separate Node process with --expose-gc against the installed packages.
import assert from "node:assert/strict";
import { ModelQuery } from "@mihosoft/vmf-query";
import { Gauge, GaugeProperties, ModelSnapshot, Panel } from "./js/probe/plant/model.g.js";

function closedQuery(panel) {
    const live = ModelQuery.from(panel, Gauge, ModelSnapshot.registry).observe();
    live.close();
    return new WeakRef(live);
}

function closedHandles() {
    const panel = new Panel(), gauge = new Gauge();
    gauge.levelMm = 90;
    panel.gauges.add(gauge);
    const live = ModelQuery.from(panel, Gauge, ModelSnapshot.registry)
        .where(GaugeProperties.levelMm, n => n === gauge.levelMm)
        .warnWhen(GaugeProperties.levelMm, n => n > 80, "high", "Above 80").observe();
    assert.equal(live.items[0], gauge);
    assert.equal(live.issues[0].object, gauge);
    const stop = live.onChanged(() => panel.validate());
    live.close();
    return { live, stop, panel: new WeakRef(panel), gauge: new WeakRef(gauge) };
}

const root = new Panel();
const query = closedQuery(root);
const handles = closedHandles();
for (let i = 0; i < 5; i++) {
    await new Promise(setImmediate);
    global.gc();
}
assert.equal(query.deref(), undefined, "a model listener retained the closed query");
assert.equal(handles.panel.deref(), undefined, "a closed handle retained the root");
assert.equal(handles.gauge.deref(), undefined, "a cached warning or predicate retained a gauge");
assert.equal(root.gauges.count, 0);
handles.stop();
handles.live.close();
console.log("Node released both the closed query and its captured graph.");
