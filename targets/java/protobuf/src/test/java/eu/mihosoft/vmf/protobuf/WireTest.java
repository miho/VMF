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
package eu.mihosoft.vmf.protobuf;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;

import java.io.File;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class WireTest {
    @Test public void sharedWireVectors() throws Exception {
        var vectors = new ObjectMapper().readTree(new File("../../../conformance/protobuf/primitives.json"));
        for (var row : vectors) {
            String kind = row.get(0).asText(), value = row.get(1).asText(), expected = row.get(2).asText();
            Wire.Output output = new Wire.Output(100, 1);
            switch (kind) {
                case "varint": output.varint(Long.parseLong(value)); break;
                case "zigzag": output.zigzag(Long.parseLong(value)); break;
                case "fixed32": output.fixed(Long.parseLong(value), 4); break;
                case "fixed64": output.fixed(Long.parseLong(value), 8); break;
                case "utf8": output.text(value); break;
                default: fail(kind);
            }
            StringBuilder hex = new StringBuilder();
            byte[] written = output.array();
            for (byte b : written) hex.append(String.format("%02x", b & 255));
            assertEquals(row.toString(), expected, hex.toString());
            var in = new Wire.Input(written, 0, written.length, 1);
            switch (kind) {
                case "varint": assertEquals(value, Long.toString(in.varint())); break;
                case "zigzag": assertEquals(value, Long.toString(in.zigzag())); break;
                case "fixed32": assertEquals(value, Long.toString(in.fixed(4))); break;
                case "fixed64": assertEquals(value, Long.toString(in.fixed(8))); break;
                case "utf8": assertEquals(value, in.text()); break;
                default: fail(kind);
            }
            assertFalse(in.more());
        }
    }

    @Test public void lastFieldNumberAndNonMinimalVarint() {
        var out = new Wire.Output(16, 1);
        out.tag(536870911, Wire.FIXED32);
        var in = new Wire.Input(out.array(), 0, out.array().length, 1);
        assertEquals(536870911, in.tag() >>> 3);
        assertEquals(1, new Wire.Input(new byte[]{(byte) 129, 0}, 0, 2, 1).varint());
    }

    @Test public void invalidLengthsUtf8AndGroups() {
        assertThrows(IllegalArgumentException.class,
                () -> new Wire.Input(new byte[]{3, 0}, 0, 2, 1).skip(2));
        assertThrows(IllegalArgumentException.class,
                () -> new Wire.Input(new byte[]{11}, 0, 1, 1).tag());
        assertThrows(IllegalArgumentException.class,
                () -> new Wire.Input(new byte[]{2, (byte) 192, (byte) 128}, 0, 3, 1).text());
        assertThrows(IllegalArgumentException.class,
                () -> new Wire.Output(8, 1).text("\ud800"));
    }

    @Test public void treeBounds() {
        List<Object> cycle = new ArrayList<>();
        cycle.add(cycle);
        assertThrows(IllegalArgumentException.class, () -> Values.write(new Wire.Output(32, 4), cycle));
        assertThrows(IllegalArgumentException.class,
                () -> Values.write(new Wire.Output(32, 4), BigInteger.ONE.shiftLeft(64)));
        assertThrows(IllegalArgumentException.class, () -> new Wire.Output(2, 1).text("λλ"));
    }
}
