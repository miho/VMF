package eu.mihosoft.vmf.portable;

import eu.mihosoft.vmf.jackson.VMFJsonSchemaGenerator;
import eu.mihosoft.vmf.portable.collections.Binding;
import eu.mihosoft.vmf.portable.collections.Inventory;
import eu.mihosoft.vmf.portable.collections.Item;
import eu.mihosoft.vmf.portable.collections.Product;
import eu.mihosoft.vmf.portable.collections.Rate;
import eu.mihosoft.vmf.portable.collections.Stock;
import eu.mihosoft.vmf.portable.collections.Bin;
import eu.mihosoft.vmf.portable.collections.Part;
import eu.mihosoft.vmf.portable.collections.Member;
import eu.mihosoft.vmf.portable.collections.Team;
import eu.mihosoft.vmf.portable.collections.Roster;
import eu.mihosoft.vmf.portable.references.Directory;
import eu.mihosoft.vmf.portable.references.Partner;
import eu.mihosoft.vmf.portable.references.EntityOneB;
import eu.mihosoft.vmf.portable.references.EntityTwoB;
import eu.mihosoft.vmf.portable.references.EntityOneC;
import eu.mihosoft.vmf.portable.references.EntityTwoC;
import eu.mihosoft.vmf.portable.tree.Box;
import eu.mihosoft.vmf.portable.tree.Node;
import eu.mihosoft.vmf.portable.documents.Catalog;
import eu.mihosoft.vmf.portable.documents.Tool;
import eu.mihosoft.vmf.portable.validation.Row;
import eu.mihosoft.vmf.portable.validation.Sheet;
import eu.mihosoft.vmf.portable.validation.Workbook;
import eu.mihosoft.vmf.runtime.core.VMFReferences;
import eu.mihosoft.vmf.runtime.core.ChangeRecorder;
import eu.mihosoft.vmf.runtime.core.ModelValidationException;
import eu.mihosoft.vmf.runtime.core.UndoHistory;
import eu.mihosoft.vmf.runtime.core.VObject;
import eu.mihosoft.vmf.runtime.core.journal.JournalBinding;
import eu.mihosoft.vmf.runtime.core.journal.JournalRecorder;
import eu.mihosoft.vmf.runtime.core.journal.JournalReplayer;
import java.util.ArrayList;
import java.util.List;

