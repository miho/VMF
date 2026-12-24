/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
 * Copyright 2017-2019 Goethe Center for Scientific Computing, University Frankfurt. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * If you use this software for scientific research then please cite the following publication(s):
 *
 * M. Hoffer, C. Poliwoda, & G. Wittum. (2013). Visual reflection library:
 * a framework for declarative GUI programming on the Java platform.
 * Computing and Visualization in Science, 2013, 16(4),
 * 181–192. http://doi.org/10.1007/s00791-014-0230-y
 */
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.mihosoft.vmf.jackson.VMFJacksonModule;
import eu.mihosoft.vmf.runtime.core.ChangeRecorder;
import eu.mihosoft.vmf.runtime.core.UndoHistory;
import eu.mihosoft.vmf.runtime.core.VObject;
import eu.mihosoft.vmf.runtime.core.journal.*;
import probe.plant.Gauge;
import probe.plant.Panel;

public final class Verification {
    private static final JournalBinding AUTO = JournalBinding.forModel("Panel", 1, Panel.class);
    private static boolean collision;
    private static final JournalBinding FULL = new JournalBinding() {
        public String modelId() { return "Panel"; }
        public int modelVersion() { return 1; }
        public String id(VObject object) {
            String id = AUTO.id(object);
            return collision && id.equals("g7") ? "g6" : id;
        }
        public String type(VObject object) { return AUTO.type(object); }
        public VObject create(String type, String id) { return AUTO.create(type, id); }
    };

    private static Panel panel() {
        var root = Panel.newBuilder().withId("panel").build();
        for (int i = 0; i < 8; i++) root.getGauges().add(Gauge.newBuilder().withId("g" + i).build());
        return root;
    }

    public static void main(String[] args) throws Exception {
        var binding = args[0].equals("auto") ? AUTO : FULL;
        observerFailure();
        atomic(binding);
        structural(binding);
        for (String fault : new String[]{"write", "idle", "finish", "id", "detached", "provider", "copy", "new"}) {
            reject(binding, fault);
        }
        var root = panel();
        var gauges = root.getGauges();
        gauges.get(0).vmf().changes().addListener(c -> {
            if (gauges.get(0).getLevelMm() == -1) gauges.get(1).setLevelMm(0.25);
        });
        try (var recorder = JournalRecorder.open(root, binding, "base");
             var history = UndoHistory.open(root)) {
            gauges.get(0).setLevelMm(-1);
            recorder.publishFrame().orElseThrow();
            for (int i = 1; i <= args[1].length(); i++) {
                var gauge = gauges.get(args[1].charAt(i - 1) - '0');
                double value = i + 0.125;
                Runnable edit = () -> { gauge.setLevelMm(-value); gauge.setLevelMm(value); };
                if (i % 2 == 0) root.vmf().atomicEdit(edit);
                else root.vmf().edit(edit);
                recorder.publishFrame().orElseThrow();
                if (recorder.publishFrame().isPresent()) throw new AssertionError("idle");
                if (i % 17 == 0) {
                    history.undo();
                    recorder.publishFrame().orElseThrow();
                    history.redo();
                    recorder.publishFrame().orElseThrow();
                }
                if (i % 31 == 0) {
                    var child = gauges.remove(7);
                    recorder.publishFrame().orElseThrow();
                    gauges.add(child);
                    recorder.publishFrame().orElseThrow();
                }
            }
            var journal = recorder.finish();
            var replay = JournalReplayer.replay(panel(), binding, "base", journal);
            var json = new ObjectMapper().registerModule(VMFJacksonModule.newInstance(
                    VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL).withReferences(true));
            if (!json.valueToTree(root).equals(json.valueToTree(replay))) throw new AssertionError("replay");
            System.out.println(json.writeValueAsString(journal));
        }
    }

    private static void structural(JournalBinding binding) {
        var root = panel();
        var list = root.getGauges();
        var first = list.get(0);
        var inserted = Gauge.newBuilder().withId("added").build();
        root.vmf().changes().maintain("gauges", event -> {
            if (list.get(1) == inserted) inserted.setLevelMm(7);
        });
        try (var history = UndoHistory.open(root); var recorder = JournalRecorder.open(root, binding, "base")) {
            int[] notifications = {0};
            list.addChangeListener(evt -> notifications[0]++);
            var stop = new IllegalStateException("cancel");
            try {
                root.vmf().atomicEdit(() -> {
                    list.remove(0);
                    list.add(1, inserted);
                    if (inserted.getLevelMm() != 7) throw new AssertionError("late maintenance");
                    throw stop;
                });
            } catch (IllegalStateException ex) { if (ex != stop) throw ex; }
            if (list.get(0) != first || inserted.getLevelMm() != 0 || notifications[0] != 0
                    || history.canUndo() || recorder.publishFrame().isPresent()) throw new AssertionError("rollback");
            root.vmf().atomicEdit(() -> {
                list.remove(0);
                list.add(1, inserted);
                if (inserted.getLevelMm() != 7) throw new AssertionError("late maintenance");
                if (notifications[0] != 0) throw new AssertionError("early listener");
            });
            if (notifications[0] != 2 || recorder.publishFrame().orElseThrow().operations().size() != 3)
                throw new AssertionError("missing structure");
            if (history.undo() != UndoHistory.Result.APPLIED || history.canUndo() || list.get(0) != first
                    || inserted.getLevelMm() != 0) throw new AssertionError("structural undo");
            recorder.publishFrame().orElseThrow();
            if (history.redo() != UndoHistory.Result.APPLIED || list.get(1) != inserted)
                throw new AssertionError("structural redo");
            var replay = JournalReplayer.replay(panel(), binding, "base", recorder.finish());
            if (replay.getGauges().get(1).getLevelMm() != 7) throw new AssertionError("structural replay");
        }
    }

