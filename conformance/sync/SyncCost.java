import com.fasterxml.jackson.databind.ObjectMapper;
import eu.mihosoft.vmf.jackson.VMFJacksonModule;
import eu.mihosoft.vmf.sync.*;
import probe.diagram.Diagram;
import probe.diagram.Vertex;
import probe.workflow.Activity;
import probe.workflow.Workflow;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/** Cross-check the incremental plan against fresh scans and the editors' own change streams. */
final class SyncCost {
    static void verify() throws Exception {
        reload();
        reverseConversion();
        openDuringInsertion();
        applicationFailure();
        for (int count : new int[]{1, 64, 4096}) scaling(count);
        disposal();
    }

    private static Activity step(String key) {
        return Activity.newBuilder().withCode(key).withTitle("Step " + key).build();
    }

    private static SyncMapping<Activity, Vertex> pair(Workflow workflow, Diagram diagram) {
        return new SyncMapping<>(workflow, workflow.getSteps(), Activity.Properties.code, SyncCost::step,
                diagram, diagram.getVertices(), Vertex.Properties.key, key -> Vertex.newBuilder().withKey(key).build());
    }

    private static void reload() throws Exception {
        var a = step("A");
        var b = step("B");
        a.setNext(b);
        b.setNext(a);
        var workflow = Workflow.newBuilder().withSteps(a, b).build();
        var diagram = Diagram.newInstance();
        require(WorkflowDemo.mapping(workflow, diagram).transform(Direction.LEFT_TO_RIGHT));
        diagram.getVertices().get(0).setX(75);

        var mapper = new ObjectMapper().registerModule(VMFJacksonModule.newInstance().withReferences(true));
        var loaded = mapper.readValue(mapper.writeValueAsBytes(workflow), Workflow.class);
        var restored = mapper.readValue(mapper.writeValueAsBytes(diagram), Diagram.class);
        var selected = restored.getVertices().get(0);
        var connection = restored.getArrows().get(0);
        var edited = loaded.getSteps().stream().filter(item -> item.getCode().equals(selected.getKey()))
                .findFirst().orElseThrow();
        check(edited != a && edited != b && edited.getNext().getNext() == edited, "Restored cycle");
        edited.setTitle("Revised");
        var mapping = WorkflowDemo.mapping(loaded, restored);
        var result = mapping.reconcile(Direction.LEFT_TO_RIGHT, Deletion.REJECT);
        require(result);
        check(result.writes() == 1 && selected == restored.getVertices().get(0) && selected.getX() == 75
                && "Revised".equals(selected.getCaption()) && connection == restored.getArrows().get(0),
                "Preserve selection, layout and connections across independent reloads");
        require(mapping.check());
    }

    private static void scaling(int size) {
        var items = new ArrayList<Activity>(size);
        for (int i = 0; i < size; i++) items.add(step(Integer.toString(i)));
        var workflow = Workflow.newInstance();
        workflow.getSteps().addAll(items);
        var diagram = Diagram.newInstance();
        int[] conversions = {0}, scans = {0}, events = {0};
        var mapping = pair(workflow, diagram)
                .field("title", Activity.Properties.title, Vertex.Properties.caption,
                        value -> { conversions[0]++; return value; }, value -> value)
                .links("next", () -> { scans[0]++; return List.of(); }, Activity::setNext,
                        () -> { scans[0]++; return List.of(); }, (source, target) -> {
                            throw new AssertionError("Unexpected link change");
                        });
        require(mapping.transform(Direction.LEFT_TO_RIGHT));
        var edited = items.get(size / 2);
        var listener = diagram.vmf().changes().addRecursiveListener(e -> {
            check(Vertex.Properties.caption.matches(e), "Expected only a caption write");
            check(((Vertex) e.object()).getKey().equals(edited.getCode()), "Wrong correspondence");
            events[0]++;
        });
        var session = mapping.open(Propagation.BOTH, Deletion.REJECT);
        try (session) {
            conversions[0] = scans[0] = 0;
            edited.setTitle("Revised");
            check(events[0] == 0, "Applied before flush");
            var result = session.flush();
            require(result);
            check(result.writes() == 1 && events[0] == 1 && result.examined() == 1, "Expected one mapped change");
            check(scans[0] == 0 && conversions[0] == 1, "Unexpected scan on rename");
            System.out.printf("Java %d pairs, rename examined %d, %d conversions, %d link scans, %d write%n",
                    size, result.examined(), conversions[0], scans[0], events[0]);
            conversions[0] = 0;
            require(mapping.check());
            check(conversions[0] >= size && scans[0] >= 2, "Full check must examine both graphs");
            check(session.flush().writes() == 0 && events[0] == 1, "Echo after application");
        }
        edited.setTitle("Independent");
        check(events[0] == 1, "Still propagating after close");
        assertClosed(session);
        listener.unsubscribe();
    }

