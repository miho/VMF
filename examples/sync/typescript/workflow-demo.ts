import { SyncMapping } from "@mihosoft/vmf-sync";
import { Activity, ActivityProperties, Workflow } from "./workflow/probe/workflow/model.g.js";
import { Arrow, Diagram, Vertex, VertexProperties } from "./diagram/probe/diagram/model.g.js";

export function byKey(workflow: Workflow, diagram: Diagram): SyncMapping<Activity, Vertex> {
    return new SyncMapping(
        { root: workflow, items: workflow.steps, key: ActivityProperties.code,
            create: code => Object.assign(new Activity(), { code }) },
        { root: diagram, items: diagram.vertices, key: VertexProperties.key,
            create: key => Object.assign(new Vertex(), { key }) },
    );
}

export function mapping(workflow: Workflow, diagram: Diagram, forwardOnly = false): SyncMapping<Activity, Vertex> {
    const rules = byKey(workflow, diagram);
    if (forwardOnly) {
        rules.field("title", ActivityProperties.title, VertexProperties.caption, title => title?.toUpperCase() ?? null);
    } else {
        rules.field("title", ActivityProperties.title, VertexProperties.caption);
    }
    return rules.links("next", {
        *read() {
            for (const a of workflow.steps) if (a.next) yield { source: a, target: a.next, connection: a };
        },
        write(source, target) { source.next = target; },
    }, {
        *read() {
            for (const edge of diagram.arrows) yield { source: edge.source, target: edge.target, connection: edge };
        },
        write(source, target) {
            for (const arrow of diagram.arrows) {
                if (arrow.source !== source) continue;
                if (target === null) diagram.arrows.remove(arrow);
                else arrow.target = target;
                return;
            }
            if (target) diagram.arrows.add(Object.assign(new Arrow(), { source, target }));
        },
    });
}
