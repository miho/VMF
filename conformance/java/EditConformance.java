package eu.mihosoft.vmf.conformance;

import eu.mihosoft.vmf.conformance.values.ArchiveNode;
import eu.mihosoft.vmf.example.workshops.Station;
import eu.mihosoft.vmf.example.workshops.Workshop;
import eu.mihosoft.vmf.example.workshops.WorkshopSite;
import eu.mihosoft.vmf.runtime.core.Change;
import eu.mihosoft.vmf.runtime.core.ChangeRecorder;
import eu.mihosoft.vmf.runtime.core.EditBatch;
import eu.mihosoft.vmf.runtime.core.UndoHistory;
import eu.mihosoft.vmf.runtime.core.VObject;
import eu.mihosoft.vmf.runtime.core.journal.JournalBinding;
import eu.mihosoft.vmf.runtime.core.journal.JournalRecorder;
import eu.mihosoft.vmf.runtime.core.journal.JournalReplayer;
import vjavax.observer.Subscription;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

final class EditConformance {
    private EditConformance() {}

    public static void main(String[] args) {
        workshop();
        for (boolean recording : List.of(false, true)) causalOrder(recording);
        failedMove();
        failuresAndReentry();
        subscriptions();
        sessions();
        liveHistory();
        journal();
        System.out.println("Java verified explicit edit scopes, causal batches, failure and recording boundaries.");
    }

    private static void workshop() {
        var site = WorkshopSite.newInstance();
        var left = Workshop.newInstance();
        var right = Workshop.newInstance();
        site.getWorkshops().add(left);
        site.getWorkshops().add(right);
        var station = Station.newBuilder().withName("Start").build();
        left.getStations().add(station);
        var external = Station.newInstance();
        left.getFavorites().add(external);
        var batches = new ArrayList<EditBatch>();
        var inverse = new ArrayList<EditBatch>();
        var childSubscription = station.vmf().changes().afterEdit(inverse::add);
        var live = new ArrayList<Change>();
        var changes = site.vmf().changes();
        var observe = changes.addRecursiveListener(live::add);
        var subscription = changes.afterEdit(batch -> {
            check(!left.getStations().contains(station) && right.getStations().get(0) == station
                    && station.getWorkshop() == right && "Inspection".equals(station.getName()), "settled graph");
            batches.add(batch);
        });
        station.setName("Unscoped");
        site.vmf().edit(() -> station.setName("Unscoped"));
        check(batches.isEmpty(), "empty and unscoped edits");
        live.clear();
        site.vmf().edit(() -> {
            station.vmf().edit(() -> station.setWorkshop(right));
            site.vmf().edit(() -> station.setName("Inspection"));
            external.setName("Outside");
            check(batches.isEmpty(), "still inside outer edit");
        });
        check(batches.size() == 1 && batches.get(0).failure().isEmpty(), "one successful batch");
        var events = batches.get(0).changes();
        check(events.equals(live), "all recursive changes in order");
        check(events.stream().map(Change::propertyName).collect(Collectors.toList())
                .equals(List.of("stations", "stations", "name")), "owner removal, addition, rename");
        check(inverse.size() == 1, "station has a separate scope");
        var links = inverse.get(0).changes();
        check(!links.isEmpty() && links.stream().allMatch(change -> change.object() == station
                        && change.propertyName().equals("workshop"))
                && links.get(0).propertyChange().orElseThrow().oldValue() == left
                && links.get(links.size() - 1).propertyChange().orElseThrow().newValue() == right,
                "inverse transition is visible on the station");
        check(events.get(0).object() == left && events.get(0).referenceSetChange().orElseThrow().removed().get(0) == station,
                "original owner removal");
        check(events.stream().anyMatch(change -> change.object() == right
                && change.referenceSetChange().orElseThrow().added().get(0) == station), "new owner addition");
        check(events.stream().noneMatch(change -> change.object() == external), "no reference traversal");
        check(events.get(events.size() - 1).object() == station, "final rename");
        try {
            events.clear();
            throw new AssertionError("mutable batch");
        } catch (UnsupportedOperationException expected) { }
        subscription.unsubscribe();
        childSubscription.unsubscribe();
        observe.unsubscribe();
        site.vmf().edit(() -> station.setName("Closed"));
        check(batches.size() == 1 && changes.all().isEmpty(), "disposed, no recording");
    }