    private static void reverseConversion() {
        var item = step("A");
        var workflow = Workflow.newBuilder().withSteps(item).build();
        var diagram = Diagram.newInstance();
        var mapping = pair(workflow, diagram).field("title", Activity.Properties.title, Vertex.Properties.caption,
                title -> "[" + title + "]", caption -> caption.substring(1, caption.length() - 1));
        require(mapping.transform(Direction.LEFT_TO_RIGHT));
        var card = diagram.getVertices().get(0);
        try (var session = mapping.open(Propagation.BOTH, Deletion.REJECT)) {
            var history = diagram.vmf().changes();
            history.start();
            card.setCaption("[New]");
            history.stop();
            require(session.flush());
            check("New".equals(item.getTitle()), "Explicit reverse mapping");
            history.transactions().get(0).undo();
            require(session.flush());
            check("Step A".equals(item.getTitle()), "Reverse mapping after undo");
            card.setCaption("no brackets");
            var invalid = session.flush();
            check(!invalid.ok() && invalid.writes() == 0 && "invalid-reverse".equals(invalid.issues().get(0).code())
                    && "Step A".equals(item.getTitle()), "A reverse conversion must reproduce its input");
            card.setCaption("[Retry]");
            require(session.flush());
            check("Retry".equals(item.getTitle()), "Corrected conversion");
        }
    }

    private static void openDuringInsertion() {
        var workflow = Workflow.newInstance();
        var diagram = Diagram.newInstance();
        var step = step("A");
        var vertex = Vertex.newBuilder().withKey("A").withCaption(step.getTitle()).build();
        diagram.getVertices().add(vertex);
        var mapping = WorkflowDemo.mapping(workflow, diagram);
        var opened = new SyncSession[1];
        var first = workflow.vmf().changes().addRecursiveListener(e -> {
            if ("steps".equals(e.propertyName())) opened[0] = mapping.open(Propagation.BOTH, Deletion.REJECT);
        });
        var second = workflow.vmf().changes().addRecursiveListener(e -> {
            if ("steps".equals(e.propertyName())) step.setTitle("Initialized");
        });
        try {
            workflow.getSteps().add(step);
            try (var session = opened[0]) {
                require(session.flush());
                check("Initialized".equals(vertex.getCaption()), "Late initialization was lost");
            }
        } finally {
            first.unsubscribe();
            second.unsubscribe();
        }
    }

    private static void applicationFailure() {
        var item = step("A");
        var workflow = Workflow.newBuilder().withSteps(item).build();
        var diagram = Diagram.newInstance();
        var mapping = WorkflowDemo.mapping(workflow, diagram);
        require(mapping.transform(Direction.LEFT_TO_RIGHT));
        var failure = new IllegalStateException("Editor disconnected");
        var listener = diagram.vmf().changes().addRecursiveListener(e -> { throw failure; });
        var session = mapping.open(Propagation.BOTH, Deletion.REJECT);
        item.setTitle("Still applied");
        try {
            session.flush();
            throw new AssertionError("Listener failure missing");
        } catch (IllegalStateException ex) {
            check(ex == failure, "Lost original failure");
        } finally {
            listener.unsubscribe();
        }
        assertClosed(session);
        check("Still applied".equals(diagram.getVertices().get(0).getCaption()), "Applied value lost");
        require(mapping.check());
        item.setTitle("Recovered");
        require(mapping.reconcile(Direction.LEFT_TO_RIGHT, Deletion.REJECT));
        require(mapping.check());
    }

    private static void assertClosed(SyncSession session) {
        try {
            session.flush();
            throw new AssertionError("Expected a closed session");
        } catch (IllegalStateException expected) {
            session.close();
        }
    }

    private static void disposal() {
        var retained = Workflow.newBuilder().withSteps(step("A")).build();
        var other = close(retained);
        var handles = close(Workflow.newBuilder().withSteps(step("B")).build());
        var control = new WeakReference<>(new Object());
        System.gc();
        System.gc();
        if (control.get() == null) {
            check(((WeakReference<?>) other[2]).get() == null, "A live workflow retained its diagram");
            check(((WeakReference<?>) handles[1]).get() == null && ((WeakReference<?>) handles[2]).get() == null,
                    "Closed session retained models");
            System.out.println("Java released both graphs after close.");
        }
        Reference.reachabilityFence(retained);
        Reference.reachabilityFence(other);
        Reference.reachabilityFence(handles);
    }

    private static Object[] close(Workflow workflow) {
        var diagram = Diagram.newInstance();
        var mapping = WorkflowDemo.mapping(workflow, diagram);
        require(mapping.transform(Direction.LEFT_TO_RIGHT));
        try (var session = mapping.open(Propagation.BOTH, Deletion.REJECT)) {
            workflow.getSteps().get(0).setTitle("Pending");
            return new Object[]{session, new WeakReference<>(workflow), new WeakReference<>(diagram)};
        }
    }

    private static void require(SyncResult result) {
        check(result.ok(), "Unexpected issues " + result.issues());
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
