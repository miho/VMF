package eu.mihosoft.vmf.conformance;

import eu.mihosoft.vmf.conformance.opposites.Endpoint;
import eu.mihosoft.vmf.conformance.opposites.ReciprocalGraph;
import eu.mihosoft.vmf.conformance.values.ArchiveNode;
import eu.mihosoft.vmf.example.workshops.ReadOnlyWorkshop;
import eu.mihosoft.vmf.example.workshops.Station;
import eu.mihosoft.vmf.example.workshops.Workshop;
import eu.mihosoft.vmf.example.workshops.WorkshopSite;
import eu.mihosoft.vmf.runtime.core.ModelValidator;
import eu.mihosoft.vmf.runtime.core.VMFReferences;
import eu.mihosoft.vmf.runtime.core.VObject;
import eu.mihosoft.vmf.runtime.core.ValidationIssue;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

final class ReferenceUsageConformance {
    public static void main(String[] args) {
        equalTargetsAndFailure();
        lookupDuringAttach();
        occurrencesAndMoves();
        editsAndHistory();
        reciprocal();
        beforeDelete();
        subscriptionLifetime();
        System.out.println("Java verified scoped incoming references and index updates.");
    }

    private static void lookupDuringAttach() {
        var root = ArchiveNode.newInstance();
        var child = ArchiveNode.newInstance();
        var target = ArchiveNode.newInstance();
        try (var index = VMFReferences.index(root)) {
            var created = new VMFReferences.Index[1];
            var listener = root.vmf().changes().addRecursiveListener(change -> {
                index.findUsages(target);
                created[0] = VMFReferences.index(root);
                child.setAnchor(target);
            });
            root.getChildren().add(child);
            listener.unsubscribe();
            check(compare(root, index, target).size() == 1, "Lookup during attach must not leave the index stale");
            try (var nested = created[0]) {
                check(compare(root, nested, target).size() == 1, "Index created during attach");
            }
        }
    }

    private static void equalTargetsAndFailure() {
        var root = ArchiveNode.newInstance();
        var target = ArchiveNode.newInstance();
        var twin = ArchiveNode.newInstance();
        check(target.vmf().content().equals(twin), "Equal content");
        root.setAnchor(target);
        var error = new IllegalArgumentException("Observer rejected notification");
        var observer = root.vmf().changes().addPropertyListener("anchor", change -> { throw error; });
        try (var index = VMFReferences.index(root)) {
            check(compare(root, index, twin).isEmpty(), "Equal target is distinct");
            try {
                root.vmf().edit(() -> root.setAnchor(twin));
                throw new AssertionError("Expected observer failure");
            } catch (IllegalArgumentException failure) {
                check(failure == error, "Propagate original failure");
            }
            check(compare(root, index, target).isEmpty() && compare(root, index, twin).size() == 1,
                    "Applied writes survive observer failure");
        } finally {
            observer.unsubscribe();
        }
    }

    private static void subscriptionLifetime() {
        var liveRoot = ArchiveNode.newInstance();
        var releasedIndex = releasedIndex(liveRoot);
        var closed = closedIndex();
        // Explicit collections can be disabled. Only check collection after a control was reclaimed.
        var control = new WeakReference<>(new Object());
        System.gc();
        System.gc();
        if (control.get() == null) {
            check(releasedIndex.get() == null, "Root must release the subscription");
            check(closed.getValue().get() == null, "Closed index must release the graph");
        }
        Reference.reachabilityFence(liveRoot);
        Reference.reachabilityFence(closed);
    }

    private static WeakReference<VMFReferences.Index> releasedIndex(ArchiveNode root) {
        try (var index = VMFReferences.index(root)) {
            return new WeakReference<>(index);
        }
    }

    private static java.util.Map.Entry<VMFReferences.Index, WeakReference<ArchiveNode>> closedIndex() {
        var root = ArchiveNode.newInstance();
        root.setAnchor(ArchiveNode.newInstance());
        try (var index = VMFReferences.index(root.asReadOnly())) {
            return java.util.Map.entry(index, new WeakReference<>(root));
        }
    }

