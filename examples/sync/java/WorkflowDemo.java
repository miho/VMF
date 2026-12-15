import eu.mihosoft.vmf.sync.*;
import probe.diagram.Arrow;
import probe.diagram.Diagram;
import probe.diagram.Vertex;
import probe.workflow.Activity;
import probe.workflow.Workflow;

import java.util.Locale;
import java.util.stream.Collectors;

/** Two independent editors share a title and one successor per activity. */
public final class WorkflowDemo {
    public static SyncMapping<Activity, Vertex> mapping(Workflow workflow, Diagram diagram) {
        return mapping(workflow, diagram, false);
    }

    public static SyncMapping<Activity, Vertex> mapping(Workflow workflow, Diagram diagram, boolean forwardOnly) {
        var rules = new SyncMapping<Activity, Vertex>(
                workflow, workflow.getSteps(), Activity.Properties.code, code -> Activity.newBuilder().withCode(code).build(),
                diagram, diagram.getVertices(), Vertex.Properties.key, key -> Vertex.newBuilder().withKey(key).build());
        if (forwardOnly) {
            // Uppercasing loses information. Do not infer the original spelling from a caption.
            rules.forward("title", Activity.Properties.title, Vertex.Properties.caption,
                    title -> title == null ? null : title.toUpperCase(Locale.ROOT));
        } else {
            rules.field("title", Activity.Properties.title, Vertex.Properties.caption);
        }

        return rules.links("next",
                () -> workflow.getSteps().stream().filter(a -> a != null && a.getNext() != null)
                        .map(a -> new Link<>(a, a.getNext(), a)).collect(Collectors.toList()),
                Activity::setNext,
                () -> diagram.getArrows().stream().filter(arrow -> arrow != null)
                        .map(arrow -> new Link<>(arrow.getSource(), arrow.getTarget(), arrow)).collect(Collectors.toList()),
                (source, target) -> connect(diagram, source, target));
    }

    // The mapping validates outgoing connections before applying any changes.
    private static void connect(Diagram diagram, Vertex source, Vertex target) {
        var arrows = diagram.getArrows();
        for (int i = 0; i < arrows.size(); i++) {
            var arrow = arrows.get(i);
            if (arrow == null || arrow.getSource() != source) continue;
            if (target == null) arrows.remove(i);
            else arrow.setTarget(target);
            return;
        }
        if (target != null) arrows.add(Arrow.newBuilder().withSource(source).withTarget(target).build());
    }

    public static void main(String[] args) {
        var pack = Activity.newBuilder().withCode("A").withTitle("Pack").build();
        var ship = Activity.newBuilder().withCode("B").withTitle("Ship").build();
        var hold = Activity.newBuilder().withCode("C").withTitle("Hold").build();
        pack.setNext(ship);
        var workflow = Workflow.newBuilder().withSteps(pack, ship, hold).build();

        var export = Diagram.newInstance();
        require(mapping(workflow, export).transform(Direction.LEFT_TO_RIGHT));
        System.out.printf("Exported %d vertices and %d arrow.%n", export.getVertices().size(), export.getArrows().size());

        // A separate diagram already has a selected vertex at a user-chosen position.
        var selected = Vertex.newBuilder().withKey("A").withCaption("Old label").withX(125).withY(64).build();
        var diagram = Diagram.newBuilder().withVertices(selected).build();
        var rules = mapping(workflow, diagram);
        var report = rules.check();
        if (report.ok() || report.writes() != 0 || !"Old label".equals(selected.getCaption()))
            throw new AssertionError("Expected a read-only comparison with differences");
        System.out.printf("Found %d differences without changing the drawing.%n", report.issues().size());
        require(rules.reconcile(Direction.LEFT_TO_RIGHT, Deletion.REJECT));
        if (!"Pack".equals(selected.getCaption())) throw new AssertionError("Expected the existing vertex to be updated");

        var shipCard = diagram.getVertices().stream().filter(v -> "B".equals(v.getKey())).findFirst().orElseThrow();
        var holdCard = diagram.getVertices().stream().filter(v -> "C".equals(v.getKey())).findFirst().orElseThrow();
        var arrow = diagram.getArrows().get(0);
        try (var session = rules.open(Propagation.BOTH, Deletion.REJECT)) {
            pack.setTitle("Prepare");
            shipCard.setCaption("Dispatch");
            require(session.flush());
            System.out.printf("Both editors now show %s followed by %s.%n", selected.getCaption(), ship.getTitle());

            pack.setNext(hold);
            require(session.flush());
            if (arrow.getTarget() != holdCard) throw new AssertionError("Expected the same arrow to point to Hold");
            arrow.setTarget(shipCard);
            require(session.flush());
            if (pack.getNext() != ship) throw new AssertionError("Expected the workflow to follow the reconnection");

            // A second arrow would give A two successors. The pending rename must wait too.
            hold.setTitle("Await review");
            var branch = Arrow.newBuilder().withSource(selected).withTarget(holdCard).build();
            diagram.getArrows().add(branch);
            var blocked = session.flush();
            var issue = blocked.issues().stream().filter(i -> "ambiguous-link".equals(i.code())).findFirst().orElseThrow();
            if (blocked.writes() != 0 || !"Hold".equals(holdCard.getCaption()))
                throw new AssertionError("A conflict must block the whole plan");
            System.out.printf("Activity %s has two outgoing arrows. Removing the extra arrow and retrying.%n", issue.key());
            diagram.getArrows().remove(diagram.getArrows().size() - 1);
            require(session.flush());
            require(rules.check());
        }
        if (selected.getX() != 125 || selected.getY() != 64 || !"Await review".equals(holdCard.getCaption()))
            throw new AssertionError("Expected the pending rename and the original layout");
        System.out.printf("Applied '%s' and kept the selected vertex at (%.0f, %.0f).%n",
                holdCard.getCaption(), selected.getX(), selected.getY());
    }

    private static void require(SyncResult result) {
        if (!result.ok()) throw new IllegalStateException("Unexpected differences " + result.issues());
    }
}
