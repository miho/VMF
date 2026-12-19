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

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;

/** Bounded wire primitives. A submessage reader is a slice of the original input. */
final class Wire {
    static final int VARINT = 0, FIXED64 = 1, BYTES = 2, FIXED32 = 5;
    static final int REF = 2045, ID = 2046, CLEARED = 2047;

    private Wire() {}

    static void require(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }

    static int encoding(String kind) {
        switch (kind) {
            case "boolean": case "int8": case "int16": case "int32": case "int64": case "char":
                return VARINT;
            case "float32": return FIXED32;
            case "float64": return FIXED64;
            default: return kind.startsWith("enum:") ? VARINT : BYTES;
        }
    }

    static final class Output {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final int limit, depth;

        Output(int limit, int depth) {
            require(depth > 0, "Protobuf depth limit exceeded");
            this.limit = limit;
            this.depth = depth;
        }

        Output child() { return new Output(limit - bytes.size(), depth - 1); }
        Output packed() { return new Output(limit - bytes.size(), depth); }
        byte[] array() { return bytes.toByteArray(); }

        private void put(int b) {
            require(bytes.size() < limit, "Protobuf size limit exceeded");
            bytes.write(b);
        }

        void varint(long value) {
            while ((value & ~127L) != 0) {
                put((int) value | 128);
                value >>>= 7;
            }
            put((int) value);
        }

        void zigzag(long value) { varint((value << 1) ^ (value >> 63)); }

        void fixed(long value, int width) {
            for (int i = 0; i < width; i++, value >>>= 8) put((int) value);
        }

        void tag(int number, int encoding) { varint(((long) number << 3) | encoding); }

        void message(int number, Output nested) {
            tag(number, BYTES);
            varint(nested.bytes.size());
            require(nested.bytes.size() <= limit - bytes.size(), "Protobuf size limit exceeded");
            bytes.writeBytes(nested.array());
        }

        void text(String value) {
            require(value.length() <= limit - bytes.size(), "Protobuf size limit exceeded");
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (Character.isSurrogate(c)) {
                    require(Character.isHighSurrogate(c) && ++i < value.length()
                            && Character.isLowSurrogate(value.charAt(i)), "Unpaired surrogate");
                }
            }
            byte[] data = value.getBytes(StandardCharsets.UTF_8);
            varint(data.length);
            require(data.length <= limit - bytes.size(), "Protobuf size limit exceeded");
            bytes.writeBytes(data);
        }

        void string(int number, String text) { tag(number, BYTES); text(text); }
    }

    static final class Input {
        private final byte[] data;
        private final int end, depth;
        private int pos;

        Input(byte[] data, int start, int end, int depth) {
            require(depth > 0, "Protobuf depth limit exceeded");
            this.data = data;
            pos = start;
            this.end = end;
            this.depth = depth;
        }

        boolean more() { return pos < end; }

        long varint() {
            long result = 0;
            for (int shift = 0; shift < 64; shift += 7) {
                require(more(), "Truncated varint");
                int b = data[pos++] & 255;
                require(shift < 63 || b <= 1, "Varint overflow");
                result |= (long) (b & 127) << shift;
                if (b < 128) return result;
            }
            throw new IllegalArgumentException("Invalid varint");
        }

        long zigzag() {
            long raw = varint();
            return (raw >>> 1) ^ -(raw & 1);
        }

        long fixed(int width) {
            require(width <= end - pos, "Truncated fixed field");
            long bits = 0;
            for (int n = 0; n < width; n++) bits |= (data[pos++] & 255L) << (n * 8);
            return bits;
        }

        int tag() {
            long tag = varint();
            require(tag >= 8 && tag <= 0xffffffffL, "Invalid field number");
            int wire = (int) tag & 7;
            require(wire <= BYTES || wire == FIXED32, "Invalid wire type or unsupported group");
            return (int) tag;
        }

        private int length() {
            long n = varint();
            require(n >= 0 && n <= end - pos, "Truncated or oversized field");
            return (int) n;
        }

        Input slice(boolean nested) {
            int length = length();
            var value = new Input(data, pos, pos + length, nested ? depth - 1 : depth);
            pos += length;
            return value;
        }

        String text() {
            int n = length();
            try {
                String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data, pos, n)).toString();
                pos += n;
                return text;
            } catch (CharacterCodingException ex) {
                throw new IllegalArgumentException("Invalid UTF-8", ex);
            }
        }

        void skip(int wire) {
            switch (wire) {
                case VARINT: varint(); break;
                case FIXED64: fixed(8); break;
                case BYTES: int n = length(); pos += n; break;
                case FIXED32: fixed(4); break;
                default: throw new IllegalArgumentException("Invalid wire type");
            }
        }
    }
}
