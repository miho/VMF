// Compiled with the generated models. An unused @ts-expect-error fails the gate.
import { Activity, ActivityProperties, ReadOnlyActivityProperties, Workflow, WorkflowProperties }
    from "./workflow/probe/workflow/model.g.js";
import { byKey } from "./workflow-demo.js";
import { Diagram, Vertex, VertexProperties } from "./diagram/probe/diagram/model.g.js";

function types(activity: Activity, workflow: Workflow, vertex: Vertex): void {
    const value: string | null = ActivityProperties.title.get(activity);
    ActivityProperties.title.set(activity, value);
    // @ts-expect-error wrong owner
    ActivityProperties.title.get(vertex);
    // @ts-expect-error wrong value
    ActivityProperties.title.set(activity, 42);
    // @ts-expect-error managed collection
    WorkflowProperties.steps.set(workflow, []);
    // @ts-expect-error projected value
    ReadOnlyActivityProperties.title.set(activity.asReadOnly(), value);
    const rules = byKey(workflow, new Diagram());
    // @ts-expect-error incompatible field types need an explicit conversion
    rules.field("bad", ActivityProperties.title, VertexProperties.x);
    // @ts-expect-error projected receiver
    ActivityProperties.title.set(activity.asReadOnly(), value);
}
