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
import eu.mihosoft.vmf.portable.delegation.*;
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

    private static void queries() {
        var panel = Panel.newInstance();
        var reading = Reading.newInstance();
        panel.getReadings().add(reading);
        var calls = new ArrayList<String>();
        panel.vmf().changes().addListener(e -> calls.add(e.propertyName()));
        var query = reading.vmf().reflect().methodByName("doubled").orElseThrow();
        try (var h = UndoHistory.open(panel)) {
            for (int count : new int[]{-3, -1, -2, 3}) {
                try {
                    panel.vmf().atomicEdit(() -> {
                        reading.setCount(count);
                        require(reading.doubled() == 6 && query.invoke().equals(6));
                        throw new IllegalArgumentException("abort");
                    });
                    throw new AssertionError("query did not abort");
                } catch (IllegalStateException expected) { require(count < 0); }
                  catch (IllegalArgumentException expected) { require(count == 3); }
                require(reading.getCount() == 0 && reading.getNotes().isEmpty() && calls.isEmpty() && !h.canUndo());
            }
            panel.vmf().atomicEdit(() -> reading.setCount(3));
            require(reading.doubled() == 6 && calls.equals(List.of("count")));
            require(h.undo() == UndoHistory.Result.APPLIED && reading.doubled() == 0);
            require(h.redo() == UndoHistory.Result.APPLIED && reading.doubled() == 6);
            require(reading.clone().doubled() == 6);
            try {
                reading.vmf().behavior().set(new Reading.Behavior() {
                    public void setCaller(VObject caller) { throw new AssertionError(); }
                    public int doubled() { return -1; }
                });
                throw new AssertionError("replaced a query");
            } catch (UnsupportedOperationException expected) { require(reading.doubled() == 6); }
            var other = Counter.newInstance();
            try {
                panel.vmf().atomicEdit(() -> other.vmf().behavior().set(new AlternativeCounter()));
                throw new AssertionError("replaced a behavior during an edit");
            } catch (IllegalStateException expected) { require(other.vmf().behavior().get() == null); }
        }
        var square = Square.newInstance();
        square.vmf().atomicEdit(() -> {
            square.setName("A");
            require(square.describe().equals("shape A"));
        });
        for (VObject invalid : List.of(Gallery.newInstance(), Tile.newInstance(), Counter.newInstance())) {
            try {
                invalid.vmf().atomicEdit(() -> { throw new AssertionError("unmarked delegate admitted"); });
                throw new AssertionError("unsupported root accepted");
            } catch (UnsupportedOperationException expected) { }
        }
    }

    private static void maintenance() {
        var doc = Reading.newInstance();
        var changes = doc.vmf().changes();
        var events = new ArrayList<String>();
        var calls = new ArrayList<String>();
        var batches = new ArrayList<Boolean>();
        var abort = new IllegalArgumentException("cancel");
        doc.getNotes().addAll(List.of("a", "b", "c", "d"));
        doc.getSpellings().addAll(List.of("A", "B", "C", "D"));
        changes.addListener(e -> {
            require(doc.getNotes().size() == doc.getSpellings().size());
            require(java.util.Objects.equals(doc.getKey(), doc.getName() == null ? null : doc.getName().trim()));
            events.add(e.propertyName());
        });
        changes.afterEdit(e -> batches.add(e.failure().isPresent()));
        changes.maintain("name", e -> {
            doc.setKey(doc.getName().trim());
            if ("bad".equals(doc.getKey())) throw abort;
        });
        var rule = changes.maintain("notes", e -> {
            var removed = e.listChange().orElseThrow().removed();
            calls.add((String) removed.elements().get(0));
            doc.getSpellings().remove(removed.indices()[0]);
        });
        try (var h = UndoHistory.open(doc); var r = ChangeRecorder.open(doc)) {
            doc.setName(" First ");
            require(doc.getKey().equals("First") && events.equals(List.of("name", "key")));
            require(h.undo() == UndoHistory.Result.APPLIED && !h.canUndo() && doc.getKey() == null);
            events.clear(); batches.clear(); r.clear();
            for (boolean fromRule : new boolean[]{true, false}) {
                try {
                    doc.vmf().atomicEdit(() -> {
                        doc.getNotes().remove(1);
                        doc.setName(fromRule ? "bad" : " ok ");
                        if (!fromRule) throw abort;
                    });
                    throw new AssertionError("Missing rollback");
                } catch (IllegalArgumentException ex) { require(ex == abort); }
                require(events.isEmpty() && batches.isEmpty() && r.changes().isEmpty() && !h.canUndo() && h.canRedo());
                require(doc.getName() == null && doc.getKey() == null && doc.getNotes().size() == 4);
                require(doc.getSpellings().equals(List.of("A", "B", "C", "D")));
            }
            calls.clear();
            doc.vmf().atomicEdit(() -> {
                doc.getNotes().remove(1);
                require(doc.getSpellings().get(1).equals("C"));
                doc.vmf().atomicEdit(() -> doc.getNotes().remove(1));
                require(events.isEmpty() && doc.getSpellings().equals(List.of("A", "D")));
            });
            require(events.equals(List.of("notes", "spellings", "notes", "spellings")) && batches.equals(List.of(false)));
            require(h.undo() == UndoHistory.Result.APPLIED && !h.canUndo() && doc.getSpellings().size() == 4);
            require(h.redo() == UndoHistory.Result.APPLIED && doc.getSpellings().equals(List.of("A", "D")));
            require(r.changes().size() == 6);
            var saved = r.changes().get(1);
            saved.undo();
            require(doc.getSpellings().equals(List.of("A", "C", "D")) && doc.getNotes().size() == 3);
            saved.apply(doc);
            require(doc.getSpellings().equals(List.of("A", "D")) && calls.equals(List.of("b", "c")));
            rule.unsubscribe();
        }
        var root = Panel.newInstance();
        var child = Reading.newInstance();
        child.vmf().changes().maintain("name", e -> child.setKey(child.getName().trim()));
        var before = Reading.newInstance();
        root.getReadings().add(before);
        try (var history = UndoHistory.open(root)) {
            root.vmf().atomicEdit(() -> { root.getReadings().add(child); child.setName(" next "); });
            require(child.getKey().equals("next") && history.undo() == UndoHistory.Result.APPLIED);
            require(root.getReadings().equals(List.of(before)) && child.getKey() == null);
            require(history.redo() == UndoHistory.Result.APPLIED && root.getReadings().get(1) == child);
        }
        try {
            doc.vmf().atomicEdit(() -> {
                try { doc.setName("bad"); } catch (IllegalArgumentException ex) { require(ex == abort); }
            });
            throw new AssertionError("Swallowed rule failure committed");
        } catch (IllegalArgumentException ex) { require(ex == abort && doc.getKey() == null); }
        doc.vmf().changes().maintain("key", e -> doc.setName("cycle"));
        try {
            doc.vmf().atomicEdit(() -> doc.setName(" new "));
            throw new AssertionError("Cycle not detected");
        } catch (IllegalStateException expected) { require(doc.getName() == null && doc.getKey() == null); }
    }

    private static void observeNewChild() {
        for (boolean first : new boolean[]{true, false}) {
            var owner = Box.newInstance();
            var old = Box.newInstance();
            var next = Box.newInstance();
            next.setName("before");
            owner.setInner(old);
            Runnable listen = () -> owner.vmf().changes().addLocalListener(e -> {
                if (!e.isReplay() && "inner".equals(e.propertyName()) && owner.getInner() == next)
                    next.setName("during");
            });
            if (first) listen.run();
            try (var h = UndoHistory.open(owner)) {
                if (!first) listen.run();
                owner.vmf().edit(() -> owner.setInner(next));
                require("during".equals(next.getName()));
                require(h.undo() == UndoHistory.Result.APPLIED && owner.getInner() == old);
                require("before".equals(next.getName()) && next.getOuter() == null);
                require(h.redo() == UndoHistory.Result.APPLIED && owner.getInner() == next);
                require("during".equals(next.getName()) && next.getOuter() == owner);
            }
        }
    }

    private static void maintainedSlot(boolean atomic) {
        var owner = Box.newInstance();
        var a = Box.newInstance();
        var b = Box.newInstance();
        var abort = new IllegalArgumentException("cancel");
        var calls = new ArrayList<Box>();
        var events = new ArrayList<String>();
        var changes = owner.vmf().changes();
        changes.addListener(e -> {
            if (!e.isReplay()) {
                require(owner.getInner() == null || "ready".equals(owner.getInner().getName()));
                events.add(e.propertyName());
            }
        });
        try {
            changes.maintain("outer", e -> {});
            throw new AssertionError("Container accepted");
        } catch (IllegalArgumentException expected) { }
        changes.maintain("inner", e -> {
            var p = e.propertyChange().orElseThrow();
            var old = (Box) p.oldValue();
            var next = (Box) p.newValue();
            require(e.object() == owner && e.propertyName().equals("inner") && owner.getInner() == next);
            require(old == null || old.getOuter() == null);
            require(next == null || next.getOuter() == owner);
            calls.add(old);
            calls.add(next);
            owner.setName(next == null ? "empty" : "full");
            if (next != null) next.setName("ready");
            if (next == b && old == null) throw abort;
        });
        try (var h = UndoHistory.open(owner); var r = ChangeRecorder.open(owner)) {
            if (atomic) {
                for (boolean caught : new boolean[]{true, false}) {
                    try {
                        owner.vmf().atomicEdit(() -> {
                            if (caught) {
                                try { owner.setInner(b); } catch (IllegalArgumentException ex) { require(ex == abort); }
                            } else {
                                owner.setInner(a);
                                throw abort;
                            }
                        });
                        throw new AssertionError("Missing rollback");
                    } catch (IllegalArgumentException ex) { require(ex == abort); }
                    require(owner.getInner() == null && owner.getName() == null && a.getOuter() == null && b.getOuter() == null);
                    require(a.getName() == null && b.getName() == null && events.isEmpty() && r.changes().isEmpty() && !h.canUndo());
                    calls.clear();
                }
            }
            b.setName("ready");
            Runnable body = () -> {
                owner.setInner(a);
                require("full".equals(owner.getName()) && a.getName().equals(b.getName()));
                owner.setInner(a);
                owner.setInner(b);
                owner.setInner(null);
                require("empty".equals(owner.getName()) && events.isEmpty() == atomic);
            };
            if (atomic) owner.vmf().atomicEdit(body);
            else owner.vmf().edit(body);
            require(calls.size() == 6 && calls.get(0) == null && calls.get(1) == a && calls.get(2) == a
                    && calls.get(3) == b && calls.get(4) == b && calls.get(5) == null);
            require(!events.isEmpty() && r.changes().size() == 3);
            require(h.undo() == UndoHistory.Result.APPLIED && !h.canUndo() && owner.getName() == null && a.getName() == null);
            require(h.redo() == UndoHistory.Result.APPLIED && "empty".equals(owner.getName()) && "ready".equals(a.getName()));
            require(calls.size() == 6 && a.getOuter() == null && b.getOuter() == null);
            try {
                owner.vmf().edit(() -> owner.setInner(b));
                throw new AssertionError("Missing live rule failure");
            } catch (IllegalArgumentException ex) { require(ex == abort); }
            require(owner.getInner() == b && b.getOuter() == owner && "full".equals(owner.getName()));
            require(h.undo() == UndoHistory.Result.APPLIED && owner.getInner() == null && "empty".equals(owner.getName()));
        }
    }

    private static void slotTransfer() {
        var x = Catalog.newInstance();
        var y = Catalog.newInstance();
        var child = eu.mihosoft.vmf.portable.documents.Section.newInstance();
        x.setMain(child);
        var equal = eu.mihosoft.vmf.portable.documents.Section.newInstance();
        y.setMain(equal);
        require(child.vmf().content().equals(equal));
        var order = new ArrayList<String>();
        x.vmf().changes().maintain("main", e -> {
            require(x.getMain() == null && y.getMain() == child);
            x.setTitle("moved");
            order.add("source");
        });
        y.vmf().changes().maintain("main", e -> {
            require(x.getMain() == null);
            var p = e.propertyChange().orElseThrow();
            require(p.oldValue() == (y.getMain() == null ? child : equal));
            order.add(y.getMain() == null ? "remove" : "destination");
        });
        y.vmf().edit(() -> y.setMain(child));
        y.vmf().atomicEdit(() -> y.getSections().add(child));
        require(y.getMain() == null && y.getSections().get(0) == child && "moved".equals(x.getTitle()));
        require(order.equals(List.of("source", "destination", "remove")));

        // Taking a child from an unmaintained list still makes one reversible item.
        var doc = Catalog.newInstance();
        var section = eu.mihosoft.vmf.portable.documents.Section.newInstance();
        doc.getSections().add(section);
        doc.vmf().changes().maintain("main", e -> {
            require(doc.getSections().isEmpty());
            section.setName("front");
        });
        try (var h = UndoHistory.open(doc); var r = ChangeRecorder.open(doc)) {
            doc.vmf().atomicEdit(() -> doc.setMain(section));
            require(r.changes().size() == 1 && section.getName().equals("front"));
            require(h.undo() == UndoHistory.Result.APPLIED && doc.getMain() == null);
            require(doc.getSections().get(0) == section && section.getName() == null);
            require(h.redo() == UndoHistory.Result.APPLIED && doc.getMain() == section);
        }
    }

    private static void maintainedChildren() {
        var root = Panel.newInstance();
        var child = Reading.newInstance();
        var abort = new IllegalArgumentException("cancel");
        child.vmf().changes().maintain("name", e -> child.setKey(child.getName().trim()));
        root.vmf().changes().maintain("readings", e -> {
            if (root.getReadings().isEmpty()) root.getMetadata().remove(0);
            else {
                var spelling = Reading.newInstance();
                spelling.setName("literal");
                root.getMetadata().add(spelling);
            }
        });
        try (var h = UndoHistory.open(root)) {
            var listener = root.vmf().changes().addListener(e -> { throw abort; });
            try {
                root.vmf().atomicEdit(() -> { root.getReadings().add(child); child.setName(" next "); });
                throw new AssertionError("Missing listener failure");
            } catch (IllegalArgumentException ex) { require(ex == abort); }
            listener.unsubscribe();
            var original = root.getMetadata().get(0);
            require(child.getKey().equals("next") && original.getName().equals("literal"));
            try {
                root.vmf().atomicEdit(() -> { root.getReadings().remove(0); throw abort; });
                throw new AssertionError("Missing rollback");
            } catch (IllegalArgumentException ex) { require(ex == abort); }
            require(root.getReadings().get(0) == child && root.getMetadata().get(0) == original);
            require(h.undo() == UndoHistory.Result.APPLIED && !h.canUndo() && child.getKey() == null);
            require(root.getReadings().isEmpty() && root.getMetadata().isEmpty());
            require(h.redo() == UndoHistory.Result.APPLIED && root.getMetadata().get(0) == original);
            require(child.getKey().equals("next") && original.getName().equals("literal"));
        }
    }

    private static void outsideOwner() {
        var root = Panel.newInstance();
        var other = Panel.newInstance();
        var foreign = Reading.newInstance();
        other.getReadings().add(foreign);
        root.vmf().changes().maintain("readings", e -> root.getMetadata().add(foreign));
        try {
            root.vmf().atomicEdit(() -> root.getReadings().add(Reading.newInstance()));
            throw new AssertionError("Rule changed a different owner");
        } catch (IllegalStateException expected) {
            require(root.getReadings().isEmpty() && root.getMetadata().isEmpty() && other.getReadings().get(0) == foreign);
        }
    }

    static void check() {
        queries();
        maintenance();
        observeNewChild();
        maintainedSlot(false);
        maintainedSlot(true);
        slotTransfer();
        maintainedChildren();
        outsideOwner();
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