    private static void causalOrder(boolean recording) {
        var root = ArchiveNode.newInstance();
        var child = ArchiveNode.newInstance();
        child.setName("A");
        root.getChildren().add(child);
        var live = new ArrayList<String>();
        var changes = root.vmf().changes();
        var nested = child.vmf().changes().addPropertyListener("name", event -> {
            if ("B".equals(value(event))) child.setName("A");
        });
        var trace = changes.addRecursiveListener(event -> live.add(value(event)));
        var batches = new ArrayList<EditBatch>();
        var inner = new ArrayList<EditBatch>();
        var subscription = changes.afterEdit(batches::add);
        var overlap = child.vmf().changes().afterEdit(inner::add);
        if (recording) changes.start();
        root.vmf().edit(() -> {
            child.vmf().edit(() -> child.setName("B"));
            check(inner.size() == 1 && batches.isEmpty(), "independent root boundaries");
        });
        nested.unsubscribe();
        trace.unsubscribe();
        overlap.unsubscribe();
        check(live.equals(List.of("A", "B")), "immediate nested delivery");
        check(values(batches.get(0)).equals(List.of("B", "A")) && values(inner.get(0)).equals(List.of("B", "A")),
                "trigger before nested writes on both roots");
        check(changes.transactions().isEmpty(), "scope never publishes");
        if (recording) {
            changes.stop();
            var transaction = changes.transactions().get(0);
            check(transaction.changes().stream().map(EditConformance::value).collect(Collectors.toList())
                    .equals(List.of("B", "A")), "native recording remains causal");
            root.vmf().edit(transaction::undo);
            root.vmf().edit(() -> transaction.changes().forEach(change -> change.apply(change.object())));
            check(batches.size() == 3 && values(batches.get(1)).equals(List.of("B", "A"))
                    && values(batches.get(2)).equals(List.of("B", "A")), "undo and redo batches");
        } else {
            check(changes.all().isEmpty(), "scope never starts recording");
        }
        subscription.unsubscribe();
    }

    // A listener can see a removal before the body fails. A later undo is another visible edit.
    private static void failedMove() {
        var root = ArchiveNode.newInstance();
        var left = ArchiveNode.newInstance();
        var right = ArchiveNode.newInstance();
        var child = ArchiveNode.newBuilder().withName("Draft").build();
        root.getChildren().addAll(List.of(left, right));
        var original = left.getChildren();
        original.addAll(List.of(ArchiveNode.newInstance(), child, ArchiveNode.newInstance()));
        var batches = new ArrayList<EditBatch>();
        var moves = new ArrayList<Integer>();
        var watch = left.vmf().changes().addLocalListener(event -> moves.add(original.size()));
        var done = root.vmf().changes().afterEdit(batches::add);
        var failure = new IllegalStateException("cancel");
        try (var history = UndoHistory.open(root)) {
            try {
                root.vmf().edit(() -> {
                    child.setName("Moved");
                    child.setParent(right);
                    check(moves.equals(List.of(2)) && batches.isEmpty(), "immediate list delivery before failure");
                    throw failure;
                });
                throw new AssertionError("missing failure");
            } catch (IllegalStateException ex) { check(ex == failure, "original failure"); }
            check(child.getParent() == right && right.getChildren().get(0) == child && "Moved".equals(child.getName())
                    && batches.size() == 1 && batches.get(0).failure().orElseThrow() == failure, "failed move stays live");
            check(history.undo() == UndoHistory.Result.APPLIED && !history.canUndo()
                    && moves.equals(List.of(2, 3)) && original.get(1) == child && child.getParent() == left
                    && "Draft".equals(child.getName()), "one visible undo restores identity, order and name");
            check(history.redo() == UndoHistory.Result.APPLIED && child.getParent() == right
                    && "Moved".equals(child.getName()) && batches.size() == 3, "redo failed move");
        } finally {
            done.unsubscribe();
            watch.unsubscribe();
        }
    }

