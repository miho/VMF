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

import eu.mihosoft.vmf.GenerationOptions;
import eu.mihosoft.vmf.core.codegen.ProtobufWirePlan;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.MetadataAnnotation;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.Type;
import eu.mihosoft.vmf.core.io.ResourceSet;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

import static eu.mihosoft.vmf.core.codegen.ProtobufCapabilities.*;
import static eu.mihosoft.vmf.core.codegen.ProtobufWirePlan.snake;

/** Emits proto3 declarations directly from the locked plan. */
public final class ProtobufGenerator {
    private final ProtobufWirePlan plan;
    private final String namespace;

    private ProtobufGenerator(ProtobufWirePlan plan, String namespace) {
        this.plan = plan;
        this.namespace = namespace;
    }

    public static void generate(ResourceSet output, ProtobufWirePlan plan, GenerationOptions options) throws IOException {
        String pkg = qualified(Objects.requireNonNullElse(options.protoPackage(), plan.model().getNamespace()));
        String schema = new ProtobufGenerator(plan, pkg).render(options);
        String support;
        var resource = ProtobufGenerator.class.getResource("wire.proto");
        if (resource == null) throw new IOException("Missing vmf/wire.proto resource");
        // A Gradle daemon can outlive a snapshot JAR replaced at the same local Maven URL.
        var connection = resource.openConnection();
        connection.setUseCaches(false);
        try (var stream = connection.getInputStream()) {
            support = new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
        write(output, pkg.replace('.', '/') + "/model.proto", schema);
        write(output, "vmf/wire.proto", support);
    }

    private static String qualified(String value) {
        if (!value.matches("[A-Za-z_][A-Za-z_0-9]*(\\.[A-Za-z_][A-Za-z_0-9]*)*"))
            throw new IllegalArgumentException("Invalid Protobuf package or namespace " + value);
        return value;
    }

    private static void write(ResourceSet output, String path, String content) throws IOException {
        try (var resource = output.open(path)) {
            var writer = resource.open();
            writer.print(content);
            if (writer.checkError()) throw new IOException("Cannot write " + path);
        }
    }

    private String render(GenerationOptions options) {
        var body = new StringBuilder();
        for (var entry : plan.enums().entrySet()) {
            String name = entry.getKey();
            body.append("\nenum ").append(name).append(" {\n");
            reserve(body, "enum." + name);
            body.append("  ").append(enumValue(name, "UNSPECIFIED")).append(" = 0;\n");
            entry.getValue().forEach((symbol, number) -> body.append("  ").append(enumValue(name, symbol))
                    .append(" = ").append(number).append(";\n"));
            body.append("}\n");
        }
        for (var type : plan.model().getTypes().stream().sorted(Comparator.comparing(Type::getName))
                .collect(Collectors.toList())) {
            if (!type.isInterfaceOnly()) message(body, type);
            var variants = plan.variants().get(type.getName());
            if (variants != null) {
                body.append("\nmessage ").append(plan.name(type)).append("Variant {\n  reserved 2040 to 2047;\n");
                reserve(body, "type");
                body.append("  oneof value {\n");
                variants.stream().sorted(Comparator.comparingInt(t -> plan.typeId(t.getName())))
                        .forEach(t -> body.append("    .").append(namespace).append('.').append(plan.name(t))
                                .append(' ').append(snake(plan.name(t))).append(" = ")
                                .append(plan.typeId(t.getName())).append(";\n"));
                body.append("  }\n}\n");
            }
        }
        var schema = new StringBuilder("syntax = \"proto3\";\n\npackage ").append(namespace).append(";\n");
        if (body.indexOf(".vmf.Value") >= 0 || body.indexOf(".vmf.Nullable") >= 0)
            schema.append("import \"vmf/wire.proto\";\n");
        String cs = Arrays.stream(namespace.split("\\.")).map(n -> Character.toUpperCase(n.charAt(0)) + n.substring(1))
                .collect(Collectors.joining(".")) + ".Proto";
        schema.append("option java_multiple_files = true;\noption java_package = \"")
                .append(qualified(Objects.requireNonNullElse(options.javaPackage(), namespace + ".proto")))
                .append("\";\noption csharp_namespace = \"")
                .append(qualified(Objects.requireNonNullElse(options.csharpNamespace(), cs))).append("\";\n");
        if (options.goPackage() != null) {
            if (!options.goPackage().matches("[A-Za-z0-9._/-]+(;[A-Za-z_][A-Za-z_0-9]*)?"))
                throw new IllegalArgumentException("Invalid go_package");
            schema.append("option go_package = \"").append(options.goPackage()).append("\";\n");
        }
        return schema.append(body).toString();
    }

    private void reserve(StringBuilder out, String scope) {
        for (int tag : plan.lock().retired(scope)) out.append("  reserved ").append(tag).append(";\n");
    }

    private static void doc(StringBuilder out, List<MetadataAnnotation> annotations, String indent) {
        for (var a : annotations) {
            if (a.getKey().equals("vmf:type:doc") || a.getKey().equals("vmf:property:doc"))
                a.getValue().lines().forEach(line -> out.append(indent).append("// ").append(line).append('\n'));
        }
    }

    private void message(StringBuilder out, Type type) {
        String owner = type.getName();
        var fields = plan.fields(owner);
        boolean ids = plan.synthetic(owner);
        boolean clears = fields.stream().anyMatch(f -> f.clearable);
        out.append('\n');
        doc(out, type.getAnnotations(), "");
        out.append("message ").append(plan.name(type)).append(" {\n");
        out.append("  reserved 2040 to ").append(type.isImmutable() ? 2044 : ids ? 2045 : clears ? 2046 : 2047).append(";\n");
        if (ids && !clears) out.append("  reserved 2047;\n");
        reserve(out, "field." + owner);
        for (var f : fields) {
            String wire = protoType(f.value);
            if (f.key != null) {
                String entry = nestedName(f);
                out.append("  message ").append(entry).append(" {\n    ").append(single(f.key))
                        .append(" key = 1;\n    ").append(single(f.value)).append(" value = 2;\n  }\n");
                wire = entry;
            } else if (f.shape.equals("nullable")) {
                if (wire.startsWith(".")) {
                    wire = nestedName(f);
                    out.append("  message ").append(wire).append(" { ").append(single(f.value))
                            .append(" value = 1; }\n");
                } else wire = ".vmf.Nullable" + Character.toUpperCase(wire.charAt(0)) + wire.substring(1);
            }
            doc(out, f.property.getAnnotations(), "  ");
            f.property.getDefaultExpression().ifPresent(s -> out.append("  // VMF default: ")
                    .append(s.replaceAll("\\R", " ")).append('\n'));
            out.append("  ").append(f.property.isCollection() ? "repeated " + wire : single(f.value))
                    .append(' ').append(f.name).append(" = ").append(plan.tag(owner, f)).append(";\n");
        }
        if (type.isImmutable()) out.append("  // An alias contains only _vmf_ref. Its target carries _vmf_id.\n")
                .append("  optional string _vmf_ref = 2045;\n");
        if (ids) out.append("  optional string _vmf_id = 2046;\n");
        if (clears) out.append("  repeated uint32 _vmf_cleared = 2047;\n");
        out.append("}\n");
    }

    private String single(String value) {
        String type = protoType(value);
        return type.startsWith(".") && !value.startsWith("enum:") ? type : "optional " + type;
    }

    private String protoType(String value) {
        int sep = value.indexOf(':');
        String kind = sep < 0 ? value : value.substring(0, sep);
        String target = value.substring(sep + 1);
        switch (kind) {
            case "boolean": return "bool";
            case "int8": case "int16": return "sint32";
            case "int32": case "int64": return kind;
            case "char": return "uint32";
            case "float32": return "float";
            case "float64": return "double";
            case "string": case "uuid": case "ref": return "string";
            case "value": case "external": return ".vmf.Value";
            case "enum": return "." + namespace + "." + target;
            case "msg": case "var":
                return "." + namespace + "." + plan.name(plan.model().findType(target).orElseThrow())
                        + (kind.equals("var") ? "Variant" : "");
            default: throw new IllegalArgumentException("Unknown wire kind " + value);
        }
    }
}