    private static void occurrencesAndMoves() {
        var root = ArchiveNode.newInstance();
        var owner = ArchiveNode.newInstance();
        var target = ArchiveNode.newInstance();
        var twin = ArchiveNode.newInstance();
        root.getChildren().add(owner);
        root.setInset(target);
        owner.setAnchor(target);
        owner.getTrail().addAll(Arrays.asList(target, null, twin, target));
        owner.getFeatured().addAll(List.of(twin, target));
        owner.getPeers().add(target);
        target.setAnchor(owner);
        twin.setAnchor(target); // External owner, reachable by reference only.
        var view = root.asReadOnly();
        try (var index = VMFReferences.index(root); var readOnly = VMFReferences.index(view)) {
            var uses = compare(root, index, target);
            check(uses.stream().allMatch(use -> use.getOwner() == owner), "Only referring owners");
            check(uses.stream().map(use -> use.getProperty().getName() + use.getPosition().orElse(-1))
                    .collect(Collectors.toList()).equals(List.of("anchor-1", "featured1", "peers-1", "trail0", "trail3")),
                    "Occurrences in property order, including null slots");
            check(compare(root, index, twin).size() == 2, "Identity and external targets");
            check(compare(root, index, owner).size() == 1, "Reference cycle");
            check(compare(root, index, root).isEmpty(), "Skip inverse containers");
            var projected = compare(view, readOnly, target);
            check(projected.get(0).getOwner() == owner.asReadOnly()
                    && projected.get(0).getProperty().get() == target.asReadOnly(), "Projected owner and value");
            check(index.findUsages(target.asReadOnly()).size() == 5, "Alias target");
            owner.getFeatured().move(1, 0);
            compare(root, index, target);
            compare(view, readOnly, target);
            owner.getTrail().remove(0);
            compare(root, index, target);
            compare(view, readOnly, target);
            owner.getPeers().remove(target);
            check(compare(root, index, target).size() == 3 && compare(view, readOnly, target).size() == 3,
                    "Both views follow descendant changes");
            check(uses.size() == 5 && uses.get(4).getPosition().getAsInt() == 3, "Stable previous result");
            target.setInsetOf(null);
            check(compare(root, index, target).size() == 3, "Detached target still used");
            owner.setParent(null);
            check(compare(root, index, target).isEmpty(), "Detached owner");
            owner.setAnchor(null);
            target.setInset(owner);
            root.setInset(owner);
            check(compare(root, index, target).size() == 2, "Reattached subtree");
            target.setParent(root);
            compare(root, index, owner);
            root.getChildren().add(owner);
            target.setAnchor(target);
            compare(root, index, target);
            root.getChildren().move(1, 0);
            check(compare(root, index, target).get(0).getOwner() == owner, "Move reorders owners");
            owner.setParent(target);
            compare(root, index, target);
            compare(view, readOnly, target);
            target.setParent(null);
            check(compare(root, index, target).isEmpty(), "Subtree detached");
            target.setParent(root);
            check(compare(root, index, target).size() == 3, "Subtree inserted");
        }
    }

    private static void editsAndHistory() {
        var root = ArchiveNode.newInstance();
        var child = ArchiveNode.newInstance();
        var target = ArchiveNode.newInstance();
        root.getChildren().add(child);
        var changes = root.vmf().changes();
        var index = VMFReferences.index(root);
        int[] completed = {0};
        var end = changes.afterEdit(batch -> {
            check(compare(root, index, target).size() == 2, "Current at completion");
            completed[0]++;
        });
        var nested = child.vmf().changes().addPropertyListener("anchor", change -> root.setAnchor(target));
        root.vmf().edit(() -> root.vmf().edit(() -> child.setAnchor(target)));
        end.unsubscribe();
        nested.unsubscribe();
        check(completed[0] == 1, "One completion");
        changes.start();
        root.setAnchor(null);
        changes.stop();
        check(compare(root, index, target).size() == 1, "Removed reference");
        var change = changes.all().get(0);
        change.undo();
        check(compare(root, index, target).size() == 2, "Undo preserves owner order");
        change.apply(root);
        check(compare(root, index, target).size() == 1, "Redo");
        index.close();
        index.close();
        root.setAnchor(target);
        try {
            index.findUsages(target);
            throw new AssertionError("Closed index accepted a lookup");
        } catch (IllegalStateException expected) { }
    }

