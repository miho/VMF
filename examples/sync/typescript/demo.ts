import { Workflow, Activity } from "./workflow/probe/workflow/model.g.js";
import { Diagram, Vertex } from "./diagram/probe/diagram/model.g.js";
import { mapping } from "./workflow-demo.js";

const workflow = new Workflow(), diagram = new Diagram();
const ship = Object.assign(new Activity(), { code: "B", title: "Ship" });
const pack = Object.assign(new Activity(), { code: "A", title: "Pack", next: ship });
const selected = Object.assign(new Vertex(), { key: "A", x: 125, y: 64 });
workflow.steps.add(pack);
workflow.steps.add(ship);
diagram.vertices.add(selected);
const rules = mapping(workflow, diagram);
if (!rules.reconcile("left-to-right", "reject").ok) throw new Error("Initial conflict");
const session = rules.open("both", "reject");
try {
    selected.caption = "Wrap";
    if (!session.flush().ok || pack.title !== "Wrap" || diagram.arrows.at(0).source !== selected || selected.x !== 125) {
        throw new Error("Unexpected synchronization result");
    }
    console.log("TypeScript synchronized", pack.title, "at", selected.x, selected.y);
} finally {
    session.close();
}
