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

import java.math.BigInteger;
import java.util.*;

import static eu.mihosoft.vmf.protobuf.Wire.*;

/** Encoding of the shared vmf/wire.proto tree. A present, empty Value means null. */
final class Values {
    private Values() {}

    static void write(Output out, Object tree) {
        if (tree == null) return;
        if (tree instanceof Boolean) {
            out.tag(1, VARINT);
            out.varint((boolean) tree ? 1 : 0);
        } else if (tree instanceof Byte || tree instanceof Short || tree instanceof Integer
                || tree instanceof Long || tree instanceof BigInteger) {
            if (tree instanceof BigInteger) require(((BigInteger) tree).bitLength() <= 63, "Integer outside int64");
            out.tag(2, VARINT);
            out.zigzag(((Number) tree).longValue());
        } else if (tree instanceof Float || tree instanceof Double) {
            out.tag(3, FIXED64);
            out.fixed(Double.doubleToLongBits(((Number) tree).doubleValue()), 8);
        } else if (tree instanceof String) {
            out.string(4, (String) tree);
        } else if (tree instanceof List<?>) {
            Output list = out.child();
            for (Object value : (List<?>) tree) {
                Output item = list.child();
                write(item, value);
                list.message(1, item);
            }
            out.message(5, list);
        } else if (tree instanceof Map<?, ?>) {
            Output map = out.child();
            for (var pair : ((Map<?, ?>) tree).entrySet()) {
                require(pair.getKey() instanceof String, "Expected string map key");
                Output entry = map.child();
                entry.string(1, (String) pair.getKey());
                Output value = entry.child();
                write(value, pair.getValue());
                entry.message(2, value);
                map.message(1, entry);
            }
            out.message(6, map);
        } else {
            throw new IllegalArgumentException("Unsupported vmf.Value " + tree.getClass().getName());
        }
    }

    static Object read(Input in) {
        Object result = null;
        while (in.more()) {
            int tag = in.tag();
            require(result == null, "Several vmf.Value alternatives");
            switch (tag) {
                case 8: result = in.varint() != 0; break;
                case 16: result = in.zigzag(); break;
                case 25: result = Double.longBitsToDouble(in.fixed(8)); break;
                case 34: result = in.text(); break;
                case 42:
                    List<Object> list = new ArrayList<>();
                    Input items = in.slice(true);
                    while (items.more()) {
                        int field = items.tag();
                        if (field == 10) list.add(read(items.slice(true)));
                        else skipUnknown(items, field);
                    }
                    result = list;
                    break;
                case 50:
                    var map = new LinkedHashMap<String, Object>();
                    Input entries = in.slice(true);
                    while (entries.more()) {
                        int field = entries.tag();
                        if (field != 10) {
                            skipUnknown(entries, field);
                            continue;
                        }
                        Input entry = entries.slice(true);
                        String key = null;
                        Object value = null;
                        boolean present = false;
                        while (entry.more()) {
                            int part = entry.tag();
                            if (part == 10 && key == null) key = entry.text();
                            else if (part == 18 && !present) {
                                value = read(entry.slice(true));
                                present = true;
                            } else {
                                require((part >>> 3) > 2, "Invalid map entry");
                                entry.skip(part & 7);
                            }
                        }
                        require(key != null && !map.containsKey(key), "Missing or duplicate map key");
                        map.put(key, value);
                    }
                    result = map;
                    break;
                default: throw new IllegalArgumentException("Unknown vmf.Value alternative");
            }
        }
        return result;
    }

    private static void skipUnknown(Input in, int tag) {
        require((tag >>> 3) != 1, "Invalid vmf.Value collection");
        in.skip(tag & 7);
    }
}
