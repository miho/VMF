"""Static contract checks. Run mypy with --warn-unused-ignores on the generated demo."""

from typing import TYPE_CHECKING

from probe.workflow.model import Activity, Workflow, ActivityProperties, WorkflowProperties, ReadOnlyActivityProperties
from probe.diagram.model import Vertex, VertexProperties, Diagram
from workflow_demo import by_key

if TYPE_CHECKING:
    a, w, v, d = Activity(), Workflow(), Vertex(), Diagram()
    title = ActivityProperties.title
    title.set(a, "Plan")
    title.get(v)  # type: ignore[arg-type]
    title.set(a, 123)  # type: ignore[arg-type]
    title.set(a.as_read_only(), "no")  # type: ignore[arg-type]
    ReadOnlyActivityProperties.title.set(a.as_read_only(), "no")  # type: ignore[attr-defined]
    WorkflowProperties.steps.set(w, [])  # type: ignore[attr-defined]
    by_key(w, d).field("title", title, VertexProperties.caption)
    by_key(w, d).field("bad", title, VertexProperties.x)  # type: ignore[misc]
