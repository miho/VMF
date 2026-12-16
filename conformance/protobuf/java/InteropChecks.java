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

import eu.mihosoft.vmf.portable.documents.*;
import eu.mihosoft.vmf.portable.generics.Code;
import eu.mihosoft.vmf.portable.generics.CodeSlot;
import eu.mihosoft.vmf.protobuf.VMFProtobuf;
import eu.mihosoft.vmf.runtime.core.ModelRegistry;
import eu.mihosoft.vmf.runtime.core.Type;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public final class InteropChecks {
    static VMFProtobuf codec(Type root) {
        return new VMFProtobuf(new ModelRegistry(List.of(root.reflect().allTypes())));
    }

    static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }

    static Catalog catalog() {
        var tool = Tool.newBuilder().withName("Caliper").withSize(17).build();
        var section = Section.newBuilder().withName("Bench").withItems(tool).build();
        return Catalog.newBuilder().withTitle("Workshop").withMain(section)
                .withActive(false).withCount(0).withOptional(0).withRatio(-0.0)
                .withSerial(9007199254740993L).withSerials(Long.MIN_VALUE, -1L, 0L, Long.MAX_VALUE)
                .withTags("µm", "").withFavorite(tool).withHighlights(tool, tool).build();
    }

    static void verify(Catalog catalog, boolean edited) {
        check(catalog.getTitle().equals(edited ? "Workshop / C++" : "Workshop"), "title");
        check(catalog.isActive() == edited && catalog.getCount() == 0, "presence");
        check(edited ? catalog.getOptional() == null : Objects.equals(catalog.getOptional(), 0), "optional");
        check(catalog.getSerial() == 9007199254740993L, "64-bit serial");
        check(catalog.getSerials().equals(List.of(Long.MIN_VALUE, -1L, 0L, Long.MAX_VALUE)), "packed int64");
        check(catalog.getTags().equals(List.of("µm", "")), "UTF-8");
        check(Double.compare(catalog.getRatio(), -0.0) == 0, "signed zero");
        var items = catalog.getMain().getItems();
        var tool = (Tool) items.get(0);
        check(tool.getSize() == (edited ? 23 : 17), "subtype field");
        check(catalog.getHighlights().size() == 2 && catalog.getHighlights().get(0) == tool
                && catalog.getHighlights().get(1) == tool, "shared tool");
        if (edited) check(items.size() == 2 && ((Part) items.get(1)).getCode().equals("CPP-1"), "new part");
        check(catalog.getFavorite() == items.get(edited ? 1 : 0), "favorite identity");
    }

    // Independent of the fixture updater. An upgraded writer and reader must not drift together.
    private static byte[] baseline(Path fixtures, String name, byte[] written) throws Exception {
        String hex = Files.readString(fixtures.resolve("v1").resolve(name + ".hex")).strip();
        check(hex.matches("(?:[0-9a-f]{2})+"), "invalid v1 hex");
        byte[] expected = new byte[hex.length() / 2];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        check(Arrays.equals(written, expected), "v1 wire change for " + name);
        return expected;
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[1]);
        var codec = codec(Catalog.type());
        if (args[0].endsWith("net")) {
            boolean cpp = args[0].equals("cpp-net");
            var reply = codec.read(Catalog.class, Files.readAllBytes(dir.resolve(args[0] + "-reply.pb")));
            check("Workshop / .NET".equals(reply.getTitle()) && reply.getCount() == 123, "C# edits");
            reply.setTitle(cpp ? "Workshop / C++" : "Workshop");
            reply.setCount(0);
            verify(reply, cpp);
            System.out.println("Java verified the .NET reply including variant and reference identity.");
            return;
        }
        if (args[0].equals("reply")) {
            verify(codec.read(Catalog.class, Files.readAllBytes(dir.resolve("cpp-reply.pb"))), true);
            var codes = codec(CodeSlot.type()).read(CodeSlot.class, Files.readAllBytes(dir.resolve("cpp-codes.pb")));
            check(codes.getValue() == codes.getHistory().get(0) && codes.getValue() == codes.getHistory().get(2)
                    && "ruby".equals(codes.getValue().getName()) && "red".equals(codes.getHistory().get(1).getName()),
                    "immutable forward alias and separate equal value");
            System.out.println("Java verified C++ edits, variant and shared reference identity.");
            return;
        }
        var original = catalog();
        var fixtures = Path.of(args[2]);
        byte[] bytes = baseline(fixtures, "catalog", codec.write(original));
        byte[] variant = baseline(fixtures, "item", codec.write(Item.class, original.getFavorite()));
        var tool = (Tool) codec.read(Item.class, variant);
        check(tool.getSize() == 17 && "Caliper".equals(tool.getName()), "v1 declared root");
        verify(codec.read(Catalog.class, bytes), false);
        Files.write(dir.resolve("catalog.pb"), bytes);
        var a = Code.newBuilder().withName("red").build();
        var b = Code.newBuilder().withName("red").build();
        var slot = CodeSlot.newBuilder().withHistory(a, b, a).withValue(a).build();
        Files.write(dir.resolve("codes.pb"), codec(CodeSlot.type()).write(slot));
        DifferentialChecks.run(dir, Path.of(args[2]));
        ModelChecks.run();
        System.out.println("Java wrote and read the " + bytes.length + "-byte catalog.");
    }
}