    private static void failuresAndReentry() {
        var root = ArchiveNode.newInstance();
        var changes = root.vmf().changes();
        var batches = new ArrayList<EditBatch>();
        var liveFailure = new IllegalStateException("live");
        var completionFailure = new IllegalArgumentException("completion");
        var live = changes.addLocalListener(event -> { throw liveFailure; });
        var first = changes.afterEdit(batch -> { throw completionFailure; });
        var second = changes.afterEdit(batches::add);
        try {
            root.vmf().edit(() -> root.setName("Partial"));
            throw new AssertionError("missing observer failure");
        } catch (IllegalStateException expected) {
            check(expected == liveFailure && expected.getSuppressed()[0] == completionFailure, "first failure");
        }
        check(batches.get(0).failure().orElseThrow() == liveFailure && "Partial".equals(root.getName()), "partial batch");
        live.unsubscribe();
        try {
            root.vmf().edit(() -> root.setName("Success"));
            throw new AssertionError("missing completion failure");
        } catch (IllegalArgumentException expected) {
            check(expected == completionFailure && batches.get(1).failure().isEmpty(), "body succeeded");
        }
        first.unsubscribe();
        var reentrant = changes.afterEdit(batch -> {
            if ("Outer".equals(root.getName())) {
                root.setName("Unscoped");
                root.vmf().edit(() -> root.setName("Inner"));
                check(values(batch).equals(List.of("Outer")), "batch remains fixed");
            }
        });
        root.vmf().edit(() -> root.setName("Outer"));
        check(batches.size() == 4 && values(batches.get(3)).equals(List.of("Inner")), "fresh scope in completion");
        reentrant.unsubscribe();
        second.unsubscribe();
    }

    private static void subscriptions() {
        var root = ArchiveNode.newInstance();
        var changes = root.vmf().changes();
        var batches = new ArrayList<EditBatch>();
        var local = new Subscription[1];
        local[0] = changes.addLocalListener(event -> local[0].unsubscribe());
        java.util.function.Consumer<EditBatch> callback = batches::add;
        var first = changes.afterEdit(callback);
        var second = changes.afterEdit(callback);
        var late = new ArrayList<Subscription>();
        root.vmf().edit(() -> {
            root.setName("First");
            first.unsubscribe();
            first.unsubscribe();
            late.add(changes.afterEdit(callback));
        });
        check(batches.size() == 1, "only active throughout the scope");
        check(values(batches.get(0)).equals(List.of("First")), "local relay removal never duplicates a batch entry");
        root.vmf().edit(() -> root.setName("Next"));
        check(batches.size() == 3 && batches.get(1) == batches.get(2), "duplicate subscriptions share one batch");
        second.unsubscribe();
        late.get(0).unsubscribe();
    }

    private static void sessions() {
        var root = ArchiveNode.newInstance();
        root.setName("start");
        var history = UndoHistory.open(root, 2);
        try {
            UndoHistory.open(root);
            throw new AssertionError("duplicate owner");
        } catch (IllegalStateException expected) { }
        var recorder = ChangeRecorder.open(root);
        var tx = ChangeRecorder.capture(root, () -> {
            root.setName("one");
            root.setName("two");
        });
        check(history.undo() == UndoHistory.Result.APPLIED && root.getName().equals("one"), "independent steps");
        check(recorder.changes().size() == 3 && recorder.publishTransaction().changes().size() == 3, "record undo");
        check(recorder.publishTransaction().changes().isEmpty() && recorder.transactions().size() == 1, "empty");
        recorder.close();
        check(history.redo() == UndoHistory.Result.APPLIED, "closing capture preserves redo");
        history.close();
        try (var next = UndoHistory.open(root)) {
            history.close();
            check(!next.canUndo(), "fresh history");
            tx.undo();
            check(root.getName().equals("start") && next.canUndo(), "detached transaction");
        }
        check(tx.redo() && root.getName().equals("two"), "checked redo");
    }

