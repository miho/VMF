/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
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
package eu.mihosoft.vmf.core;

import java.util.HashSet;
import java.util.Set;
import java.util.StringJoiner;

/** Renders descriptors from the effective properties in VMF reflection order. */
@SuppressWarnings("deprecation")
final class JavaPropertyDescriptors {
    private static final String PROPERTY = "eu.mihosoft.vmf.runtime.core.ModelProperty";

    private final String holder;

    JavaPropertyDescriptors(Model model) {
        // An inherited member type also shadows model and parameter names on descendants.
        Set<String> reserved = new HashSet<>();
        for (ModelType type : model.getTypes()) {
            reserved.add(type.getTypeName());
            reserved.addAll(type.genericTypes().parameterNames());
        }
        String candidate = reserved.contains("Properties") ? "VmfProperties" : "Properties";
        while (reserved.contains(candidate)) candidate = "_" + candidate;
        holder = candidate;
    }

    String render(ModelType type, boolean view) {
        var properties = type.getImplementation().getProperties();
        if (properties.isEmpty()) return "";
        var result = new StringBuilder("  /** Unbound property descriptors in reflection order. */\n")
                .append("  final class ").append(holder).append(" {\n")
                .append("    private ").append(holder).append("() {}\n");
        Set<String> used = new HashSet<>();
        // A field named after the enclosing interface shadows its getter/setter method references.
        used.add(view ? type.getReadOnlyInterface().getTypeName() : type.getTypeName());
        for (Prop property : properties) {
            String name = property.getJavaVariableName();
            while (!used.add(name)) {
                name = "_" + name;
            }
            append(result, type, property, name, view);
        }
        return result.append("  }\n").toString();
    }

    private static void append(StringBuilder out, ModelType type, Prop p, String name, boolean view) {
        String raw = view ? type.getReadOnlyInterface().getTypeName() : type.getTypeName();
        String owner = raw + type.getTypeArguments();
        String value = p.getTypeNameForInterface();
        String element = p.isManagedValues() ? p.getConstrainedElementType() : p.getElementTypeName();
        if (p.getPropType() == PropType.PRIMITIVE) {
            value = "java.lang." + ModelType.primitiveToBoxedType(value);
        } else if (view && p.isCollectionType()) {
            element = p.getReadOnlyElementTypeName();
            value = p.isReferenceSet() ? p.getReadOnlyReferenceCollectionType()
                    : VMFEngineProperties.VCOLL_PKG + ".VList<" + element + ">";
        } else if (view && p.getType() != null) {
            value = p.getType().getReadOnlyInterface().getFullTypeName();
        }

        String descriptor = PROPERTY;
        String arguments = owner + ", " + value;
        String access = owner + "::" + p.getGetterPrefix() + p.getNameWithUpperCase();
        if (!type.isImmutable()) {
            if (p.isMapType()) {
                descriptor += ".Entries";
                arguments = owner + ", " + p.getMapKeyTypeName() + ", " + p.getMapValueTypeName();
            } else if (p.isCollectionType() || p.isManagedValues()) {
                descriptor += ".Elements";
                arguments = owner + ", " + element + ", " + value;
            } else if (view || p.isReadOnly() || p.isGetterOnly() && type.isInterfaceOnly()) {
                descriptor += ".Value";
            } else {
                descriptor += ".Writable";
                access += ", " + owner + "::set" + p.getNameWithUpperCase();
            }
        }

        String id = p.getDeclarationId();
        String member = descriptor + "<" + arguments + "> " + name;
        String create = "new " + descriptor + "<>(" + raw + ".class, \"" + id + "\", " + access;
        if (type.getTypeArguments().isEmpty()) {
            out.append("    public static final ").append(member).append(" = ").append(create).append(");\n");
        } else {
            // Static fields cannot use the enclosing interface's open type variables.
            // Class tokens preserve those arguments when observing a heterogeneous tree.
            var parameters = new StringJoiner(", ");
            var tokens = new StringBuilder();
            int index = 0;
            for (String variable : type.genericTypes().parameterNames()) {
                String token = "arg" + index++;
                parameters.add("java.lang.Class<" + variable + "> " + token);
                tokens.append(", ").append(token);
            }
            out.append("    public static ").append(view ? type.getReadOnlyTypeParameters() : type.getTypeParameters())
                    .append(' ').append(member).append('(').append(parameters).append(") {\n")
                    .append("      return ").append(create).append(tokens).append(");\n    }\n");
        }
    }
}
