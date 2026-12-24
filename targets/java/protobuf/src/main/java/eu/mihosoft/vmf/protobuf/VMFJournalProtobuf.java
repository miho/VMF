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

import eu.mihosoft.vmf.runtime.core.journal.ChangeJournal;
import eu.mihosoft.vmf.runtime.core.journal.ChangeJournal.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static eu.mihosoft.vmf.protobuf.Wire.*;

/** Preview codec for the portable edits in journal-v1.proto. */
public final class VMFJournalProtobuf {
    private static final int LIMIT = 16 * 1024 * 1024;
    private static final long MAX_SEQUENCE = (1L << 53) - 1;
    private static final List<Kind> KINDS = List.of(Kind.SET, Kind.LIST_ADD, Kind.LIST_REMOVE, Kind.LIST_SET,
            Kind.MAP_EDIT, Kind.TYPED_MAP_EDIT, Kind.SET_EDIT, Kind.REF_SET_EDIT);

    private VMFJournalProtobuf() {}

    public static byte[] write(ChangeJournal journal) {
        Output out = new Output(LIMIT, 8);
        out.tag(1, VARINT); out.varint(journal.wireVersion());
        out.string(2, journal.model());
        out.tag(3, VARINT); out.varint(journal.modelVersion());
        out.string(4, journal.root());
        out.string(5, journal.checkpoint());
        if (journal.baseSequence() != 0) position(out, 6, journal.baseSequence());
        for (Frame frame : journal.transactions()) {
            Output next = out.child();
            position(next, 1, frame.sequence());
            for (Operation op : frame.operations()) writeEdit(next, op);
            out.message(7, next);
        }
        return out.array();
    }

    private static void position(Output out, int field, long sequence) {
        require(sequence <= MAX_SEQUENCE, "Sequence exceeds portable range");
        out.tag(field, VARINT);
        out.varint(sequence);
    }

    private static void writeEdit(Output frame, Operation op) {
        int kind = KINDS.indexOf(op.kind()) + 1;
        require(kind != 0, "Unsupported portable edit " + op.kind());
        Output edit = frame.child();
        edit.tag(1, VARINT); edit.varint(kind);
        edit.string(2, op.target());
        edit.string(3, op.property());
        if (!op.indices().isEmpty()) {
            Output indices = edit.packed();
            for (int index : op.indices()) indices.varint(index);
            edit.message(4, indices);
        }
        if (op.kind() == Kind.MAP_EDIT) {
            values(edit, 5, flatten(op.beforeEntries()));
            values(edit, 6, flatten(op.afterEntries()));
        } else if (op.kind() == Kind.TYPED_MAP_EDIT) {
            values(edit, 5, flatten(op.beforeTypedEntries()));
            values(edit, 6, flatten(op.afterTypedEntries()));
        } else {
            if (op.kind() == Kind.SET_EDIT) { members(op.before()); members(op.after()); }
            values(edit, 5, op.before());
            values(edit, 6, op.after());
        }
        for (Creation c : op.created()) {
            Output creation = edit.child();
            creation.string(1, c.id());
            creation.string(2, c.type());
            c.properties().forEach((key, initial) -> property(creation, 3, key, initial));
            c.mapProperties().forEach((key, entries) -> property(creation, 4, key, flatten(entries)));
            c.typedMapProperties().forEach((key, entries) -> property(creation, 5, key, flatten(entries)));
            c.setProperties().forEach((key, members) -> property(creation, 6, key, members(members)));
            edit.message(7, creation);
        }
        frame.message(2, edit);
    }

    private static void property(Output creation, int field, String key, List<Value> initial) {
        Output property = creation.child();
        property.string(1, key);
        values(property, 2, initial);
        creation.message(field, property);
    }

    // Native map/set equality disagrees on the sign of zero. Values remain exact.
    private static Value member(Value value) {
        require(value.kind() != ValueKind.FLOAT && value.kind() != ValueKind.DOUBLE,
                "Nonportable floating-point membership");
        return value;
    }

    private static List<Value> members(List<Value> values) {
        values.forEach(VMFJournalProtobuf::member);
        return values;
    }

    private static List<Value> flatten(Map<?, Value> entries) {
        List<Value> pairs = new ArrayList<>();
        entries.forEach((key, value) -> {
            pairs.add(key instanceof String ? new Value(ValueKind.STRING, (String) key) : member((Value) key));
            pairs.add(value);
        });
        return pairs;
    }

