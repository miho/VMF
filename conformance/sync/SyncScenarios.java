import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.mihosoft.vmf.jackson.VMFJournalCodec;
import eu.mihosoft.vmf.runtime.core.journal.JournalBinding;
import eu.mihosoft.vmf.sync.*;
import probe.diagram.Arrow;
import probe.diagram.Diagram;
import probe.diagram.Vertex;
import probe.plant.Gauge;
import probe.plant.Panel;
import probe.workflow.Activity;
import probe.workflow.Workflow;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Drives the same two independent editors as the .NET adapter. */
public final class SyncScenarios {
    private final Workflow workflow = Workflow.newInstance();
    private final Diagram diagram = Diagram.newInstance();
    private final SyncMapping<Activity, Vertex> mapping;
    private final boolean forwardOnly;
    private SyncSession session;

    public static void main(String[] args) throws Exception {
        if ("--rejections".equals(args[0])) {
            verifyRejections(new ObjectMapper().readTree(System.in));
            return;
        }
        JsonNode scenarios = new ObjectMapper().readTree(new File(args[0]));
        for (var scenario : scenarios) new SyncScenarios(scenario).run(scenario);
        System.out.println("Java passed " + scenarios.size() + " shared sync scenarios.");
        SyncCost.verify();
        JournalSessions.verify();
        var fixtures = Path.of(args[0]);
        JournalSessions.verifyClient(Files.readString(fixtures.resolveSibling("client-proposal.json")),
                Files.readString(fixtures.resolveSibling("client-batch.json")),
                Files.readString(fixtures.resolveSibling("client-preconditions.json")));
    }

    private static void verifyRejections(JsonNode cases) throws Exception {
        var panel = Panel.newBuilder().withId("panel").build();
        panel.getGauges().add(Gauge.newBuilder().withId("gauge-0").withLevelMm(0.75).build());
        var receiver = new JournalSession<>(JournalBinding.forModel("Panel", 1, Panel.class),
                "base", panel, 0, VMFJournalCodec::read, VMFJournalCodec::write);
        var initial = receiver.checkpoint();
        for (String group : List.of("malformed", "conflicts")) {
            for (var entry : cases.get(group)) {
                try {
                    receiver.receive(entry.textValue());
                    throw new AssertionError("Accepted " + group + " journal " + entry);
                } catch (IllegalArgumentException | IOException failure) {
                    if ((failure instanceof JournalConflictException) != group.equals("conflicts")) {
                        throw new AssertionError("Misclassified " + group + " journal " + entry, failure);
                    }
                }
                if (receiver.sequence() != 0 || receiver.recover(initial)) throw new AssertionError("Changed checkpoint");
            }
        }
    }

    private SyncScenarios(JsonNode scenario) {
        forwardOnly = scenario.path("forwardOnly").asBoolean();
        mapping = WorkflowDemo.mapping(workflow, diagram, forwardOnly);
    }

    private void run(JsonNode scenario) {
        try {
            for (var step : scenario.required("steps")) {
                try {
                    for (var action : step.path("edit")) edit(action);
                    verify(step);
                } catch (RuntimeException | AssertionError error) {
                    throw new AssertionError(scenario.get("name") + " at " + step, error);
                }
            }
        } finally {
            if (session != null) session.close();
        }
    }

    private void verify(JsonNode step) {
        var selected = step.has("sameVertex") ? vertex(step.get("sameVertex").asText()) : null;
        var connection = step.has("sameArrow") ? arrow(step.get("sameArrow").asText()) : null;
        var events = new ArrayList<String>();
        var left = workflow.vmf().changes().addRecursiveListener(e -> events.add(e.propertyName()));
        var right = diagram.vmf().changes().addRecursiveListener(e -> events.add(e.propertyName()));
        try {
            var result = perform(step);
            if (step.has("issue")) {
                var expected = step.get("issue");
                check(result != null && !result.ok() && result.writes() == 0 && events.isEmpty(),
                        "Expected a blocked plan without changes, got " + events);
                var issue = result.issues().stream().filter(i -> expected.get(0).asText().equals(i.code())
                        && java.util.Objects.equals(expected.get(1).asText(null), i.key())
                        && (expected.size() < 3 || expected.get(2).asText().equals(i.rule())))
                        .findFirst().orElseThrow(() -> new AssertionError("Unexpected issues " + result.issues()));
                if ("duplicate-key".equals(issue.code())) {
                    var duplicates = new ArrayList<Object>();
                    workflow.getSteps().stream().filter(a -> issue.key().equals(a.getCode())).forEach(duplicates::add);
                    if (duplicates.size() < 2) {
                        duplicates.clear();
                        diagram.getVertices().stream().filter(v -> issue.key().equals(v.getKey())).forEach(duplicates::add);
                    }
                    check(duplicates.size() == 2 && issue.objects().size() == 2
                            && duplicates.stream().allMatch(item -> has(issue, item)), "Expected the two duplicate items");
                }
                if ("ambiguous-link".equals(issue.code())) {
                    var source = vertex(issue.key());
                    check(has(issue, source) && has(issue, activity(issue.key())), "Missing involved pair");
                    for (var arrow : diagram.getArrows()) {
                        if (arrow.getSource() == source) check(has(issue, arrow), "Missing competing arrow");
                    }
                }
            } else if (result != null) {
                check(result.ok() && result.issues().isEmpty(), "Unexpected differences " + result.issues());
            }
            if ("check".equals(step.get("op").asText())) {
                check(events.isEmpty() && result.writes() == 0, "Comparison caused a write");
            }
            if (step.has("events")) {
                var expected = new ArrayList<String>();
                step.get("events").forEach(name -> expected.add(name.asText()));
                Collections.sort(expected);
                // The shared traces name declared properties. Java additionally emits a
                // synthetic inverse when an object leaves unnamed containment.
                if (!expected.isEmpty()) events.removeIf("__vmf_prop_unnamed_container"::equals);
                Collections.sort(events);
                check(expected.equals(events), "Expected " + expected + ", observed " + events);
                if (expected.isEmpty() && result != null) check(result.writes() == 0, "Nonzero write count");
            }
            if (step.has("layout")) {
                var v = vertex(step.get("layout").asText());
                check(v.getX() == 27 && v.getY() == 58, "Lost user layout");
            }
            if (selected != null) check(vertex(selected.getKey()) == selected, "Replaced selected vertex");
            if (connection != null) check(arrow(step.get("sameArrow").asText()) == connection, "Replaced arrow");
            if (step.has("state")) verifyState(step.get("state"));
        } finally {
            left.unsubscribe();
            right.unsubscribe();
        }
    }

