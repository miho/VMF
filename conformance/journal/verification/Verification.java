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
                root.vmf().edit(() -> { gauge.setLevelMm(-value); gauge.setLevelMm(value); });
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