final class AtomicEdits {
    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("Atomic edit invariant");
    }

    private static void membership() {
        var root = Roster.newInstance();
        var ports = root.getPorts();
        ports.put("a", 1);
        ports.put("b", null);
        ports.put("c", 3);
        var entry = ports.entrySet().iterator().next();
        var tags = root.getTags();
        tags.add("before");
        var iterator = tags.iterator();
        iterator.next();
        var stages = root.getStages();
        stages.addAll(List.of("a", "b"));
        var first = Member.newInstance();
        var second = Member.newInstance();
        root.getMembers().addAll(List.of(first, second));
        root.getSelected().add(first);
        root.getQueue().add(first);
        var left = Bin.newInstance();
        var right = Bin.newInstance();
        var item = Part.newInstance();
        root.getBins().addAll(List.of(left, right));
        left.getItems().add(item);
        var events = new ArrayList<String>();
        var batches = new ArrayList<Boolean>();
        var view = root.asReadOnly();
        ports.addChangeListener(e -> { require(e.source() == ports); events.add("ports"); });
        view.getPorts().addChangeListener(e -> { require(e.source() == view.getPorts()); events.add("view-ports"); });
        tags.addChangeListener(e -> { require(e.source() == tags); events.add("tags"); });
        view.getTags().addChangeListener(e -> { require(e.source() == view.getTags()); events.add("view-tags"); });
        stages.addChangeListener(e -> events.add("stages"));
        root.vmf().changes().addListener(e -> events.add("root"));
        root.vmf().changes().afterEdit(e -> batches.add(e.failure().isPresent()));
        try (var h = UndoHistory.open(root); var recorder = ChangeRecorder.open(root)) {
            Runnable edit = () -> {
                ports.remove("b");
                ports.put("d", 4);
                tags.add("after");
                stages.add("c");
                root.getSelected().add(second);
                root.getQueue().add(second);
                right.getItems().add(item);
                require(item.getBin() == right && root.getSelected().size() == 2 && events.isEmpty());
            };
            var cancel = new IllegalArgumentException("cancel");
            try {
                root.vmf().atomicEdit(() -> {
                    entry.setValue(17);
                    iterator.remove();
                    edit.run();
                    ports.keySet().remove("c");
                    ports.clear();
                    tags.clear();
                    root.getQueue().clear();
                    throw cancel;
                });
                throw new AssertionError("Expected rollback");
            } catch (IllegalArgumentException ex) { require(ex == cancel); }
            require(ports == root.getPorts() && new ArrayList<>(ports.keySet()).equals(List.of("a", "b", "c")));
            require(ports.get("a") == 1 && ports.get("b") == null && tags.equals(java.util.Set.of("before")));
            require(stages.equals(List.of("a", "b")) && item.getBin() == left && left.getItems().contains(item));
            require(root.getQueue().size() == 1 && root.getQueue().get(0) == first && !root.getSelected().contains(second));
            require(events.isEmpty() && batches.isEmpty() && recorder.changes().isEmpty() && !h.canUndo());
            root.vmf().atomicEdit(edit);
            require(batches.equals(List.of(false)) && events.containsAll(List.of("ports", "tags", "view-ports", "view-tags", "stages", "root")));
            require(h.undo() == UndoHistory.Result.APPLIED && !h.canUndo() && item.getBin() == left);
            require(ports.containsKey("b") && !ports.containsKey("d") && !tags.contains("after") && stages.size() == 2);
            require(root.getQueue().size() == 1 && !root.getSelected().contains(second));
            require(h.redo() == UndoHistory.Result.APPLIED && item.getBin() == right && root.getSelected().contains(second));
        }
    }

    private static Product product(String sku) {
        Product item = Product.newInstance();
        item.setSku(sku);
        return item;
    }

    private static void keyed() {
        var root = Inventory.newInstance();
        var left = Stock.newInstance();
        var right = Stock.newInstance();
        root.getStores().addAll(List.of(left, right));
        var one = product("a");
        var two = product("b");
        left.getItems().addAll(List.of(one, two));
        right.getItems().add(product("c"));

        // Equal content does not make these the same reference key.
        var x = Item.newInstance();
        var y = Item.newInstance();
        var z = Item.newInstance();
        var first = Binding.newInstance();
        var second = Binding.newInstance();
        first.setTarget(x);
        second.setTarget(y);
        left.getBindings().addAll(List.of(first, second));
        var positive = Rate.newInstance();
        var negative = Rate.newInstance();
        negative.setCode(-0.0);
        var nan = Rate.newInstance();
        nan.setCode(Double.NaN);
        root.getRates().addAll(List.of(positive, nan));
        var events = new ArrayList<Object>();
        var batches = new ArrayList<Object>();
        root.vmf().changes().addListener(events::add);
        root.vmf().changes().afterEdit(batches::add);

        Runnable edit = () -> {
            one.setSku("new");
            right.getItems().add(one);
            first.setTarget(z);
            root.getRates().add(negative);
            require(one.getStock() == right && right.findItemsBySku("new").orElseThrow() == one);
            require(left.findBindingsByTarget(x).isEmpty() && left.findBindingsByTarget(z).orElseThrow() == first);
            require(root.findRatesByCode(-0.0).orElseThrow() == negative && root.findRatesByCode(0.0).orElseThrow() == positive);
            require(events.isEmpty() && batches.isEmpty());
        };
        Runnable restored = () -> {
            require(one.getStock() == left && left.getItems().get(0) == one && left.getItems().get(1) == two);
            require(left.findItemsBySku("a").orElseThrow() == one && right.getItems().size() == 1);
            require(left.findBindingsByTarget(x).orElseThrow() == first && left.findBindingsByTarget(y).orElseThrow() == second);
            require(root.findRatesByCode(-0.0).isEmpty() && root.findRatesByCode(Double.NaN).orElseThrow() == nan);
        };
        try (var history = UndoHistory.open(root); var recorder = ChangeRecorder.open(root)) {
            for (Runnable invalid : List.<Runnable>of(
                    () -> one.setSku("c"), () -> one.setSku(null), () -> first.setTarget(y),
                    () -> left.getItems().add(product("b")), () -> right.getItems().add(Product.newInstance()),
                    () -> { two.setSku("c"); right.getItems().add(two); },
                    () -> negative.setCode(0.0), () -> negative.setCode(Double.NaN))) {
                try {
                    root.vmf().atomicEdit(() -> { edit.run(); invalid.run(); });
                    throw new AssertionError("Invalid key accepted");
                } catch (IllegalArgumentException expected) {
                    restored.run();
                    require(events.isEmpty() && batches.isEmpty() && recorder.changes().isEmpty() && !history.canUndo());
                }
            }
            root.vmf().atomicEdit(edit);
            require(batches.size() == 1 && history.undo() == UndoHistory.Result.APPLIED && !history.canUndo());
            restored.run();
            require(history.redo() == UndoHistory.Result.APPLIED && one.getStock() == right && first.getTarget() == z);
        }
        // The last inverse write would conflict. Reject it before moving the item back.
        var saved = ChangeRecorder.capture(root, () -> root.vmf().atomicEdit(() -> {
            one.setSku("free");
            one.setStock(left);
        }));
        require(saved.isUndoable());
        right.getItems().add(product("new"));
        require(!saved.isUndoable());
        events.clear();
        saved.undo();
        require(events.isEmpty() && one.getStock() == left && left.findItemsBySku("free").orElseThrow() == one);
    }

    private static void opposites() {
        var root = Directory.newInstance();
        var a = Partner.newInstance();
        var b = Partner.newInstance();
        var c = Partner.newInstance();
        var d = Partner.newInstance();
        root.getPeople().addAll(List.of(a, b, c, d));
        a.setPartner(b);
        c.setPartner(d);
        var source = EntityOneB.newInstance();
        var other = EntityOneB.newInstance();
        var old = EntityTwoB.newInstance();
        var next = EntityTwoB.newInstance();
        root.getSources().addAll(List.of(source, other));
        root.getTargets().addAll(List.of(old, next));
        source.setRef(old);
        other.setRef(old);
        var alternative = EntityOneB.newInstance();
        root.getSources().add(alternative);
        root.vmf().atomicEdit(() -> {
            try {
                old.getRefs().setAll(0, List.of(alternative, EntityOneB.newInstance()));
                throw new AssertionError("Partial replacement accepted");
            } catch (IllegalArgumentException expected) {
                require(old.getRefs().get(0) == source && old.getRefs().get(1) == other && alternative.getRef() == null);
            }
        });
        var left = EntityOneC.newInstance();
        var right = EntityTwoC.newInstance();
        root.getLeft().add(left);
        root.getRight().add(right);
        var linked = Partner.newInstance();
        var outsider = Partner.newInstance();
        root.getPeople().add(linked);
        linked.setPartner(outsider);
        var seen = new ArrayList<String>();
        root.vmf().changes().addListener(e -> seen.add(e.propertyName()));
        var batches = new ArrayList<Boolean>();
        root.vmf().changes().afterEdit(e -> batches.add(e.failure().isPresent()));
        var cancel = new IllegalArgumentException("cancel");
        try (var h = UndoHistory.open(root)) {
            Runnable edit = () -> {
                a.setPartner(c);
                require(b.getPartner() == null && d.getPartner() == null && c.getPartner() == a);
                // Reuse two just-cleared endpoints within the same history step.
                b.setPartner(d);
                source.setRef(next);
                left.getRefs().add(right);
                require(next.getRefs().get(0) == source && old.getRefs().get(0) == other && right.getRefs().get(0) == left);
                require(seen.isEmpty());
            };
            Runnable restored = () -> {
                require(a.getPartner() == b && b.getPartner() == a && c.getPartner() == d && d.getPartner() == c);
                require(source.getRef() == old && old.getRefs().get(0) == source && next.getRefs().isEmpty());
                require(left.getRefs().isEmpty() && right.getRefs().isEmpty());
            };
            try {
                root.vmf().atomicEdit(() -> { edit.run(); throw cancel; });
            } catch (IllegalArgumentException ex) { require(ex == cancel); }
            restored.run();
            require(seen.isEmpty() && batches.isEmpty() && !h.canUndo());
            try {
                root.vmf().atomicEdit(() -> a.setPartner(Partner.newInstance()));
                throw new AssertionError("Cross-root link accepted");
            } catch (IllegalArgumentException expected) { restored.run(); }
            try {
                root.vmf().atomicEdit(() -> a.setPartner(linked));
                throw new AssertionError("Displaced partner outside the root");
            } catch (IllegalArgumentException expected) { restored.run(); }
            require(linked.getPartner() == outsider && outsider.getPartner() == linked && seen.isEmpty() && batches.isEmpty());
            root.vmf().atomicEdit(edit);
            require(batches.equals(List.of(false)) && !seen.isEmpty());
            require(h.undo() == UndoHistory.Result.APPLIED && !h.canUndo());
            restored.run();
            require(h.redo() == UndoHistory.Result.APPLIED && a.getPartner() == c && b.getPartner() == d && source.getRef() == next
                    && right.getRefs().get(0) == left);
        }
        // Testing the saved step must never take a partner from a newer pair.
        var release = ChangeRecorder.capture(root, () -> root.vmf().atomicEdit(() -> a.setPartner(null)));
        require(release.isUndoable());
        var newcomer = Partner.newInstance();
        newcomer.setPartner(c);
        require(!release.isUndoable() && c.getPartner() == newcomer && a.getPartner() == null);

        var roster = Roster.newInstance();
        var member = Member.newInstance();
        var team = Team.newInstance();
        roster.getTeams().add(team);
        var secondTeam = Team.newInstance();
        roster.getTeams().add(secondTeam);
        roster.getMembers().add(member);
        try (var h = UndoHistory.open(roster)) {
            try {
                roster.vmf().atomicEdit(() -> team.getMembers().add(Member.newInstance()));
                throw new AssertionError("Cross-root set accepted");
            } catch (IllegalArgumentException expected) { require(team.getMembers().isEmpty()); }
            try {
                roster.vmf().atomicEdit(() -> {
                    team.getMembers().add(member);
                    require(member.getTeams().get(0) == team);
                    throw cancel;
                });
            } catch (IllegalArgumentException ex) { require(ex == cancel); }
            require(team.getMembers().isEmpty() && member.getTeams().isEmpty() && !h.canUndo());
            roster.vmf().atomicEdit(() -> member.getTeams().add(team));
            require(team.getMembers().contains(member));
            require(h.undo() == UndoHistory.Result.APPLIED && team.getMembers().isEmpty() && member.getTeams().isEmpty());
            require(h.redo() == UndoHistory.Result.APPLIED && team.getMembers().contains(member));
            roster.vmf().atomicEdit(() -> {
                member.getTeams().remove(0);
                secondTeam.getMembers().add(member);
            });
            require(h.undo() == UndoHistory.Result.APPLIED && member.getTeams().get(0) == team);
            require(h.redo() == UndoHistory.Result.APPLIED && member.getTeams().get(0) == secondTeam);
        }
    }

    private static Roster checkpoint() {
        var root = Roster.newInstance();
        root.getMembers().add(Member.newInstance());
        root.getTeams().add(Team.newInstance());
        return root;
    }

    private static void membershipJournal() {
        var root = checkpoint();
        var binding = new JournalBinding() {
            @Override public String modelId() { return "atomic.roster"; }
            @Override public int modelVersion() { return 1; }
            @Override public String id(VObject object) { return type(object); }
            @Override public String type(VObject object) {
                if (object instanceof Roster) return "roster";
                if (object instanceof Member) return "member";
                if (object instanceof Team) return "team";
                throw new IllegalArgumentException();
            }
            @Override public VObject create(String type, String id) { throw new UnsupportedOperationException(); }
        };
        try (var journal = JournalRecorder.open(root, binding, "base")) {
            Runnable edit = () -> {
                root.getPorts().put("http", null);
                root.getTags().add("ready");
                root.getStages().add("draft");
                root.getTeams().get(0).getMembers().add(root.getMembers().get(0));
            };
            var cancel = new IllegalArgumentException("cancel");
            try { root.vmf().atomicEdit(() -> { edit.run(); throw cancel; }); }
            catch (IllegalArgumentException ex) { require(ex == cancel); }
            require(journal.publishFrame().isEmpty());
            root.vmf().atomicEdit(edit);
            require(journal.publishFrame().isPresent());
            var copy = JournalReplayer.replay(checkpoint(), binding, "base", journal.finish());
            require(copy.getPorts().containsKey("http") && copy.getPorts().get("http") == null);
            require(copy.getTags().contains("ready") && copy.getStages().equals(List.of("draft")));
            require(copy.getMembers().get(0).getTeams().get(0) == copy.getTeams().get(0));
            require(copy.getTeams().get(0).getMembers().contains(copy.getMembers().get(0)));
        }
    }

    private static void sortAndRollback() {
        var root = Node.newInstance();
        var children = root.getChildren();
        var b = Node.newBuilder().withName("b").build();
        var a = Node.newBuilder().withName("a").build();
        var c = Node.newBuilder().withName("c").build();
        children.addAll(List.of(b, a, c));
        var order = java.util.Comparator.comparing(Node::getName);
        var cancel = new IllegalArgumentException("cancel");
        try (var history = UndoHistory.open(root)) {
            try {
                children.sort((x, y) -> {
                    if (x == c || y == c) throw cancel;
                    return order.compare(x, y);
                });
                throw new AssertionError("Comparator failure was lost");
            } catch (IllegalArgumentException ex) { require(ex == cancel); }
            require(children.get(0) == b && children.get(1) == a && !history.canUndo());
            try {
                root.vmf().atomicEdit(() -> {
                    // Another writer may start and finish an edit on an independent graph.
                    java.util.concurrent.CompletableFuture.runAsync(() -> {
                        var other = Node.newInstance();
                        other.setName("before");
                        other.vmf().atomicEdit(() -> other.setName("after"));
                        require("after".equals(other.getName()));
                    }).join();
                    children.sort(order);
                    require(children.get(0) == a && children.get(1) == b);
                    throw cancel;
                });
                throw new AssertionError("Sort did not roll back");
            } catch (IllegalArgumentException ex) { require(ex == cancel); }
            require(children.get(0) == b && children.get(1) == a && !history.canUndo());
            root.vmf().atomicEdit(() -> children.sort(order));
            require(children.get(0) == a && children.get(1) == b);
            require(history.undo() == UndoHistory.Result.APPLIED && children.get(0) == b);
            require(history.redo() == UndoHistory.Result.APPLIED && children.get(0) == a);
            require(a.getParent() == root && b.getParent() == root && c.getParent() == root);
        }
    }

    private static void listMinima() {
        var schema = VMFJsonSchemaGenerator.newInstance().generateSchema(Sheet.class);
        var fields = VMFJsonSchemaGenerator.createObjectMapper().valueToTree(schema).path("properties");
        require(fields.path("columns").path("minItems").asInt() == 1);
        require(fields.path("rows").path("minItems").asInt() == 2);

        var book = Workbook.newInstance();
        var left = Sheet.newInstance();
        var right = Sheet.newInstance();
        book.getSheets().addAll(List.of(left, right));
        var columns = left.getColumns();
        var rows = left.getRows();
        var a = Row.newBuilder().withLabel("A").build();
        var b = Row.newBuilder().withLabel("B").build();
        columns.add("Title");
        rows.addAll(List.of(a, b));
        right.getColumns().add("Title");
        right.getRows().addAll(List.of(Row.newInstance(), Row.newInstance()));
        try (var history = UndoHistory.open(book)) {
            book.vmf().atomicEdit(() -> {
                columns.clear();
                rows.clear();
                columns.add("Name");
                rows.addAll(List.of(b, a));
                book.vmf().content().requireValid();
            });
            require(history.undo() == UndoHistory.Result.APPLIED && !history.canUndo());
            require(columns.equals(List.of("Title")) && rows.size() == 2 && rows.get(0) == a && rows.get(1) == b);

            var events = new ArrayList<String>();
            book.vmf().changes().addListener(c -> events.add(c.propertyName()));
            book.vmf().changes().afterEdit(batch -> events.add("batch"));
            try (var recorder = ChangeRecorder.open(book)) {
                try {
                    book.vmf().atomicEdit(() -> {
                        columns.clear();
                        a.setSheet(right);
                        book.vmf().content().requireValid();
                    });
                    throw new AssertionError("Undersized lists accepted");
                } catch (ModelValidationException ex) {
                    require(ex.getReport().getIssues().size() == 2);
                }
                require(events.isEmpty() && recorder.changes().isEmpty() && !history.canUndo() && history.canRedo());
                require(columns.equals(List.of("Title")) && rows.size() == 2 && rows.get(0) == a && rows.get(1) == b);
                require(a.getSheet() == left && b.getSheet() == left && right.getRows().size() == 2);
            }
            require(history.redo() == UndoHistory.Result.APPLIED && !history.canRedo());
            require(columns.equals(List.of("Name")) && rows.size() == 2 && rows.get(0) == b && rows.get(1) == a);
            require(a.getSheet() == left && b.getSheet() == left);

            // Without requireValid the same list can be left incomplete as a draft.
            book.vmf().atomicEdit(columns::clear);
            require(columns.isEmpty() && !book.vmf().content().validate().isValid());
        }
    }

    static void check() {
        listMinima();
        sortAndRollback();
        membership();
        keyed();
        opposites();
        membershipJournal();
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