    private static void reciprocal() {
        var graph = ReciprocalGraph.newInstance();
        var a = Endpoint.newInstance();
        var b = Endpoint.newInstance();
        graph.getNodes().addAll(List.of(a, b));
        try (var index = VMFReferences.index(graph)) {
            a.setSupervisor(b);
            check(compare(graph, index, a).get(0).getProperty().getName().equals("reports"), "Opposite list");
            check(compare(graph, index, b).get(0).getProperty().getName().equals("supervisor"), "Opposite scalar");
            b.getReports().clear();
            check(compare(graph, index, a).isEmpty() && compare(graph, index, b).isEmpty(), "Both ends cleared");
        }
    }

    private static void beforeDelete() {
        var site = WorkshopSite.newInstance();
        var left = Workshop.newInstance();
        var right = Workshop.newInstance();
        site.getWorkshops().addAll(List.of(left, right));
        left.getStations().add(Station.newBuilder().withName("A").build());
        right.getStations().add(Station.newBuilder().withName("B").build());
        var station = Station.newBuilder().withName("Shared").build();
        station.setWorkshop(right);
        left.getFavorites().add(station);
        var uses = VMFReferences.findUsages(site, station);
        check(uses.size() == 1 && uses.get(0).getOwner() == left, "Pre-delete report");
        var favorites = Workshop.Properties.favorites;
        check(favorites.matches(uses.get(0)) && ReadOnlyWorkshop.Properties.favorites.matches(uses.get(0))
                && !Workshop.Properties.stations.matches(uses.get(0)), "Typed scan result");
        try (var index = VMFReferences.index(site.asReadOnly())) {
            var use = index.findUsages(station).get(0);
            check(favorites.matches(use) && ReadOnlyWorkshop.Properties.favorites.matches(use)
                    && !Workshop.Properties.stations.matches(use) && use.getOwner() == left.asReadOnly(),
                    "Typed index result preserves the view");
        }
        var validator = ModelValidator.builder().withRule(Workshop.class, (shop, context) -> {
            for (var favorite : favorites.get(shop)) {
                var parent = favorite.getWorkshop();
                if (parent == null || site.getWorkshops().stream().noneMatch(w -> w == parent)) {
                    context.report(ValidationIssue.Severity.ERROR, "external.favorite", favorites.name(),
                            "Favorite station is outside this site");
                }
            }
        }).build();
        station.setWorkshop(left);
        check(validator.validate(site).isValid(), "Reparenting preserves an internal reference");
        station.setWorkshop(null);
        check(site.vmf().content().validate().isValid(), "Default validation unchanged");
        check(validator.validate(site).getIssues().get(0).getPath().equals("/workshops/0/favorites"),
                "Optional document rule reports the referring property");
        check(left.getFavorites().contains(station), "No automatic cleanup");
    }

    private static List<VMFReferences.Usage> compare(VObject root, VMFReferences.Index index, VObject target) {
        var scan = VMFReferences.findUsages(root, target);
        var result = index.findUsages(target);
        check(scan.size() == result.size(), "Scan and index count");
        for (int i = 0; i < scan.size(); i++) {
            var a = scan.get(i);
            var b = result.get(i);
            check(a.getOwner() == b.getOwner() && a.getProperty().getName().equals(b.getProperty().getName())
                    && a.getPosition().equals(b.getPosition()), "Scan and index occurrence " + i);
        }
        return result;
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
