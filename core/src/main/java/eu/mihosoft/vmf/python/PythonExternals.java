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
import eu.mihosoft.vmf.core.codegen.ResolvedModel.ValueType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Maps external types to Python: {@code java.util.UUID} to {@code str}, {@code java.lang.Object} to
 * {@code Any}, a union of string literals to an exported {@code TypeAlias = Literal[...]} named after
 * the stub, and any other mapped type to its name, imported under {@code if TYPE_CHECKING:} when the stub
 * names a module.
 */
final class PythonExternals {
    /** How one external type appears in the generated module. */
    static final class Mapping {
        private final String key;
        private final String typeName;
        private final List<String> literals;
        private final String scalarType;
        private final String enumOptCheck;
        private final String enumReqCheck;

        private Mapping(String key, String typeName, List<String> literals, String scalarType,
                        String enumOptCheck, String enumReqCheck) {
            this.key = key;
            this.typeName = typeName;
            this.literals = literals;
            this.scalarType = scalarType;
            this.enumOptCheck = enumOptCheck;
            this.enumReqCheck = enumReqCheck;
        }

        /** The member name in {@code ModelBindings.externals}: the simple name of the stub. */
        String getKey() { return key; }

        /** The Python static type annotation of a value. */
        String getTypeName() { return typeName; }

        /** The literals of an enum-like union, or null. */
        List<String> getLiterals() { return literals; }

        /** The scalar type of the snapshot registry: string, uuid, object or external. */
        String getScalarType() { return scalarType; }

        /** Module-level nullable enum checker helper name, or null. */
        String getEnumOptCheck() { return enumOptCheck; }

        /** Module-level non-null enum checker helper name, or null. */
        String getEnumReqCheck() { return enumReqCheck; }

        /** True if documents need a codec from the installed bindings. */
        boolean needsCodec() { return scalarType.equals("external"); }
    }

    private final ResolvedModel model;
    private final Set<String> emittedNames;
    private final Map<String, Mapping> mappings = new LinkedHashMap<>();
    private final Map<String, String> imports = new LinkedHashMap<>();
    private final List<String> declarations = new ArrayList<>();

    /** Reserves the names of aliases and imports in {@code emittedNames}, which holds the generated declarations. */
    PythonExternals(ResolvedModel model, Set<String> emittedNames) {
        this.model = model;
        this.emittedNames = emittedNames;
    }

    Mapping mapping(ValueType type) {
        return mappings.computeIfAbsent(type.getExternalType(), this::resolve);
    }

    /** The {@code from <module> import <Name>} lines for external types (emitted under {@code if TYPE_CHECKING:}). */
    List<String> getImports() {
        var result = new ArrayList<String>();
        imports.forEach((module, names) -> result.add("from " + module + " import " + names));
        return result;
    }

    /** The {@code TypeAlias = Literal[...]} and enum validator declarations of literal unions. */
    List<String> getAliases() {
        return List.copyOf(declarations);
    }

    private Mapping resolve(String source) {
        if (source.equals(PythonCapabilities.UUID)) {
            return new Mapping(simpleName(source), "str", null, "uuid", null, null);
        }
        if (PythonCapabilities.isUnboundObject(model, source)) {
            return new Mapping(simpleName(source), "_vmf_typing.Any", null, "object", null, null);
        }
        String key = simpleName(source);
        String text = PythonCapabilities.mapping(model, source).orElseThrow(() -> invalid(source,
                "needs one " + PythonCapabilities.EXTERNAL_TYPE_ANNOTATION));
        var literals = PythonCapabilities.literals(model, source);
        if (literals.isPresent()) {
            String alias = reserve(key, source);
            String joined = literals.get().stream().map(PythonNames::quoted).collect(Collectors.joining(", "));
            String tuple = PythonNames.tupleLiteral(literals.get().stream()
                    .map(PythonNames::quoted).collect(Collectors.toList()));
            String optCheck = "_VMF_ENUM_" + alias + "_OPT";
            String reqCheck = "_VMF_ENUM_" + alias + "_REQ";
            declarations.add(alias + ": _vmf_typing.TypeAlias = _vmf_typing.Literal[" + joined + "]");
            declarations.add(optCheck + " = vmf.check_enum(" + tuple + ", True)");
            declarations.add(reqCheck + " = vmf.check_enum(" + tuple + ", False)");
            declarations.add("");
            return new Mapping(key, alias, literals.get(), "string", optCheck, reqCheck);
        }
        if (!PythonCapabilities.isTypeName(text)) {
            throw invalid(source, "maps to '" + text + "', which is not a Python type name or literal union");
        }
        var modules = model.externalAnnotations(source).stream()
                .filter(annotation -> annotation.getKey().equals(PythonCapabilities.EXTERNAL_MODULE_ANNOTATION))
                .map(annotation -> annotation.getValue().trim()).toArray(String[]::new);
        if (modules.length == 0) {
            String root = text.contains(".") ? text.substring(0, text.indexOf('.')) : text;
            if (emittedNames.contains(root)) {
                throw invalid(source, "maps to the global type " + text + ", which a generated declaration hides");
            }
            return new Mapping(key, text, null, "external", null, null);
        }
        String alias = importName(text, modules[0], source);
        return new Mapping(key, alias, null, "external", null, null);
    }

    /** Imports the type once per module; a name taken by another declaration is imported under an alias. */
    private String importName(String name, String module, String source) {
        String existing = imports.get(module);
        if (existing != null) {
            for (String entry : existing.split(", ")) {
                String[] parts = entry.split(" as ");
                if (parts[0].equals(name)) {
                    return parts[parts.length - 1];
                }
            }
        }
        String alias = emittedNames.contains(name) ? reserve("Host" + name, source) : reserve(name, source);
        String entry = alias.equals(name) ? name : name + " as " + alias;
        imports.merge(module, entry, (left, right) -> left + ", " + right);
        return alias;
    }

    private String reserve(String name, String source) {
        String candidate = name;
        for (int index = 2; !emittedNames.add(candidate); index++) {
            candidate = name + index;
            if (index > 100) {
                throw invalid(source, "has no free Python name");
            }
        }
        return candidate;
    }

    private static String simpleName(String source) {
        return source.substring(source.lastIndexOf('.') + 1);
    }

    private static IllegalArgumentException invalid(String source, String reason) {
        return new IllegalArgumentException("Cannot generate Python for the external type " + source + ": " + reason);
    }
}
