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

import eu.mihosoft.vmf.runtime.core.Annotation;
import eu.mihosoft.vmf.runtime.core.Immutable;
import eu.mihosoft.vmf.runtime.core.Property;
import eu.mihosoft.vmf.runtime.core.Type;
import eu.mihosoft.vmf.runtime.core.VObject;

import java.util.*;

import static eu.mihosoft.vmf.protobuf.Wire.require;

/** The generated annotations are the sole source of numbers and field encodings. */
final class Plan {
    private static final String TAG = "vmf:wire:tag", PROTOBUF = "vmf:wire:protobuf";
    final Type type;
    final Class<? extends VObject> api;
    final int number;
    final boolean variant, synthetic, immutable;
    final Map<Integer, Field> fields = new TreeMap<>();
    final List<Field> traversal = new ArrayList<>();
    Field id;

    Plan(Type type, Class<? extends VObject> api) {
        this.type = type;
        this.api = api;
        immutable = Immutable.class.isAssignableFrom(api);
        var reflect = type.reflect();
        String layout = reflect.annotationByKey(PROTOBUF).map(Annotation::getValue).orElseThrow(() ->
                new IllegalArgumentException(type.getName() + " needs regeneration with vmf-wire.lock"));
        variant = layout.startsWith("variant");
        synthetic = layout.endsWith("/synthetic");
        if (type.isInterfaceOnly()) {
            number = 0;
            return;
        }
        number = Integer.parseInt(reflect.annotationByKey(TAG).orElseThrow().getValue());
        for (Property prop : reflect.properties()) {
            if (prop.annotationByKey(TAG).isEmpty()) continue; // inverse container
            Field field = new Field(api, prop);
            if (field.embedded || field.reference) traversal.add(field);
            require(fields.put(field.tag, field) == null, "Duplicate generated field number");
            if (field.id) id = field;
        }
    }

    static final class Field {
        final String name, value, key, target;
        final boolean repeated, map, nullable, unique, reference, embedded, clearable, id, keyed;
        final int tag;
        final Map<Integer, Enum<?>> constants = new HashMap<>();
        final Map<Enum<?>, Integer> codes = new HashMap<>();

        Field(Class<?> owner, Property property) {
            name = property.getName();
            tag = Integer.parseInt(property.annotationByKey(TAG).orElseThrow().getValue());
            String[] parts = property.annotationByKey(PROTOBUF).orElseThrow().getValue().split("/");
            map = "map".equals(parts[0]);
            repeated = !"single".equals(parts[0]);
            unique = "ordered".equals(parts[0]) || "set".equals(parts[0]);
            nullable = "nullable".equals(parts[0]);
            keyed = property.getKeyPropertyName().isPresent();
            key = map ? parts[1] : null;
            value = parts[map ? 2 : 1];
            reference = value.startsWith("ref:");
            embedded = value.startsWith("msg:") || value.startsWith("var:");
            target = reference || embedded ? owner.getPackageName() + "." + value.substring(4) : null;
            clearable = Arrays.asList(parts).contains("clear");
            id = Arrays.asList(parts).contains("id");
            if (value.startsWith("enum:")) {
                var descriptor = property.getType().getDescriptor();
                if (repeated) descriptor = descriptor.getArguments().get(map ? 1 : 0);
                String className = descriptor.getName();
                try {
                    var host = Class.forName(className, false, owner.getClassLoader());
                    require(host.isEnum(), "Expected an enum for " + className);
                    Map<String, Integer> table = new HashMap<>();
                    for (String pair : parts[parts.length - 1].split(",")) {
                        int equal = pair.indexOf('=');
                        table.put(pair.substring(0, equal), Integer.valueOf(pair.substring(equal + 1)));
                    }
                    for (Object element : host.getEnumConstants()) {
                        var constant = (Enum<?>) element;
                        var code = table.remove(constant.name());
                        require(code != null && code > 0 && constants.put(code, constant) == null,
                                "Enum table mismatch for " + className);
                        codes.put(constant, code);
                    }
                    require(table.isEmpty(), "Enum table mismatch for " + className);
                } catch (ClassNotFoundException ex) {
                    throw new IllegalArgumentException("Missing enum " + className, ex);
                }
            }
        }

        Property on(VObject owner) {
            return owner.vmf().reflect().propertyByName(name).orElseThrow();
        }
    }
}