    private static void values(Output parent, int field, List<Value> values) {
        for (Value value : values) {
            Output out = parent.child();
            String text = value.text();
            switch (value.kind()) {
                case NULL: out.message(1, out.child()); break;
                case BOOLEAN: out.tag(2, VARINT); out.varint(Boolean.parseBoolean(text) ? 1 : 0); break;
                case BYTE: out.tag(3, VARINT); out.zigzag(Byte.parseByte(text)); break;
                case SHORT: out.tag(4, VARINT); out.zigzag(Short.parseShort(text)); break;
                case INT: out.tag(5, VARINT); out.zigzag(Integer.parseInt(text)); break;
                case LONG: out.tag(6, VARINT); out.zigzag(Long.parseLong(text)); break;
                case FLOAT: out.tag(7, FIXED32); out.fixed(Float.floatToIntBits(Float.parseFloat(text)), 4); break;
                case DOUBLE: out.tag(8, FIXED64); out.fixed(Double.doubleToLongBits(Double.parseDouble(text)), 8); break;
                case CHAR: out.tag(9, VARINT); out.varint(Integer.parseInt(text)); break;
                case STRING: out.string(10, text); break;
                case REFERENCE: out.string(11, text); break;
                default: throw new IllegalArgumentException("Unsupported portable value " + value.kind());
            }
            parent.message(field, out);
        }
    }

    // Fields can arrive in any order. Never silently replace a singular field or skip an unknown edit.
    private static final class Fields {
        private int seen;

        int next(Input in, int lastSingular) {
            int tag = in.tag();
            int number = tag >>> 3;
            if (number <= lastSingular) {
                require((seen & (1 << number)) == 0, "Duplicate journal field");
                seen |= 1 << number;
            }
            return tag;
        }
    }

    private static IllegalArgumentException unknown() {
        return new IllegalArgumentException("Unknown journal field or incorrect wire type");
    }

    private static long number(Input in, long max) {
        long value = in.varint();
        require(value >= 0 && value <= max, "Journal integer out of range");
        return value;
    }

    public static ChangeJournal read(byte[] bytes) {
        require(bytes.length <= LIMIT, "Protobuf size limit exceeded");
        Input in = new Input(bytes, 0, bytes.length, 8);
        Fields fields = new Fields();
        String model = "", root = "", checkpoint = "";
        int version = 0, modelVersion = 0;
        long base = 0;
        List<Frame> frames = new ArrayList<>();
        while (in.more()) {
            switch (fields.next(in, 6)) {
                case 8: version = (int) number(in, Integer.MAX_VALUE); break;
                case 18: model = in.text(); break;
                case 24: modelVersion = (int) number(in, Integer.MAX_VALUE); break;
                case 34: root = in.text(); break;
                case 42: checkpoint = in.text(); break;
                case 48: base = number(in, MAX_SEQUENCE); break;
                case 58: frames.add(frame(in.slice(true))); break;
                default: throw unknown();
            }
        }
        require(version == ChangeJournal.VERSION, "Unsupported journal version");
        return new ChangeJournal(model, modelVersion, root, checkpoint, base, frames);
    }

    private static Frame frame(Input in) {
        long sequence = 0;
        List<Operation> operations = new ArrayList<>();
        Fields fields = new Fields();
        while (in.more()) {
            switch (fields.next(in, 1)) {
                case 8: sequence = number(in, MAX_SEQUENCE); break;
                case 18: operations.add(edit(in.slice(true))); break;
                default: throw unknown();
            }
        }
        return new Frame(sequence, operations);
    }