    private static void liveHistory() {
        var root = Workshop.newInstance();
        var station = Station.newInstance();
        var stream = root.vmf().changes();
        var history = UndoHistory.open(root);
        var inverse = new ArrayList<Change>();
        var fresh = new ArrayList<Change>();
        var external = Station.newInstance();
        var derived = external.vmf().changes().addLocalListener(fresh::add);
        var links = station.vmf().changes().addLocalListener(event -> {
            if ("workshop".equals(event.propertyName())) {
                inverse.add(event);
                if (event.isReplay()) external.setName("derived" + inverse.size());
            }
        });
        var batches = new ArrayList<EditBatch>();
        var cursors = new ArrayList<Boolean>();
        var completed = stream.afterEdit(batch -> {
            batches.add(batch);
            cursors.add(history.canUndo());
        });
        root.vmf().edit(() -> {
            root.getStations().add(station);
            station.setName("Inspect");
        });
        check(history.undo() == UndoHistory.Result.APPLIED && station.getWorkshop() == null, "undo");
        check(history.redo() == UndoHistory.Result.APPLIED && station.getWorkshop() == root, "redo");
        check(cursors.equals(List.of(true, false, true)), "move the cursor before edit completion");
        check(batches.get(0).changes().stream().noneMatch(Change::isReplay)
                && batches.subList(1, 3).stream().flatMap(b -> b.changes().stream()).allMatch(Change::isReplay),
                "replay flags in batches");
        check(inverse.size() == 3 && !inverse.get(0).isReplay() && inverse.get(1).isReplay()
                && inverse.get(2).isReplay(), "inverse replay");
        check(fresh.size() == 2 && fresh.stream().noneMatch(Change::isReplay), "listener writes are fresh");
        var failure = new IllegalArgumentException("partial");
        try {
            stream.edit(() -> { station.setName("Applied"); throw failure; });
            throw new AssertionError("missing action failure");
        } catch (IllegalArgumentException ex) {
            check(ex == failure && batches.get(3).failure().orElseThrow() == ex, "failed completion");
        }
        check(history.undo() == UndoHistory.Result.APPLIED && "Inspect".equals(station.getName()), "partial step");
        completed.unsubscribe();
        links.unsubscribe();
        derived.unsubscribe();
        history.close();
    }

    private static void journal() {
        var root = ArchiveNode.newInstance();
        root.setName("Start");
        var baseline = root.clone();
        var binding = new JournalBinding() {
            @Override public String modelId() { return "conformance.edits"; }
            @Override public int modelVersion() { return 1; }
            @Override public String id(VObject object) { return "root"; }
            @Override public String type(VObject object) { return object.vmf().reflect().type().getName(); }
            @Override public VObject create(String type, String id) { throw new AssertionError(); }
        };
        var batches = new ArrayList<EditBatch>();
        var changes = root.vmf().changes();
        var subscription = changes.afterEdit(batches::add);
        var history = UndoHistory.open(root);
        try (var recorder = JournalRecorder.open(root, binding, "base", 0)) {
            root.setName("Prior");
            root.vmf().edit(() -> root.setName("First"));
            root.vmf().edit(() -> root.setName("Last"));
            check(batches.size() == 2 && changes.transactions().isEmpty() && changes.all().isEmpty()
                    && !changes.isModelVersioningEnabled(), "separate completion and journal boundaries");
            check(history.undo() == UndoHistory.Result.APPLIED && history.redo() == UndoHistory.Result.APPLIED,
                    "live history beside a journal");
            history.close();
            var document = recorder.finish();
            check(document.transactions().size() == 1 && document.transactions().get(0).operations().size() == 5,
                    "one frame includes prior history");
            var replayed = JournalReplayer.replay(baseline, binding, "base", document);
            check("Last".equals(replayed.getName()), "journal replay");
        } finally {
            subscription.unsubscribe();
        }
    }

    private static String value(Change event) {
        return (String) event.propertyChange().orElseThrow().newValue();
    }

    private static List<String> values(EditBatch batch) {
        return batch.changes().stream().map(EditConformance::value).collect(Collectors.toList());
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
