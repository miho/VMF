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

import com.google.protobuf.DescriptorProtos.FileDescriptorSet;
import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.Descriptors.FileDescriptor;
import com.google.protobuf.DynamicMessage;
import eu.mihosoft.vmf.portable.documents.Catalog;
import eu.mihosoft.vmf.portable.documents.Item;
import eu.mihosoft.vmf.portable.scalars.Scalars;
import eu.mihosoft.vmf.portable.tree.Box;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static eu.mihosoft.vmf.protobuf.checks.InteropChecks.*;

/** Google Protobuf is only on this check's classpath. */
final class DifferentialChecks {
    private static Descriptor catalogDescriptor(Path dir) throws Exception {
        var set = FileDescriptorSet.parseFrom(Files.readAllBytes(dir.resolve("portable.pb")));
        for (var file : set.getFileList()) {
            if (file.getPackage().equals(Catalog.class.getPackageName()))
                return FileDescriptor.buildFrom(file, new FileDescriptor[0]).findMessageTypeByName("Catalog");
        }
        throw new AssertionError("Missing portable Catalog descriptor");
    }

    static void run(Path dir) throws Exception {
        var codec = codec(Catalog.type());
        var descriptor = catalogDescriptor(dir);
        var random = new Random(136);
        for (int i = 0; i < 256; i++) {
            var c = catalog();
            c.setActive(random.nextBoolean());
            c.setCount(random.nextInt());
            c.setRatio(Double.longBitsToDouble(random.nextLong()));
            c.setSerial(random.nextLong());
            c.setTitle("λ🚲 " + i);
            c.setOptional(i % 3 == 0 ? null : random.nextInt());
            c.getSerials().add(random.nextLong());
            byte[] written = codec.write(c);
            var decoded = DynamicMessage.parseFrom(descriptor, written);
            check(decoded.hasField(descriptor.findFieldByName("optional")) == (c.getOptional() != null), "presence");
            check(decoded.getField(descriptor.findFieldByName("count")).equals(c.getCount()), "int32");
            check(decoded.getField(descriptor.findFieldByName("serial")).equals(c.getSerial()), "int64");
            check(decoded.getField(descriptor.findFieldByName("ratio")).equals(c.getRatio()), "double");
            check(decoded.getField(descriptor.findFieldByName("serials")).equals(c.getSerials()), "packed");
            check(decoded.getField(descriptor.findFieldByName("title")).equals(c.getTitle()), "UTF-8");
            check(Arrays.equals(written, decoded.toByteArray()), "canonical bytes");
            int replacement = random.nextInt();
            var changed = decoded.toBuilder().setField(descriptor.findFieldByName("count"), replacement)
                    .clearField(descriptor.findFieldByName("optional")).build();
            Catalog result = codec.read(Catalog.class, changed.toByteArray());
            check(result.getCount() == replacement && result.getOptional() == null, "oracle edit");
            check(result.getFavorite() == result.getMain().getItems().get(0), "reference after oracle edit");
            check(Arrays.equals(codec.write(result), changed.toByteArray()), "re-encode oracle bytes");
        }

        // Reversed known fields, a non-minimal varint, unknown field and mixed packed/unpacked values.
        Catalog alternate = codec.read(Catalog.class, hex("5001520202035004a006011081000800"));
        check(alternate.getCount() == 1 && alternate.getSerials().equals(List.of(1L, 2L, 3L, 4L)), "alternate encoding");
        for (String invalid : List.of("00", "03", "0b0c", "0e", "08", "1280", "6202ff", "6201ff", "6201c0",
                "08ffffffffffffffffff02", "10011002", "108080808010", "1a0178", "520180",
                "628080808008", "ffffffff1f00", "2a020a00", "2a040a023200", "2a060a042a002a00"))
            reject(() -> codec.read(Catalog.class, hex(invalid)), invalid);

        var narrow = codec(Scalars.type());
        reject(() -> narrow.read(Scalars.class, hex("508002")), "byte overflow");
        reject(() -> narrow.read(Scalars.class, hex("40808004")), "short overflow");
        reject(() -> narrow.read(Scalars.class, hex("08808004")), "char overflow");
        reject(() -> codec.read(Item.class, hex("12001a00")), "two variants");
        reject(() -> codec.write(Catalog.newBuilder().withTitle("\ud800").build()), "unpaired surrogate");

        var box = codec(Box.type()).withLimits(1024, 4);
        reject(() -> box.read(Box.class, hex("0a080a060a040a020a00")), "depth");
        byte[] snapshot = codec.write(catalog());
        var small = codec.withLimits(snapshot.length - 1, 100);
        reject(() -> small.write(catalog()), "size");
        reject(() -> small.read(Catalog.class, snapshot), "size");
        for (int i = 0; i < 1000; i++) {
            byte[] mutation = snapshot.clone();
            mutation[random.nextInt(mutation.length)] ^= 1 << random.nextInt(8);
            try {
                Catalog data = codec.read(Catalog.class, mutation);
                codec.read(Catalog.class, codec.write(data));
            } catch (IllegalArgumentException expected) {
                // A mutated payload may no longer be valid.
            }
        }
        System.out.println("Protobuf verified 256 DynamicMessage exchanges, malformed inputs and 1000 mutations.");
    }

    static void reject(Runnable action, String label) {
        try {
            action.run();
            throw new AssertionError("Accepted " + label);
        } catch (IllegalArgumentException expected) {
            // Expected codec failure.
        }
    }

    static byte[] hex(String value) {
        byte[] result = new byte[value.length() / 2];
        for (int i = 0; i < result.length; i++) result[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        return result;
    }
}