    private static void observerFailure() {
        var root = panel();
        var a = root.getGauges().get(0);
        var b = root.getGauges().get(1);
        var changes = root.vmf().changes();
        var error = new IllegalArgumentException("observer");
        int[] seen = new int[1];
        try (var history = UndoHistory.open(root)) {
            var stop = changes.addListener(c -> {
                if (b.getLevelMm() != 2) throw new AssertionError("half-committed");
                if (++seen[0] == 1) throw error;
            });
            try {
                changes.atomicEdit(() -> { a.setLevelMm(1); b.setLevelMm(2); });
                throw new AssertionError("missing observer error");
            } catch (IllegalArgumentException ex) { if (ex != error) throw ex; }
            stop.unsubscribe();
            if (seen[0] != 2 || a.getLevelMm() != 1 || b.getLevelMm() != 2) throw new AssertionError("commit");
            history.undo();
            if (a.getLevelMm() != 0 || b.getLevelMm() != 0) throw new AssertionError("undo after observer failure");
        }
    }

    private static void atomic(JournalBinding binding) {
        var root = panel();
        var list = root.getGauges();
        var a = list.get(0);
        var b = list.get(1);
        var changes = root.vmf().changes();
        try (var history = UndoHistory.open(root)) {
            a.setLevelMm(9);
            history.undo();
            int[] seen = new int[2];
            changes.addListener(c -> seen[0]++);
            changes.afterEdit(batch -> seen[1]++);
            try (var log = ChangeRecorder.open(root);
                 var recorder = JournalRecorder.open(root, binding, "base")) {
                var error = new IllegalArgumentException("cancel");
                try {
                    root.vmf().atomicEdit(() -> {
                        a.setLevelMm(1);
                        changes.atomicEdit(() -> { a.setLevelMm(2); b.setLevelMm(3); });
                        if (seen[0] != 0 || a.getLevelMm() != 2) throw new AssertionError("tentative values");
                        throw error;
                    });
                    throw new AssertionError("missing failure");
                } catch (IllegalArgumentException ex) { if (ex != error) throw ex; }
                for (Runnable invalid : new Runnable[]{history::clear, recorder::publishFrame}) {
                    try {
                        changes.atomicEdit(() -> { a.setLevelMm(5); invalid.run(); });
                        throw new AssertionError("missing guard");
                    } catch (IllegalStateException expected) { }
                }
                if (list.size() != 8 || list.get(0) != a || a.getLevelMm() != 0 || b.getLevelMm() != 0
                        || seen[0] != 0 || seen[1] != 0 || !history.canRedo() || history.canUndo()
                        || !log.changes().isEmpty() || recorder.publishFrame().isPresent())
                    throw new AssertionError("rollback leaked");
                root.vmf().atomicEdit(() -> {
                    a.setLevelMm(4);
                    root.vmf().edit(() -> b.setLevelMm(5));
                    a.setLevelMm(6);
                });
                if (seen[0] != 3 || seen[1] != 1 || history.canRedo() || log.changes().size() != 3
                        || recorder.publishFrame().orElseThrow().operations().size() != 3)
                    throw new AssertionError("committed edit");
                history.undo();
                if (a.getLevelMm() != 0 || b.getLevelMm() != 0 || history.canUndo()) throw new AssertionError("undo");
                history.redo();
                var replay = JournalReplayer.replay(panel(), binding, "base", recorder.finish());
                if (replay.getGauges().get(0).getLevelMm() != 6 || b.getLevelMm() != 5)
                    throw new AssertionError("redo replay");
            }
        }
    }

    private static void reject(JournalBinding binding, String fault) throws Exception {
        var root = panel();
        var gauges = root.getGauges();
        try (var recorder = JournalRecorder.open(root, fault.equals("provider") ? FULL : binding, "base")) {
            gauges.get(0).setLevelMm(1);
            recorder.publishFrame().orElseThrow();
            if (fault.equals("provider")) {
                collision = true;
            } else if (fault.equals("detached")) {
                var child = gauges.remove(7);
                recorder.publishFrame().orElseThrow();
                child.setLevelMm(2);
                gauges.add(child);
            } else {
                // Simulate a missed notification without changing the recorder or its shadow.
                Gauge target = gauges.get(7);
                if (fault.equals("copy")) {
                    var copy = JournalRecorder.class.getDeclaredField("replayRoot");
                    copy.setAccessible(true);
                    target = ((Panel) copy.get(recorder)).getGauges().get(7);
                } else if (fault.equals("new")) {
                    target = Gauge.newBuilder().withId("g8").build();
                    gauges.add(target);
                    recorder.publishFrame().orElseThrow();
                }
                boolean id = fault.equals("id");
                var field = target.getClass().getDeclaredField("__vmf_prop_" + (id ? "id" : "levelMm"));
                field.setAccessible(true);
                field.set(target, id ? "g6" : -0.0);
            }
            if (!fault.equals("idle")) gauges.get(0).setLevelMm(3);
            try {
                if (fault.equals("finish")) recorder.finish();
                else recorder.publishFrame();
                throw new AssertionError("Accepted " + fault);
            } catch (IllegalStateException expected) {
                // Failure must be visible at this boundary, before the next frame.
            }
        } finally {
            collision = false;
        }
    }
}
