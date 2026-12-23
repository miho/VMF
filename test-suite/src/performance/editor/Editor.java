/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
 * Copyright 2017-2019 Goethe Center for Scientific Computing, University Frankfurt. All rights reserved.
 * Copyright 2017 Samuel Michaelis. All rights reserved.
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
 * Computing and Visualization in Science, 2013, 16(4).
 * http://doi.org/10.1007/s00791-014-0230-y
 */
import eu.mihosoft.vmf.runtime.core.UndoHistory;
import eu.mihosoft.vmf.runtime.core.journal.JournalBinding;
import eu.mihosoft.vmf.runtime.core.journal.JournalRecorder;
import probe.plant.Panel;
import probe.plant.Gauge;

public final class Editor {
    public static void main(String[] args) {
        for (String spec : args) {
            var fields = spec.split(":");
            var size = Integer.parseInt(fields[1]);
            var count = Integer.parseInt(fields[2]);
            run(fields[0], size, Math.max(2, count / 4));
            System.out.println(run(fields[0], size, count));
        }
    }

    private static long run(String operation, int size, int count) {
        Panel root = Panel.newBuilder().withId("panel").build();
        for (int i = 0; i < size; i++) root.getGauges().add(Gauge.newBuilder().withId("g" + i).build());
        Gauge x = root.getGauges().get(0), y = root.getGauges().get(size - 1);
        boolean single = operation.equals("write"), cycle = operation.equals("undo-redo");
        Runnable move = () -> root.vmf().edit(() -> {
            x.setLevelMm(x.getLevelMm() + 1);
            y.setLevelMm(y.getLevelMm() + 1);
        });
        try (var history = UndoHistory.open(root, 100);
             var journal = operation.equals("edit-journal") ? JournalRecorder.open(root,
                     JournalBinding.forModel("Panel", 1, Panel.class), "start") : null) {
            if (cycle) move.run();
            long start = System.nanoTime();
            for (int i = 0; i < count; i++) {
                if (cycle) {
                    if (history.undo() != UndoHistory.Result.APPLIED || history.redo() != UndoHistory.Result.APPLIED)
                        throw new AssertionError("History refused a move");
                } else if (single) {
                    x.setLevelMm(x.getLevelMm() + 1);
                } else {
                    move.run();
                    if (journal != null) journal.publishFrame();
                }
            }
            long elapsed = System.nanoTime() - start;
            if (journal != null && journal.finish().transactions().size() != count) throw new AssertionError();
            int expected = cycle ? 1 : count;
            if (x.getLevelMm() != expected || y.getLevelMm() != (single ? 0 : expected)
                    || history.undo() != UndoHistory.Result.APPLIED || x.getLevelMm() != expected - 1
                    || y.getLevelMm() != (single ? 0 : expected - 1)) throw new AssertionError();
            return elapsed;
        }
    }
}
