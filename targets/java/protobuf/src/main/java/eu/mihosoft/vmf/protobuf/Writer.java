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

import java.util.*;

import static eu.mihosoft.vmf.protobuf.Wire.*;

/** Per-write graph index and canonical field encoder. */
final class Writer {
    private final VMFProtobuf codec;
    private final Map<VObject, String> ids = new IdentityHashMap<>();
    private final Set<String> occupied = new HashSet<>();
    private final List<VObject> order = new ArrayList<>();
    private final List<VObject> immutableOrder = new ArrayList<>();
    private final Set<VObject> indexed = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<VObject> written = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<VObject> referenced = Collections.newSetFromMap(new IdentityHashMap<>());

    Writer(VMFProtobuf codec) { this.codec = codec; }

    byte[] write(Plan declared, VObject root) {
        index(root, codec.maxDepth);
        order.addAll(immutableOrder);
        long next = 1;
        for (VObject object : order) {
            if (!referenced.remove(object) || ids.containsKey(object)) continue;
            Plan plan = codec.actual(object);
            require(plan.synthetic && plan.id == null, "Missing declared reference ID for " + plan.type.getName());
            while (occupied.contains(Long.toString(next))) next++;
            ids.put(object, Long.toString(next++));
        }
        require(referenced.isEmpty(), "Reference outside the snapshot");
        var result = new Output(codec.maxBytes, codec.maxDepth);
        model(result, declared, root);
        return result.array();
    }

    private void index(VObject object, int depth) {
        require(depth > 0, "Protobuf depth limit exceeded");
        Plan plan = codec.actual(object);
        if (plan.immutable) {
            if (!indexed.add(object)) {
                if (codec.references == VMFProtobuf.References.IDS) referenced.add(object);
                return;
            }
            immutableOrder.add(object);
        } else {
            order.add(object);
        }
        if (plan.id != null) {
            Object value = plan.id.on(object).get();
            if (value != null) {
                String id = value.toString();
                require(!id.isEmpty() && occupied.add(id), "Empty or duplicate ID " + id);
                ids.put(object, id);
            }
        }
        // Traverse in VMF property order, independent of historical field numbers.
        for (var field : plan.traversal) {
            Object data = field.on(object).get();
            if (data == null) continue;
            Iterable<?> values = field.repeated ? (Iterable<?>) data : List.of(data);
            for (Object value : values) {
                require(value instanceof VObject, "Null model element in " + field.name);
                if (field.embedded) {
                    if (field.unique && codec.references == VMFProtobuf.References.IDS
                            && codec.actual((VObject) value).immutable) referenced.add((VObject) value);
                    index((VObject) value, depth - 1);
                }
                else if (codec.references == VMFProtobuf.References.IDS) referenced.add((VObject) value);
                else require(codec.references == VMFProtobuf.References.OMIT, "Reference in " + field.name);
            }
        }
    }

    private void model(Output out, Plan declared, VObject object) {
        Plan actual = codec.actual(object);
        if (declared.variant) {
            require(codec.variant(declared, actual.number) == actual, "Incompatible variant");
            Output concrete = out.child();
            body(concrete, actual, object);
            out.message(actual.number, concrete);
        } else {
            require(declared == actual, "Incompatible concrete type");
            body(out, actual, object);
        }
    }

    private void body(Output out, Plan plan, VObject object) {
        if (plan.immutable && ids.containsKey(object) && !written.add(object)) {
            out.string(REF, ids.get(object));
            return;
        }
        Output clears = null;
        var values = new LinkedHashMap<Plan.Field, Object>();
        for (Plan.Field f : plan.fields.values()) {
            if (f.reference && codec.references == VMFProtobuf.References.OMIT) continue;
            Object value = f.on(object).get();
            if (value == null || f.repeated && (f.map ? ((Map<?, ?>) value).isEmpty()
                    : !((Iterable<?>) value).iterator().hasNext())) {
                if (f.clearable) {
                    if (clears == null) clears = out.packed();
                    clears.varint(f.tag);
                }
                continue;
            }
            values.put(f, value);
        }
        boolean metadata = false;
        for (var entryValue : values.entrySet()) {
            Plan.Field f = entryValue.getKey();
            Object value = entryValue.getValue();
            if (!metadata && f.tag > CLEARED) {
                metadata(out, plan, object, clears);
                metadata = true;
            }
            if (f.map) {
                for (var pair : ((Map<?, ?>) value).entrySet()) {
                    Output entry = out.child();
                    element(entry, 1, f, f.key, pair.getKey());
                    if (pair.getValue() != null) element(entry, 2, f, f.value, pair.getValue());
                    out.message(f.tag, entry);
                }
            } else if (f.nullable) {
                for (Object item : (Collection<?>) value) {
                    Output entry = out.child();
                    if (item != null) element(entry, 1, f, f.value, item);
                    out.message(f.tag, entry);
                }
            } else if (!f.repeated) {
                element(out, f.tag, f, f.value, value);
            } else if (encoding(f.value) == BYTES) {
                for (Object item : (Iterable<?>) value) element(out, f.tag, f, f.value, item);
            } else {
                Output packed = out.packed();
                for (Object item : (Collection<?>) value) element(packed, 0, f, f.value, item);
                out.message(f.tag, packed);
            }
        }
        if (!metadata) metadata(out, plan, object, clears);
    }

    private void metadata(Output out, Plan plan, VObject object, Output clears) {
        if (plan.synthetic && ids.containsKey(object)) out.string(ID, ids.get(object));
        if (clears != null) out.message(CLEARED, clears);
    }

    private void element(Output out, int tag, Plan.Field field, String kind, Object item) {
        require(item != null || "value".equals(kind) && !field.unique, "Null element in " + field.name);
        if (kind.startsWith("msg:") || kind.startsWith("var:")) {
            Output nested = out.child();
            model(nested, codec.plan(field.target), (VObject) item);
            out.message(tag, nested);
        } else if (kind.startsWith("ref:")) {
            String id = ids.get(item);
            require(id != null, "Missing reference ID in " + field.name);
            out.string(tag, id);
        } else if (kind.equals("value") || kind.startsWith("external:")) {
            Output nested = out.child();
            Values.write(nested, kind.equals("value") ? item : codec.external(kind).encode(item));
            out.message(tag, nested);
        } else {
            if (tag != 0) out.tag(tag, encoding(kind));
            switch (kind) {
                case "string": case "uuid": out.text(item.toString()); break;
                case "char": out.varint((char) item); break;
                case "boolean": out.varint((boolean) item ? 1 : 0); break;
                case "int8": case "int16": out.zigzag(((Number) item).longValue()); break;
                case "int32": case "int64": out.varint(((Number) item).longValue()); break;
                case "float32": out.fixed(Float.floatToIntBits((float) item), 4); break;
                case "float64": out.fixed(Double.doubleToLongBits((double) item), 8); break;
                default:
                    Integer code = field.codes.get(item);
                    require(code != null, "Unknown enum constant " + item);
                    out.varint(code);
            }
        }
    }
}
