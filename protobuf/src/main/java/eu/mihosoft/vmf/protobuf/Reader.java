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

import eu.mihosoft.vmf.runtime.core.VObject;
import eu.mihosoft.vmf.runtime.core.RefSet;

import java.util.*;

import static eu.mihosoft.vmf.protobuf.Wire.*;

/** Constructs using the generated builders, then resolves references within this document only. */
final class Reader {
    private final VMFProtobuf codec;
    private final Map<String, VObject> ids = new HashMap<>();
    private final Map<String, Definition> immutable = new HashMap<>();
    private final List<Runnable> references = new ArrayList<>();
    private final List<Runnable> keyed = new ArrayList<>();

    Reader(VMFProtobuf codec) { this.codec = codec; }

    VObject read(Plan root, byte[] bytes) {
        var parsed = model(new Input(bytes, 0, bytes.length, codec.maxDepth), root);
        VObject result = build(parsed, codec.maxDepth);
        references.forEach(Runnable::run);
        keyed.forEach(Runnable::run);
        return result;
    }

    // Collect immutable definitions before invoking builders. An alias can precede its target.
    private static final class Definition {
        final Plan plan;
        final String id;
        final Map<Plan.Field, Object> values;
        VObject instance;
        boolean building;

        Definition(Plan plan, String id, Map<Plan.Field, Object> values) {
            this.plan = plan;
            this.id = id;
            this.values = values;
        }
    }

    private Definition model(Input in, Plan declared) {
        if (!declared.variant) return body(in, declared);
        require(in.more(), "Empty variant");
        int tag = in.tag();
        require((tag & 7) == BYTES, "Expected a message in variant");
        Plan actual = codec.variant(declared, tag >>> 3);
        Input concrete = in.slice(true);
        require(!in.more(), "Several variant alternatives");
        return body(concrete, actual);
    }

    private Definition body(Input in, Plan plan) {
        Map<Plan.Field, Object> values = new HashMap<>();
        Set<Integer> cleared = new HashSet<>();
        String id = null;
        boolean first = true;
        while (in.more()) {
            int tag = in.tag();
            int number = tag >>> 3, wire = tag & 7;
            Plan.Field field = plan.fields.get(number);
            if (number == REF && plan.immutable) {
                require(first && wire == BYTES, "Invalid immutable alias");
                String alias = in.text();
                require(!alias.isEmpty() && !in.more(), "Immutable alias must be the only field");
                return new Definition(plan, alias, null);
            }
            first = false;
            if (number == ID && plan.synthetic) {
                require(id == null && wire == BYTES, "Invalid synthetic ID");
                id = in.text();
            } else if (number == CLEARED) {
                require(wire == VARINT || wire == BYTES, "Wrong clear encoding");
                if (wire == VARINT) clear(in, cleared);
                else {
                    Input packed = in.slice(false);
                    while (packed.more()) clear(packed, cleared);
                }
            } else if (field == null) {
                in.skip(wire);
            } else if (!field.repeated) {
                require(!values.containsKey(field), "Duplicate field " + field.name);
                values.put(field, element(in, wire, field, field.value));
            } else {
                repeated(in, wire, field, values);
            }
        }
        for (int tag : cleared) {
            var field = plan.fields.get(tag);
            if (field == null) continue;
            require(!values.containsKey(field), "Field present and cleared: " + field.name);
            if (field.clearable) values.put(field, field.map ? Map.of() : field.repeated ? List.of() : null);
        }

        var definition = new Definition(plan, id, values);
        if (plan.immutable && id != null)
            require(immutable.putIfAbsent(id, definition) == null, "Duplicate immutable ID " + id);
        return definition;
    }

    private VObject build(Definition node, int depth) {
        require(depth > 0, "Maximum embedded value depth exceeded");
        Plan plan = node.plan;
        if (node.values == null) {
            var target = immutable.get(node.id);
            require(target != null && target.plan == plan, "Missing or incompatible immutable ID " + node.id);
            node = target;
        }
        if (node.instance != null) return node.instance;
        require(!node.building, "Cyclic immutable value");
        node.building = true;
        var values = node.values;
        String id = node.id;
        var builder = plan.type.newBuilder();
        for (Plan.Field f : plan.fields.values()) {
            if (!values.containsKey(f) || f.reference) continue;
            Object value = values.get(f);
            if (f.embedded && value != null) {
                if (f.repeated) {
                    var members = new ArrayList<VObject>();
                    Set<VObject> seen = f.unique ? Collections.newSetFromMap(new IdentityHashMap<>()) : null;
                    for (Object child : (Collection<?>) value) {
                        var member = build((Definition) child, depth - 1);
                        require(seen == null || seen.add(member), "Duplicate identity in " + f.name);
                        members.add(member);
                    }
                    value = members;
                } else value = build((Definition) value, depth - 1);
                values.put(f, value);
            }
            if (!f.keyed) builder.with(f.name, value);
        }
        VObject result = builder.build();
        node.instance = result;
        node.building = false;
        if (plan.id != null) {
            Object value = plan.id.on(result).get();
            if (value != null) id = value.toString();
        }
        if (id != null) require(!id.isEmpty() && ids.putIfAbsent(id, result) == null, "Duplicate or empty ID " + id);
        for (Plan.Field f : plan.fields.values()) {
            if (!values.containsKey(f)) continue;
            Object data = values.get(f);
            if (f.reference) references.add(() -> resolve(result, f, data));
            else if (f.keyed) keyed.add(() -> replace(result, f, (Collection<?>) data));
        }
        return result;
    }

