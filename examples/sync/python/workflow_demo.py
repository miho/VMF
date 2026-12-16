"""Connect two generated editors through explicit field and connection rules."""
from vmf_sync import Link, SyncMapping
from probe.workflow.model import Activity, ActivityProperties, Workflow
from probe.diagram.model import Arrow, Diagram, Vertex, VertexProperties


def by_key(workflow: Workflow, diagram: Diagram) -> SyncMapping[Activity, Vertex]:
    return SyncMapping(
        workflow, workflow.steps, ActivityProperties.code, lambda code: Activity(code=code),
        diagram, diagram.vertices, VertexProperties.key, lambda key: Vertex(key=key),
    )


def mapping(workflow: Workflow, diagram: Diagram, forward_only: bool = False) -> SyncMapping[Activity, Vertex]:
    rules = by_key(workflow, diagram)
    if forward_only:
        rules.field("title", ActivityProperties.title, VertexProperties.caption,
                    lambda title: title.upper() if title is not None else None)
    else:
        rules.field("title", ActivityProperties.title, VertexProperties.caption)

    def connect(source: Vertex, target: Vertex | None) -> None:
        for arrow in diagram.arrows:
            if arrow.source is source:
                if target is None:
                    diagram.arrows.remove(arrow)
                else:
                    arrow.target = target
                return
        if target is not None:
            diagram.arrows.add(Arrow(source=source, target=target))

    def successor(source: Activity, target: Activity | None) -> None:
        source.next = target

    return rules.links(
        "next",
        lambda: (Link(a, a.next, a) for a in workflow.steps if a.next is not None), successor,
        lambda: (Link(edge.source, edge.target, edge) for edge in diagram.arrows), connect,
    )


if __name__ == "__main__":
    ship = Activity(code="B", title="Ship")
    pack = Activity(code="A", title="Pack", next=ship)
    selected = Vertex(key="A", x=125, y=64)
    drawing = Diagram(vertices=[selected])
    editors = mapping(Workflow(steps=[pack, ship]), drawing)
    assert editors.reconcile("left-to-right", "reject").ok
    with editors.open("both", "reject") as session:
        selected.caption = "Wrap"
        assert session.flush().ok and pack.title == "Wrap"
        assert drawing.arrows[0].source is selected and selected.x == 125
        print(f"Python synchronized {pack.title} at ({selected.x}, {selected.y})")