    private static Operation edit(Input in) {
        int kind = 0;
        String target = "", property = "";
        List<Integer> indices = new ArrayList<>();
        List<Value> before = new ArrayList<>(), after = new ArrayList<>();
        List<Creation> created = new ArrayList<>();
        Fields fields = new Fields();
        while (in.more()) {
            switch (fields.next(in, 3)) {
                case 8: kind = (int) number(in, KINDS.size()); break;
                case 18: target = in.text(); break;
                case 26: property = in.text(); break;
                case 32: indices.add((int) number(in, Integer.MAX_VALUE)); break;
                case 34:
                    Input packed = in.slice(false);
                    while (packed.more()) indices.add((int) number(packed, Integer.MAX_VALUE));
                    break;
                case 42: before.add(value(in.slice(true))); break;
                case 50: after.add(value(in.slice(true))); break;
                case 58: created.add(creation(in.slice(true))); break;
                default: throw unknown();
            }
        }
        require(kind > 0, "Missing journal edit kind");
        if (KINDS.get(kind - 1) == Kind.MAP_EDIT || KINDS.get(kind - 1) == Kind.TYPED_MAP_EDIT) {
            require(indices.isEmpty() && created.isEmpty(), "Unexpected map positions or creations");
            return KINDS.get(kind - 1) == Kind.MAP_EDIT
                    ? Operation.mapEdit(target, property, pairs(before, VMFJournalProtobuf::stringKey),
                            pairs(after, VMFJournalProtobuf::stringKey))
                    : Operation.typedMapEdit(target, property, pairs(before, VMFJournalProtobuf::member),
                            pairs(after, VMFJournalProtobuf::member));
        }
        if (KINDS.get(kind - 1) == Kind.SET_EDIT) { members(before); members(after); }
        return new Operation(KINDS.get(kind - 1), target, property, indices, before, after, created);
    }

    private static String stringKey(Value key) {
        require(key.kind() == ValueKind.STRING, "Expected a string map key");
        return key.text();
    }

    private static <K> Map<K, Value> pairs(List<Value> values, java.util.function.Function<Value, K> key) {
        require(values.size() % 2 == 0, "Incomplete map entry");
        Map<K, Value> entries = new LinkedHashMap<>();
        for (int i = 0; i < values.size(); i += 2) {
            require(entries.putIfAbsent(key.apply(values.get(i)), values.get(i + 1)) == null, "Duplicate map key");
        }
        return entries;
    }

    private static Creation creation(Input in) {
        String id = "", type = "";
        Map<String, List<Value>> properties = new LinkedHashMap<>();
        Map<String, List<Value>> sets = new LinkedHashMap<>();
        Map<String, Map<String, Value>> maps = new LinkedHashMap<>();
        Map<String, Map<Value, Value>> typed = new LinkedHashMap<>();
        Fields fields = new Fields();
        while (in.more()) {
            switch (fields.next(in, 2)) {
                case 10: id = in.text(); break;
                case 18: type = in.text(); break;
                case 26: property(in.slice(true), properties, v -> v); break;
                case 34: property(in.slice(true), maps, v -> pairs(v, VMFJournalProtobuf::stringKey)); break;
                case 42: property(in.slice(true), typed, v -> pairs(v, VMFJournalProtobuf::member)); break;
                case 50: property(in.slice(true), sets, VMFJournalProtobuf::members); break;
                default: throw unknown();
            }
        }
        return new Creation(id, type, properties, maps, typed, sets);
    }

    private static <T> void property(Input in, Map<String, T> properties, java.util.function.Function<List<Value>, T> decode) {
        String key = "";
        List<Value> values = new ArrayList<>();
        Fields fields = new Fields();
        while (in.more()) {
            switch (fields.next(in, 1)) {
                case 10: key = in.text(); break;
                case 18: values.add(value(in.slice(true))); break;
                default: throw unknown();
            }
        }
        require(properties.putIfAbsent(key, decode.apply(values)) == null, "Duplicate creation property");
    }

    private static Value value(Input in) {
        Value value;
        switch (in.tag()) {
            case 10:
                require(!in.slice(true).more(), "Invalid null value");
                value = new Value(ValueKind.NULL, null); break;
            case 16: value = new Value(ValueKind.BOOLEAN, Boolean.toString(number(in, 1) != 0)); break;
            case 24: value = new Value(ValueKind.BYTE, Long.toString(in.zigzag())); break;
            case 32: value = new Value(ValueKind.SHORT, Long.toString(in.zigzag())); break;
            case 40: value = new Value(ValueKind.INT, Long.toString(in.zigzag())); break;
            case 48: value = new Value(ValueKind.LONG, Long.toString(in.zigzag())); break;
            case 61: value = new Value(ValueKind.FLOAT, Float.toHexString(Float.intBitsToFloat((int) in.fixed(4)))); break;
            case 65: value = new Value(ValueKind.DOUBLE, Double.toHexString(Double.longBitsToDouble(in.fixed(8)))); break;
            case 72: value = new Value(ValueKind.CHAR, Long.toString(number(in, 65535))); break;
            case 82: value = new Value(ValueKind.STRING, in.text()); break;
            case 90: value = new Value(ValueKind.REFERENCE, in.text()); break;
            default: throw unknown();
        }
        require(!in.more(), "Multiple alternatives in journal value");
        return value;
    }
}
