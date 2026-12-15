/*
 * Copyright 2017-2024 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
 * Copyright 2017-2019 Goethe Center for Scientific Computing, University Frankfurt. All rights reserved.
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
package eu.mihosoft.vmf.python;

import eu.mihosoft.vmf.core.codegen.PythonCapabilities;
import eu.mihosoft.vmf.core.codegen.ResolvedModel;
import eu.mihosoft.vmf.core.codegen.ProtobufMetadata;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.Property;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.Type;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.ValueType;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Prepares snapshot metadata with fully resolved, concrete property bindings for Python. */
final class PythonSnapshotRenderModel {
    private final List<Map<String, Object>> registrations;
    private final List<Map<String, String>> aliases;

    PythonSnapshotRenderModel(PythonRenderModel source, List<Type> types, Set<String> polymorphic) {
        List<Type> concrete = types.stream().filter(type -> !type.isInterfaceOnly()).collect(Collectors.toList());
        registrations = concrete.stream()
                .map(type -> prepareType(source, type, polymorphic.contains(type.getName())))
                .collect(Collectors.toUnmodifiableList());
        aliases = concrete.stream().filter(type -> !type.getWireTypeName("json").equals(type.getQualifiedName()))
                .map(type -> Map.of("name", PythonNames.quoted(type.getWireTypeName("json")),
                        "target", PythonNames.quoted(type.getQualifiedName())))
                .collect(Collectors.toUnmodifiableList());
    }

    List<Map<String, Object>> getRegistrations() {
        return registrations;
    }

    List<Map<String, String>> getAliases() {
        return aliases;
    }

    private static Map<String, Object> prepareType(PythonRenderModel source, Type type, boolean writeType) {
        List<Map<String, String>> properties = type.getEffectiveProperties().stream()
                .filter(property -> property.getKind() != Property.Kind.CONTAINER)
                .map(property -> prepareProperty(source, type, property))
                .collect(Collectors.toUnmodifiableList());
        return Map.of(
                "name", source.typeName(type),
                "protobuf", protobuf(type.getAnnotations()),
                "wireName", PythonNames.quoted(type.getQualifiedName()),
                "writeType", writeType ? "True" : "False",
                "properties", properties,
                "immutable", type.isImmutable(),
                "equality", PythonNames.quoted(PythonRenderModel.equalityModeName(type)));
    }

    private static String protobuf(List<ResolvedModel.MetadataAnnotation> annotations) {
        return ProtobufMetadata.from(annotations).map(plan -> {
            String table = plan.enumNumbers.isEmpty() ? "" : plan.enumNumbers.entrySet().stream()
                    .map(e -> "(" + PythonNames.quoted(e.getKey()) + ", " + e.getValue() + ")")
                    .collect(Collectors.joining(", ", ", (", ",)"));
            return ", protobuf=vmf.ProtobufMetadata(" + plan.number + ", "
                    + PythonNames.quoted(plan.signature) + table + ")";
        }).orElse("");
    }

    private static Map<String, String> prepareProperty(PythonRenderModel source, Type type, Property property) {
        String member = PythonRenderModel.propertyName(type, property);
        ValueType value = property.getValueType();
        StringBuilder data = new StringBuilder();
        data.append("name=").append(PythonNames.quoted(property.getName()))
                .append(", member_name=").append(PythonNames.quoted(member));
        if (property.getKind() == Property.Kind.MAP) {
            data.append(", key_type=\"").append(scalarKind(property.getKeyType()))
                    .append("\", scalar_type=\"").append(scalarKind(value))
                    .append("\", nullable=True");
        } else if (property.getKind() == Property.Kind.SCALAR) {
            data.append(", ").append(source.scalarData(property));
            if (property.isIdProperty()) {
                data.append(", id_property=True");
            }
        } else {
            data.append(", model_type=lambda: ").append(source.runtimeTypeName(value));
            if (property.getKind() == Property.Kind.REFERENCE && !property.getOppositeName().isEmpty()) {
                data.append(", opposite=").append(PythonNames.quoted(property.getOppositeName()));
            }
            if (property.getEntryKey().filter(ResolvedModel.EntryKey::usesIdentity).isPresent()) {
                data.append(", keyed_by_reference=True");
            }
        }
        if (PythonCapabilities.hasCollectionDefault(property)) {
            data.append(", has_default=True");
        }
        if (property.isIgnoredForEquals()) {
            data.append(", ignored_for_equals=True");
        }
        String edit = property.getKind() == Property.Kind.MAP ? "put" : property.isCollection() ? "add" : "set";
        return Map.of(
                "wireName", PythonNames.quoted(property.getWireName("json")),
                "kind", propertyKind(property),
                "data", data + protobuf(property.getAnnotations()),
                "getter", "get=lambda owner: owner." + member,
                "mutator", type.isImmutable() ? edit + "=vmf.reject_edit" : prepareMutator(property, member));
    }

    private static String scalarKind(ValueType value) {
        return value.getKind().name().toLowerCase(Locale.ROOT);
    }

    private static String propertyKind(Property property) {
        switch (property.getKind()) {
            case SCALAR:
                if (!property.isCollection()) {
                    return "scalar";
                }
                return property.isOrdered() ? "scalarList" : "scalarSet";
            case MAP:
                return "scalarMap";
            case CONTAINMENT:
                if (!property.isCollection()) {
                    return "containment";
                }
                return property.isOrdered() ? "containmentList" : "containmentSet";
            case REFERENCE:
                if (!property.isCollection()) {
                    return "reference";
                }
                return property.isOrdered() ? "referenceList" : "referenceSet";
            default:
                throw new IllegalStateException("Unsupported snapshot property " + property.getKind());
        }
    }

    private static String prepareMutator(Property property, String member) {
        if (property.getKind() == Property.Kind.MAP) {
            return "put=lambda owner, key, value: owner." + member + ".put(key, value)";
        }
        if (property.isCollection()) {
            return "add=lambda owner, value: owner." + member + ".add(value)";
        }
        return "set=lambda owner, value: setattr(owner, " + PythonNames.quoted(member) + ", value)";
    }
}
