package eu.mihosoft.vmf.portable;

import eu.mihosoft.vmf.portable.tree.Box;
import eu.mihosoft.vmf.portable.tree.Node;
import eu.mihosoft.vmf.portable.documents.Catalog;
import eu.mihosoft.vmf.portable.documents.Tool;
import eu.mihosoft.vmf.runtime.core.VMFReferences;
import eu.mihosoft.vmf.runtime.core.ChangeRecorder;
import eu.mihosoft.vmf.runtime.core.UndoHistory;
import java.util.ArrayList;
import java.util.List;

final class AtomicEdits {
    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("Atomic edit invariant");
    }

    static void check() {
        try {
            eu.mihosoft.vmf.portable.collections.Catalog.newInstance().vmf().atomicEdit(() -> {
                throw new AssertionError("Unsupported root entered the body");
            });
            throw new AssertionError("Unsupported root accepted");
        } catch (UnsupportedOperationException expected) { }

        var root = Node.newInstance();
        var left = Node.newInstance();
        var right = Node.newInstance();
        var child = Node.newBuilder().withName("Draft").build();
        var sibling = Node.newInstance();
        root.getChildren().addAll(List.of(left, right));
        var original = left.getChildren();
        original.addAll(List.of(sibling, child, Node.newInstance()));
        var events = new ArrayList<String>();
        var routes = new ArrayList<String>();
        left.vmf().changes().addListener(c -> { if ("name".equals(c.propertyName())) routes.add("left"); });
        right.vmf().changes().addListener(c -> { if ("name".equals(c.propertyName())) routes.add("right"); });
        var batches = new ArrayList<Boolean>();
        var raw = original.addChangeListener(c -> events.add("list:" + child.getName()));
        child.vmf().changes().addLocalListener(c -> events.add("child:" + child.getName()));
        root.vmf().changes().addListener(c -> events.add("root:" + child.getName()));
        root.vmf().changes().afterEdit(b -> batches.add(b.failure().isPresent()));
        var cancel = new IllegalArgumentException("cancel");
        try (var history = UndoHistory.open(root); var recorder = ChangeRecorder.open(root)) {
            Runnable move = () -> {
                child.setName("Moving");
                child.setParent(right);
                root.vmf().atomicEdit(() -> child.setName("Moved"));
                require(child.getParent() == right && right.getChildren().get(0) == child);
                require(original.size() == 2 && events.isEmpty() && batches.isEmpty());
            };
            try {
                root.vmf().atomicEdit(() -> {
                    move.run();
                    original.subList(0, 1).clear();
                    right.getChildren().clear();
                    throw cancel;
                });
                throw new AssertionError("Missing failure");
            } catch (IllegalArgumentException ex) { require(ex == cancel); }
            require(events.isEmpty() && batches.isEmpty() && recorder.changes().isEmpty() && !history.canUndo());
            require(original == left.getChildren() && original.size() == 3 && original.get(1) == child);
            require(child.getParent() == left && sibling.getParent() == left && right.getChildren().isEmpty());
            require("Draft".equals(child.getName()));
            root.vmf().atomicEdit(move);
            require(batches.equals(List.of(false)) && events.contains("list:Moved"));
            require(events.contains("child:Moved") && events.contains("root:Moved"));
            require(events.stream().allMatch(e -> e.endsWith(":Moved")));
            require(routes.equals(List.of("left", "right")));
            require(history.undo() == UndoHistory.Result.APPLIED && !history.canUndo());
            require(child.getParent() == left && original.get(1) == child && "Draft".equals(child.getName()));
            require(history.redo() == UndoHistory.Result.APPLIED && child.getParent() == right);
            require("Moved".equals(child.getName()) && batches.size() == 3);
            try {
                root.vmf().atomicEdit(() -> { child.setName("Bad"); root.setParent(child); });
                throw new AssertionError("cycle accepted");
            } catch (IllegalArgumentException expected) { require("Moved".equals(child.getName())); }
        } finally { raw.unsubscribe(); }

        var box = Box.newInstance();
        var inner = Box.newInstance();
        var last = Box.newInstance();
        box.setInner(inner);
        inner.setInner(last);
        try (var history = UndoHistory.open(box)) {
            try {
                box.vmf().atomicEdit(() -> { box.setInner(last); throw cancel; });
            } catch (IllegalArgumentException ex) { require(ex == cancel); }
            require(inner.getOuter() == box && box.getInner() == inner && inner.getInner() == last
                    && last.getOuter() == inner && !history.canUndo());
            box.vmf().atomicEdit(() -> box.setInner(last));
            require(box.getInner() == last && last.getOuter() == box && inner.getOuter() == null);
            require(history.undo() == UndoHistory.Result.APPLIED && inner.getInner() == last && box.getInner() == inner);
            box.vmf().edit(() -> box.setInner(last));
            require(history.undo() == UndoHistory.Result.APPLIED && inner.getInner() == last && box.getInner() == inner);
        }

        var catalog = Catalog.newInstance();
        var tool = Tool.newInstance();
        try (var index = VMFReferences.index(catalog)) {
            try {
                catalog.vmf().atomicEdit(() -> {
                    catalog.setFavorite(tool);
                    catalog.getHighlights().add(tool);
                    require(index.findUsages(tool).size() == 2);
                    throw cancel;
                });
            } catch (IllegalArgumentException ex) { require(ex == cancel); }
            require(index.findUsages(tool).isEmpty() && catalog.getFavorite() == null && catalog.getHighlights().isEmpty());
        }
        var tags = catalog.getTags();
        tags.addAll(List.of("a", "b", "c"));
        try (var history = UndoHistory.open(catalog)) {
            try {
                catalog.vmf().atomicEdit(() -> {
                    tags.set(0, "q");
                    tags.listIterator().add("x");
                    tags.remove(2);
                    throw cancel;
                });
            } catch (IllegalArgumentException ex) { require(ex == cancel); }
            require(tags.equals(List.of("a", "b", "c")) && !history.canUndo());
            catalog.vmf().atomicEdit(() -> { tags.add("d"); tags.remove(1); });
            require(history.undo() == UndoHistory.Result.APPLIED && tags.equals(List.of("a", "b", "c")));
        }
    }
}