    private void clear(Input in, Set<Integer> cleared) {
        long number = in.varint();
        require(number > 0 && number <= 536870911, "Invalid cleared field number");
        cleared.add((int) number);
    }

    private void resolve(VObject object, Plan.Field field, Object data) {
        if (codec.references == VMFProtobuf.References.OMIT) return;
        require(codec.references == VMFProtobuf.References.IDS, "Reference in " + field.name);
        if (!field.repeated) {
            field.on(object).set(data == null ? null : target(field, data));
        } else {
            var result = new ArrayList<VObject>();
            for (Object id : (Collection<?>) data) result.add(target(field, id));
            replace(object, field, result);
        }
    }

    private VObject target(Plan.Field field, Object id) {
        VObject target = ids.get(id);
        require(target != null && codec.plan(field.target).api.isInstance(target),
                "Unresolved or incompatible reference in " + field.name + ": " + id);
        return target;
    }

    @SuppressWarnings("unchecked")
    private void replace(VObject object, Plan.Field field, Collection<?> values) {
        Object current = field.on(object).get();
        if (current instanceof RefSet) {
            var set = (RefSet<VObject>) current;
            set.clear();
            set.addAll((Collection<VObject>) values);
            require(set.size() == values.size(), "Duplicate reference in " + field.name);
            return;
        }
        var collection = (Collection<Object>) current;
        collection.clear();
        collection.addAll(values);
        require(collection.size() == values.size(), "Duplicate entry in " + field.name);
    }

    @SuppressWarnings("unchecked")
    private void repeated(Input in, int wire, Plan.Field f, Map<Plan.Field, Object> values) {
        if (f.map) {
            require(wire == BYTES, "Expected a map entry");
            var map = (Map<Object, Object>) values.computeIfAbsent(f, unused -> new LinkedHashMap<>());
            Input entry = in.slice(true);
            Object key = null, value = null;
            boolean present = false;
            while (entry.more()) {
                int tag = entry.tag();
                switch (tag >>> 3) {
                    case 1:
                        require(key == null, "Repeated map key");
                        key = element(entry, tag & 7, f, f.key);
                        break;
                    case 2:
                        require(!present, "Repeated map value");
                        value = element(entry, tag & 7, f, f.value);
                        present = true;
                        break;
                    default: entry.skip(tag & 7);
                }
            }
            require(key != null && !map.containsKey(key), "Duplicate or missing map key in " + f.name);
            map.put(key, value);
            return;
        }
        var items = (Collection<Object>) values.computeIfAbsent(f, unused ->
                f.unique ? new LinkedHashSet<>() : new ArrayList<>());
        if (f.nullable) {
            require(wire == BYTES, "Expected nullable wrapper");
            Input wrapped = in.slice(true);
            Object value = null;
            boolean present = false;
            while (wrapped.more()) {
                int tag = wrapped.tag();
                if ((tag >>> 3) == 1) {
                    require(!present, "Duplicate wrapped value");
                    value = element(wrapped, tag & 7, f, f.value);
                    present = true;
                } else wrapped.skip(tag & 7);
            }
            items.add(value);
        } else if (wire == BYTES && encoding(f.value) != BYTES) {
            Input packed = in.slice(false);
            while (packed.more()) add(items, f, element(packed, encoding(f.value), f, f.value));
        } else {
            add(items, f, element(in, wire, f, f.value));
        }
    }

    private void add(Collection<Object> items, Plan.Field field, Object value) {
        require(!field.unique || value != null, "Null set element");
        require(items.add(value), "Duplicate set member in " + field.name);
    }

    private Object element(Input in, int wire, Plan.Field f, String kind) {
        require(wire == encoding(kind), "Wrong wire type for " + f.name);
        if (kind.startsWith("msg:") || kind.startsWith("var:")) return model(in.slice(true), codec.plan(f.target));
        if (kind.startsWith("ref:")) return in.text();
        if (kind.startsWith("external:")) return codec.external(kind).decode(Values.read(in.slice(true)));
        switch (kind) {
            case "value": return Values.read(in.slice(true));
            case "string": return in.text();
            case "uuid":
                String text = in.text();
                UUID uuid = UUID.fromString(text);
                require(uuid.toString().equalsIgnoreCase(text), "Invalid UUID");
                return uuid;
            case "char": return (char) bounded(in.varint(), 0, 65535);
            case "boolean": return in.varint() != 0;
            case "int8": return (byte) bounded(in.zigzag(), Byte.MIN_VALUE, Byte.MAX_VALUE);
            case "int16": return (short) bounded(in.zigzag(), Short.MIN_VALUE, Short.MAX_VALUE);
            case "int32": return bounded(in.varint(), Integer.MIN_VALUE, Integer.MAX_VALUE);
            case "int64": return in.varint();
            case "float32": return Float.intBitsToFloat((int) in.fixed(4));
            case "float64": return Double.longBitsToDouble(in.fixed(8));
            default:
                int code = bounded(in.varint(), 1, Integer.MAX_VALUE);
                var constant = f.constants.get(code);
                require(constant != null, "Unknown enum constant " + code);
                return constant;
        }
    }

    private int bounded(long value, int min, int max) {
        require(value >= min && value <= max, "Integer out of range");
        return (int) value;
    }
}