    private SyncResult perform(JsonNode step) {
        var direction = step.path("direction").asText("left-to-right").replace('-', '_').toUpperCase(Locale.ROOT);
        var deletion = Deletion.valueOf(step.path("deletion").asText("reject").toUpperCase(Locale.ROOT));
        switch (step.required("op").asText()) {
            case "transform": return mapping.transform(Direction.valueOf(direction));
            case "check": return mapping.check();
            case "reconcile": return mapping.reconcile(Direction.valueOf(direction), deletion);
            case "open":
                check(session == null, "Already observing");
                session = mapping.open(Propagation.valueOf(direction), deletion);
                return null;
            case "flush": return session.flush();
            case "close":
                session.close();
                session = null;
                return null;
            default: throw new AssertionError("Unknown operation " + step);
        }
    }

    private void verifyState(JsonNode rows) {
        check(workflow.getSteps().size() == rows.size() && diagram.getVertices().size() == rows.size(), "Membership");
        int arrows = 0;
        for (var row : rows) {
            String key = row.get(0).asText(), title = row.get(1).asText();
            var step = activity(key);
            check(title.equals(step.getTitle()), "Incorrect title at " + key);
            check((forwardOnly ? title.toUpperCase(Locale.ROOT) : title).equals(vertex(key).getCaption()),
                    "Incorrect caption at " + key);
            if (row.get(2).isNull()) {
                check(step.getNext() == null, "Unexpected successor at " + key);
            } else {
                String next = row.get(2).asText();
                check(step.getNext() == activity(next) && arrow(key).getTarget() == vertex(next), "Successor at " + key);
                arrows++;
            }
        }
        check(arrows == diagram.getArrows().size(), "Unexpected arrow count");
        check(mapping.check().ok(), "Full comparison disagrees with incremental result");
    }

    private void edit(JsonNode action) {
        var key = action.required(1).asText();
        var value = action.path(2).asText(null);
        switch (action.required(0).asText()) {
            case "addActivity":
                workflow.getSteps().add(Activity.newBuilder().withCode(key).withTitle(value).build());
                break;
            case "addVertex":
                diagram.getVertices().add(Vertex.newBuilder().withKey(key).withCaption(value).build());
                break;
            case "title": activity(key).setTitle(value); break;
            case "caption": vertex(key).setCaption(value); break;
            case "layout":
                vertex(key).setX(27);
                vertex(key).setY(58);
                break;
            case "next": activity(key).setNext(value == null ? null : activity(value)); break;
            case "addArrow":
                diagram.getArrows().add(Arrow.newBuilder().withSource(vertex(key)).withTarget(vertex(value)).build());
                break;
            case "retarget": arrow(key).setTarget(vertex(value)); break;
            case "removeArrow": removeLast(diagram.getArrows(), a -> a.getSource() == vertex(key)); break;
            case "removeActivity": removeLast(workflow.getSteps(), a -> key.equals(a.getCode())); break;
            case "removeVertex": removeLast(diagram.getVertices(), v -> key.equals(v.getKey())); break;
            default: throw new AssertionError("Unknown editor action " + action);
        }
    }

    private static <T> void removeLast(List<T> items, java.util.function.Predicate<T> test) {
        for (int i = items.size() - 1; i >= 0; i--) {
            if (test.test(items.get(i))) {
                items.remove(i);
                return;
            }
        }
        throw new AssertionError("Missing item to remove");
    }

    private Activity activity(String key) {
        return workflow.getSteps().stream().filter(a -> key.equals(a.getCode())).findFirst().orElseThrow();
    }

    private Vertex vertex(String key) {
        return diagram.getVertices().stream().filter(v -> key.equals(v.getKey())).findFirst().orElseThrow();
    }

    private Arrow arrow(String key) {
        var v = vertex(key);
        return diagram.getArrows().stream().filter(a -> a.getSource() == v).findFirst().orElseThrow();
    }

    private static boolean has(SyncIssue issue, Object item) {
        return issue.objects().stream().anyMatch(obj -> obj == item);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
