/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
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
package eu.mihosoft.vmf.protobuf.checks;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.protobuf.DynamicMessage;
import eu.mihosoft.vmf.jackson.VMFJacksonModule;
import eu.mihosoft.vmf.portable.documents.*;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

import static eu.mihosoft.vmf.protobuf.checks.InteropChecks.check;

/** Opt-in same-process comparison. Correctness is checked independently of timing. */
public final class SnapshotBenchmark {
    private static volatile Object sink;
    private static final com.sun.management.ThreadMXBean ALLOCATIONS = allocationCounter();

    private static com.sun.management.ThreadMXBean allocationCounter() {
        var bean = ManagementFactory.getThreadMXBean();
        if (!(bean instanceof com.sun.management.ThreadMXBean)) return null;
        var counter = (com.sun.management.ThreadMXBean) bean;
        if (!counter.isThreadAllocatedMemorySupported()) return null;
        if (!counter.isThreadAllocatedMemoryEnabled()) counter.setThreadAllocatedMemoryEnabled(true);
        return counter;
    }

    private static long allocated() {
        return ALLOCATIONS == null ? 0 : ALLOCATIONS.getThreadAllocatedBytes(Thread.currentThread().getId());
    }

    private interface Operation {
        Object run() throws Exception;
    }

    private static void measure(String name, Operation operation, int count) throws Exception {
        for (int i = 0; i < count * 3; i++) sink = operation.run();
        var times = new long[7];
        var bytes = new long[times.length];
        for (int sample = 0; sample < times.length; sample++) {
            long before = allocated();
            long start = System.nanoTime();
            for (int i = 0; i < count; i++) sink = operation.run();
            times[sample] = (System.nanoTime() - start) / count;
            bytes[sample] = (allocated() - before) / count;
        }
        Arrays.sort(times);
        Arrays.sort(bytes);
        System.out.printf(Locale.ROOT, "%-24s %9.3f ms/op  %s allocated bytes/op%n",
                name, times[times.length / 2] / 1e6,
                ALLOCATIONS == null ? "n/a" : Long.toString(bytes[bytes.length / 2]));
    }

    private static Catalog graph(int size) {
        var root = Catalog.newBuilder().withTitle("Workshop").withCount(size).withTags("µm", "tools").build();
        var main = Section.newBuilder().withName("Instruments").build();
        root.setMain(main);
        for (int i = 0; i < size; i++) {
            Item item = i % 2 == 0 ? Tool.newBuilder().withName("Gauge " + i).withSize(i).build()
                    : Part.newBuilder().withName("Insert " + i).withCode("P-" + i).build();
            main.getItems().add(item);
            root.getSerials().add(9007199254740993L + i);
            if (i % 8 == 0) root.getHighlights().add(item);
        }
        root.setFavorite(main.getItems().get(0));
        root.getHighlights().add(root.getFavorite());
        return root;
    }

    private static void verify(Catalog copy, Catalog original) {
        var items = copy.getMain().getItems();
        check(copy != original && items.size() == original.getCount(), "containment");
        check(copy.getSerials().equals(original.getSerials()), "64-bit serials");
        check(copy.getFavorite() == items.get(0), "favorite identity");
        check(copy.getHighlights().size() == original.getHighlights().size(), "reference count");
        for (int i = 0; i < items.size(); i++) {
            if (i % 2 == 0) check(((Tool) items.get(i)).getSize() == i, "tool");
            else check(((Part) items.get(i)).getCode().equals("P-" + i), "part");
            if (i % 8 == 0) check(copy.getHighlights().get(i / 8) == items.get(i), "shared target");
        }
        check(copy.getHighlights().get(copy.getHighlights().size() - 1) == copy.getFavorite(), "repeat");
    }

    public static void main(String[] args) throws Exception {
        var codec = InteropChecks.codec(Catalog.type());
        var mapper = new ObjectMapper().registerModule(VMFJacksonModule.newInstance(VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL)
                .withModelWireTypeAliases(Catalog.class).withReferences(true));
        var schema = DifferentialChecks.catalogDescriptor(Path.of(args[0]));
        System.out.println("JDK " + Runtime.version() + ", medians of 7 batches. DynamicMessage handles wire data only.");
        for (int size : new int[]{128, 4096}) {
            int iterations = size == 128 ? 32 : 3;
            var model = graph(size);
            byte[] binary = codec.write(Catalog.class, model);
            byte[] json = mapper.writeValueAsBytes(model);
            var message = DynamicMessage.parseFrom(schema, binary);
            verify(codec.read(Catalog.class, binary), model);
            verify(mapper.readValue(json, Catalog.class), model);
            verify(codec.read(Catalog.class, message.toByteArray()), model);
            System.out.printf("%d items, %d operations/batch, Protobuf %d bytes, JSON %d bytes%n",
                    size, iterations, binary.length, json.length);
            measure("VMF Protobuf encode", () -> codec.write(Catalog.class, model), iterations);
            measure("VMF Protobuf decode", () -> codec.read(Catalog.class, binary), iterations);
            measure("VMF Jackson encode", () -> mapper.writeValueAsBytes(model), iterations);
            measure("VMF Jackson decode", () -> mapper.readValue(json, Catalog.class), iterations);
            measure("DynamicMessage encode", message::toByteArray, iterations);
            measure("DynamicMessage decode", () -> DynamicMessage.parseFrom(schema, binary), iterations);
        }
    }
}
