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
import eu.mihosoft.vmf.core.codegen.ResolvedModel.Property;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.Type;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.ValueType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Prepares native Python 3.10+ declarations from the analyzed VMF model. */
final class PythonRenderModel {
    private static final String READ_ONLY_PREFIX = "ReadOnly";

    private final ResolvedModel model;
    private final String outputPath;
    private final Map<String, String> typeNames = new LinkedHashMap<>();
    private final Map<String, Map<String, String>> typeVarNames = new LinkedHashMap<>();
    private final List<String> typeVarDeclarations = new ArrayList<>();
    private final List<Map<String, Object>> types;
    private final List<Map<String, String>> supertypeDeclarations = new ArrayList<>();
    private final List<Map<String, Object>> readOnlyTypes;
    private final List<String> modelTypes;
    private final PythonSnapshotRenderModel snapshots;
    /** Getter-only properties of interface-only types that each subtype declares with its own storage. */
    private final Map<String, Set<String>> abstractSlots = new HashMap<>();
    /** The properties whose storage/accessors a class declares or inherits from its primary base. */
    private final Map<String, Set<String>> storage = new HashMap<>();
    /** C3 MRO of each emitted Python class (keyed by model type simple name). */
    private final Map<String, List<String>> pythonMros = new HashMap<>();
    /** Direct Python base class model names selected for each class. */
    private final Map<String, List<String>> pythonBases = new HashMap<>();
    /** Order index of each model type in the emitted file (for quoting forward refs in base subscripts). */
    private final Map<String, Integer> emitOrder = new HashMap<>();
    /** The type currently being prepared. */
    private Type preparing;
    /** External types: UUID, untyped values, literal unions and host types with their imports. */
    private final PythonExternals externals;
    /** Delegated methods and construction hooks. */
    private final PythonBehaviorRenderModel behaviors;
    /** Bound defaults by declaring type and Python member name: Python return type annotation. */
    private final Map<String, Map<String, String>> boundDefaults = new TreeMap<>();
    /** External types whose document codec the bindings supply, by member name. */
    private final Map<String, String> codecs = new TreeMap<>();
    private final Set<String> emittedNames;
    private final List<String> behaviorDeclarations;
    private final List<String> behaviorProtocols;

    PythonRenderModel(ResolvedModel model) {
        this.model = model;
        outputPath = Arrays.stream(model.getNamespace().split("\\.", -1))
                .map(part -> PythonNames.namespacePart(part, model.getNamespace()))
                .collect(Collectors.joining("/")) + "/model.py";

        emittedNames = new HashSet<>(PythonNames.RESERVED_TOP_LEVEL);
        for (Type type : model.getTypes()) {
            String emitted = PythonNames.typeIdentifier(type.getName(), type.getQualifiedName());
            if (!emittedNames.add(emitted)) {
                throw PythonNames.invalidName(type.getQualifiedName(), emitted, "conflicts with another Python declaration");
            }
            typeNames.put(type.getName(), emitted);
        }
        for (Type type : model.getTypes()) {
            String view = READ_ONLY_PREFIX + typeNames.get(type.getName());
            if (!type.isImmutable() && !emittedNames.add(view)) {
                throw PythonNames.invalidName(type.getQualifiedName(), view,
                        "conflicts with the read-only view of another type");
            }
        }

        behaviors = new PythonBehaviorRenderModel(model, this, emittedNames);
        externals = new PythonExternals(model, emittedNames);

        List<Type> ordered = parentFirst(model);
        for (int i = 0; i < ordered.size(); i++) {
            emitOrder.put(ordered.get(i).getName(), i);
        }

        // Prepare unique TypeVar declarations for generic model types.
        for (Type type : ordered) {
            if (!type.getTypeParameters().isEmpty()) {
                Map<String, String> vars = new LinkedHashMap<>();
                for (var param : type.getTypeParameters()) {
                    String paramName = PythonNames.typeIdentifier(param.getName(), type.getQualifiedName());
                    String varName = "_T_" + typeNames.get(type.getName()) + "_" + paramName;
                    vars.put(param.getName(), varName);
                    typeVarDeclarations.add(typeVarDeclaration(varName, param));
                }
                typeVarNames.put(type.getName(), vars);
            }
        }

        for (Type type : ordered) {
            prepareInheritance(type);
            prepareStorage(type);
        }

        types = ordered.stream().map(this::prepareType).collect(Collectors.toUnmodifiableList());
        readOnlyTypes = ordered.stream().filter(type -> !type.isImmutable()).map(this::prepareReadOnly)
                .collect(Collectors.toUnmodifiableList());
        modelTypes = ordered.stream().map(this::modelMetadata).collect(Collectors.toUnmodifiableList());
        snapshots = new PythonSnapshotRenderModel(this, ordered, model.polymorphicWireTypeNames());
        behaviorDeclarations = behaviors.getDeclarations(ordered);
        behaviorProtocols = behaviors.getProtocols();
    }

    /** Computes C3-valid Python base classes for {@code type} and records any non-MRO supertypes for registration. */
    private void prepareInheritance(Type type) {
        List<String> candidates = new ArrayList<>();
        ValueType primary = primarySupertype(type);
        if (primary != null) {
            candidates.add(primary.getModelType());
        }
        for (ValueType application : type.getSuperTypeApplications()) {
            String parent = application.getModelType();
            if (!candidates.contains(parent)) {
                candidates.add(parent);
            }
        }
        // Build maximal C3-compatible direct base list, skipping ancestors already implied by earlier bases.
        List<String> selected = new ArrayList<>();
        for (String candidate : candidates) {
            boolean alreadyIncluded = selected.stream()
                    .anyMatch(chosen -> pythonMros.get(chosen).contains(candidate));
            if (alreadyIncluded) {
                continue;
            }
            List<String> trial = new ArrayList<>(selected);
            trial.add(candidate);
            if (PythonNames.c3Linearize(type.getName(), trial, pythonMros).isPresent()) {
                selected = trial;
            }
        }
        List<String> mro = PythonNames.c3Linearize(type.getName(), selected, pythonMros)
                .orElse(List.of(type.getName()));
        pythonBases.put(type.getName(), List.copyOf(selected));
        pythonMros.put(type.getName(), mro);

        Set<String> allSupertypes = supertypeClosure(type.getName());
        Set<String> missing = new LinkedHashSet<>(allSupertypes);
        missing.removeAll(mro);
        if (!missing.isEmpty()) {
            List<String> extras = missing.stream().map(typeNames::get).collect(Collectors.toList());
            supertypeDeclarations.add(Map.of(
                    "type", typeNames.get(type.getName()),
                    "supertypes", PythonNames.tupleLiteral(extras)));
        }
    }

    boolean needsBindings() {
        return !codecs.isEmpty() || !boundDefaults.isEmpty() || !behaviors.getBindings().isEmpty();
    }

    List<String> getExternalImports() {
        return externals.getImports();
    }

    List<String> getExternalAliases() {
        return externals.getAliases();
    }

    List<String> getTypeVarDeclarations() {
        return List.copyOf(typeVarDeclarations);
    }

    List<String> getBehaviorProtocols() {
        return behaviorProtocols;
    }

    List<String> getBehaviorDeclarations() {
        return behaviorDeclarations;
    }

    Map<String, Object> getBindings() {
        if (!needsBindings()) {
            return Map.of();
        }
        List<String> protocolBlocks = new ArrayList<>();
        List<String> topMembers = new ArrayList<>();
        List<String> required = new ArrayList<>();
        if (!codecs.isEmpty()) {
            var lines = new ArrayList<String>();
            lines.add("class _VmfExternalBindings(_vmf_typing.Protocol):");
            codecs.forEach((key, type) -> {
                lines.add("    " + key + ": vmf.ExternalCodec[" + type + "]");
                required.add("externals." + key);
            });
            protocolBlocks.add(String.join("\n", lines));
            topMembers.add("    externals: _VmfExternalBindings");
        }
        if (!boundDefaults.isEmpty()) {
            var rootLines = new ArrayList<String>();
            rootLines.add("class _VmfDefaultBindings(_vmf_typing.Protocol):");
            boundDefaults.forEach((owner, properties) -> {
                String ownerProto = "_VmfDefaultBindings_" + owner;
                var ownerLines = new ArrayList<String>();
                ownerLines.add("class " + ownerProto + "(_vmf_typing.Protocol):");
                properties.forEach((propMember, type) -> {
                    ownerLines.add("    " + propMember + ": _vmf_typing.Callable[[], " + type + "]");
                    required.add("defaults." + owner + "." + propMember);
                });
                protocolBlocks.add(String.join("\n", ownerLines));
                rootLines.add("    " + owner + ": " + ownerProto);
            });
            protocolBlocks.add(String.join("\n", rootLines));
            topMembers.add("    defaults: _VmfDefaultBindings");
        }
        var behaviorBindings = behaviors.getBindings();
        if (!behaviorBindings.isEmpty()) {
            var lines = new ArrayList<String>();
            lines.add("class _VmfBehaviorBindings(_vmf_typing.Protocol):");
            behaviorBindings.forEach((owner, type) -> {
                lines.add("    " + owner + ": " + type);
                required.add("behaviors." + owner);
            });
            protocolBlocks.add(String.join("\n", lines));
            topMembers.add("    behaviors: _VmfBehaviorBindings");
        }
        String reqTuple = PythonNames.tupleLiteral(required.stream()
                .map(PythonNames::quoted).collect(Collectors.toList()));
        return Map.of(
                "protocols", List.copyOf(protocolBlocks),
                "members", List.copyOf(topMembers),
                "slot", "_vmf_bindings: vmf.ModelBindingSlot[_vmf_typing.Any] = vmf.ModelBindingSlot("
                        + PythonNames.quoted(model.getNamespace()) + ", " + reqTuple + ")",
                "factories", behaviors.getFactories());
    }

    private static List<Type> parentFirst(ResolvedModel model) {
        List<Type> ordered = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        model.getTypes().stream().sorted(Comparator.comparing(Type::getName))
                .forEach(type -> appendType(model, type, visited, ordered));
        return ordered;
    }

    private static void appendType(ResolvedModel model, Type type, Set<String> visited, List<Type> ordered) {
        if (visited.add(type.getName())) {
            for (String parent : type.getSuperTypes()) {
                appendType(model, model.findType(parent).orElseThrow(), visited, ordered);
            }
            ordered.add(type);
        }
    }

    String getOutputPath() {
        return outputPath;
    }

    List<Map<String, Object>> getTypes() {
        return types;
    }

    PythonSnapshotRenderModel getSnapshots() {
        return snapshots;
    }

    List<Map<String, Object>> getReadOnlyTypes() {
        return readOnlyTypes;
    }

    List<String> getModelTypes() {
        return modelTypes;
    }

    List<Map<String, String>> getSupertypeDeclarations() {
        return supertypeDeclarations;
    }

    Type primaryType(Type type) {
        ValueType primary = primarySupertype(type);
        return primary == null ? null : model.findType(primary.getModelType()).orElseThrow();
    }

    private void prepareStorage(Type type) {
        Type base = primaryType(type);
        Set<String> inherited = base == null ? Set.of() : storage.get(base.getName());
        Set<String> abstracted = new HashSet<>();
        Set<String> stored = new HashSet<>(inherited);
        if (!type.isGetterOnlyTrait()) {
            for (Property property : type.getEffectiveProperties()) {
                if (inherited.contains(property.getName())) {
                    continue;
                }
                if (type.isInterfaceOnly() && !type.isImmutable()
                        && (property.isGetterOnly() && redeclaredWithOtherStorage(type, property)
                            || mergedWithOtherStorage(type, property))) {
                    abstracted.add(property.getName());
                } else {
                    stored.add(property.getName());
                }
            }
        } else {
            stored.clear();
        }
        abstractSlots.put(type.getName(), abstracted);
        storage.put(type.getName(), stored);
    }

    private boolean redeclaredWithOtherStorage(Type owner, Property property) {
        for (Type candidate : model.getTypes()) {
            if (candidate == owner || !isSubtype(candidate, owner.getName())) {
                continue;
            }
            for (Property declared : candidate.getProperties()) {
                if (declared.getName().equals(property.getName()) && !sameStorage(declared, property)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean mergedWithOtherStorage(Type owner, Property property) {
        if (property.getValueType().getKind() == ValueType.Kind.PARAMETER) {
            return false;
        }
        for (Type candidate : model.getTypes()) {
            if (candidate == owner || !isSubtype(candidate, owner.getName())) {
                continue;
            }
            Optional<Property> merged = effectiveProperty(candidate, property.getName());
            if (merged.isPresent() && !sameStorage(merged.get(), property)) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameStorage(Property first, Property second) {
        return first.getKind() == second.getKind() && first.isCollection() == second.isCollection()
                && first.isOrdered() == second.isOrdered() && first.isUnique() == second.isUnique()
                && first.allowsNullElements() == second.allowsNullElements()
                && first.getOppositeName().equals(second.getOppositeName())
                && sameValueType(first.getValueType(), second.getValueType());
    }

    private static boolean sameValueType(ValueType first, ValueType second) {
        if (first.getKind() != second.getKind() || first.isPrimitive() != second.isPrimitive()
                || !Objects.equals(first.getModelType(), second.getModelType())
                || !Objects.equals(first.getExternalType(), second.getExternalType())
                || !Objects.equals(first.getParameterName(), second.getParameterName())
                || first.getArguments().size() != second.getArguments().size()) {
            return false;
        }
        for (int i = 0; i < first.getArguments().size(); i++) {
            if (!sameValueType(first.getArguments().get(i), second.getArguments().get(i))) {
                return false;
            }
        }
        return true;
    }

    private Optional<Property> effectiveProperty(Type type, String name) {
        return type.getEffectiveProperties().stream().filter(property -> property.getName().equals(name)).findFirst();
    }

    private ValueType primarySupertype(Type type) {
        List<ValueType> applications = type.getSuperTypeApplications();
        if (type.isGetterOnlyTrait()) {
            return applications.isEmpty() ? null : applications.get(0);
        }
        ValueType firstInterfaceOnly = null;
        for (ValueType application : applications) {
            Type parent = model.findType(application.getModelType()).orElseThrow();
            if (parent.isGetterOnlyTrait()) {
                continue;
            }
            if (type.isImmutable()) {
                if (parent.isImmutable()) {
                    return application;
                }
            } else if (!parent.isInterfaceOnly()) {
                return application;
            } else if (firstInterfaceOnly == null) {
                firstInterfaceOnly = application;
            }
        }
        return type.isImmutable() ? null : firstInterfaceOnly;
    }

    private Set<String> supertypeClosure(String typeName) {
        Set<String> closure = new LinkedHashSet<>();
        var pending = new java.util.ArrayDeque<>(List.of(typeName));
        while (!pending.isEmpty()) {
            for (String parent : model.findType(pending.removeFirst()).orElseThrow().getSuperTypes()) {
                if (closure.add(parent)) {
                    pending.add(parent);
                }
            }
        }
        return closure;
    }

    private Map<String, Object> prepareType(Type type) {
        preparing = type;
        String name = typeNames.get(type.getName());
        List<String> typeVars = new ArrayList<>();
        for (var param : type.getTypeParameters()) {
            typeVars.add(typeVarNames.get(type.getName()).get(param.getName()));
        }

        Set<String> members = new HashSet<>(PythonNames.RESERVED_MEMBERS);
        for (Property property : type.getEffectiveProperties()) {
            String member = propertyName(type, property);
            if (!members.add(member)) {
                throw PythonNames.invalidName(type.getQualifiedName() + "." + property.getName(), member,
                        "conflicts with another Python member");
            }
        }
        for (Property property : type.getEffectiveProperties()) {
            Optional<String> lookup = lookupName(type, property);
            if (lookup.isPresent() && !members.add(lookup.get())) {
                throw PythonNames.invalidName(type.getQualifiedName() + "." + property.getName(), lookup.get(),
                        "conflicts with another Python member");
            }
        }

        Type base = primaryType(type);
        Set<String> inherited = new HashSet<>();
        if (base != null) {
            if (type.isGetterOnlyTrait()) {
                base.getEffectiveProperties().forEach(property -> inherited.add(property.getName()));
            } else {
                inherited.addAll(storage.get(base.getName()));
            }
        }

        String baseList = formatClassBases(type, typeVars);
        String ownerType = applyTypeArgs(name, typeVars);
        String readOnlyType = applyTypeArgs(READ_ONLY_PREFIX + name, typeVars);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", name);
        result.put("declaration", "class " + name + "(" + baseList + "):");
        result.put("interfaceOnly", type.isInterfaceOnly());
        result.put("atomicEdits", type.isAtomicEditSupported() ? "True" : "False");
        result.put("maintenanceSources", PythonNames.tupleLiteral(type.getMaintenanceSources().stream()
                .map(PythonNames::quoted).collect(Collectors.toList())));
        result.put("hasBase", base != null);
        result.put("readOnlyType", readOnlyType);
        result.put("equalityMode", equalityModeName(type));
        boolean emitEquality = !type.isGetterOnlyTrait()
                && (base == null ? type.isStructuralEquality() : type.getEquality() != base.getEquality());
        result.put("emitEquality", emitEquality);
        result.put("structuralEquality", type.isStructuralEquality());

        List<String> methods = behaviors.methods(type, base, members);

        if (type.isGetterOnlyTrait()) {
            result.put("kind", "trait");
            List<String> traitMembers = new ArrayList<>(traitMembers(type, base, inherited, base != null, readOnlyType));
            traitMembers.addAll(methods);
            result.put("members", traitMembers);
        } else {
            PythonValidationRenderModel.prepare(type, base, result);
            result.put("methods", methods);
            if (type.isImmutable()) {
                result.put("kind", "immutable");
                prepareImmutable(type, base, inherited, result);
            } else {
                result.put("kind", "model");
                prepareMutable(type, base, inherited, ownerType, result);
                result.put("replace", behaviors.replace(type, base));
            }
        }
        return result;
    }

    private String formatClassBases(Type type, List<String> typeVars) {
        Map<String, ValueType> appByName = new LinkedHashMap<>();
        for (ValueType app : type.getSuperTypeApplications()) {
            appByName.put(app.getModelType(), app);
        }
        List<String> bases = new ArrayList<>();
        for (String baseName : pythonBases.get(type.getName())) {
            ValueType app = appByName.get(baseName);
            bases.add(app != null ? baseTypeExpression(type, app) : typeNames.get(baseName));
        }
        if (bases.isEmpty()) {
            bases.add("_vmf_abc.ABC");
        }
        if (!typeVars.isEmpty()) {
            bases.add("_vmf_typing.Generic[" + String.join(", ", typeVars) + "]");
        }
        return String.join(", ", bases);
    }

    /** Formats a runtime base class expression, quoting forward-referenced or TYPE_CHECKING-only type args. */
    private String baseTypeExpression(Type owner, ValueType application) {
        String raw = typeNames.get(application.getModelType());
        if (application.getArguments().isEmpty()) {
            return raw;
        }
        int ownerIndex = emitOrder.getOrDefault(owner.getName(), Integer.MAX_VALUE);
        List<String> args = application.getArguments().stream()
                .map(arg -> runtimeTypeArg(owner, ownerIndex, arg))
                .collect(Collectors.toList());
        return raw + "[" + String.join(", ", args) + "]";
    }

    private String runtimeTypeArg(Type owner, int ownerIndex, ValueType arg) {
        switch (arg.getKind()) {
            case BOOLEAN: return "bool";
            case INT8:
            case INT16:
            case INT32:
            case INT64: return "int";
            case FLOAT32:
            case FLOAT64: return "float";
            case CHAR:
            case STRING: return "str";
            case PARAMETER:
                return typeVarFor(owner, arg.getParameterName());
            case MODEL: {
                String expr = typeName(arg);
                int targetIndex = emitOrder.getOrDefault(arg.getModelType(), Integer.MAX_VALUE);
                if (targetIndex < ownerIndex && arg.getArguments().isEmpty()) {
                    return expr;
                }
                return PythonNames.quoted(expr);
            }
            case EXTERNAL: {
                var mapping = externals.mapping(arg);
                if (mapping.getScalarType().equals("uuid")) {
                    return "str";
                }
                if (mapping.getScalarType().equals("object")) {
                    return "_vmf_typing.Any";
                }
                if (mapping.getLiterals() != null) {
                    return mapping.getTypeName();
                }
                return PythonNames.quoted(mapping.getTypeName());
            }
            default:
                return "_vmf_typing.Any";
        }
    }

    /** Prepares mutable class properties, {@code __init__}, and {@code _vmf_apply_defaults}. */
    private void prepareMutable(Type type, Type base, Set<String> inherited, String ownerType,
                                Map<String, Object> result) {
        Set<String> abstracted = abstractSlots.get(type.getName());
        List<Map<String, Object>> properties = new ArrayList<>();
        for (Property property : type.getEffectiveProperties()) {
            String member = propertyName(type, property);
            if (inherited.contains(property.getName())) {
                Property earlier = effectiveProperty(base, property.getName()).orElseThrow();
                // Re-emit accessor when the subtype narrows or binds the property's type.
                if (sameValueType(earlier.getValueType(), property.getValueType())) {
                    continue;
                }
            }
            if (abstracted.contains(property.getName())) {
                properties.add(memberBlock("@_vmf_builtins.property\n    @_vmf_abc.abstractmethod\n    def " + member + "(self) -> "
                        + valueType(property, false) + ": ..."));
                continue;
            }
            properties.add(prepareMutableMember(ownerType, member, property));
        }
        result.put("properties", List.copyOf(properties));

        if (type.isInterfaceOnly()) {
            result.put("initSignature", "");
            result.put("initBody", List.of());
            result.put("applyDefaults", List.of());
            return;
        }

        // Concrete mutable class: self-contained __init__ with keyword initializers + hook + defaults.
        List<String> params = new ArrayList<>();
        List<String> storageLines = new ArrayList<>();
        List<String> defaultLines = new ArrayList<>();
        List<String> kwargLines = new ArrayList<>();

        storageLines.add("self._vmf_container_link = vmf.ContainmentLink()");
        for (Property property : type.getEffectiveProperties()) {
            String member = propertyName(type, property);
            storageInitLine(ownerType, member, property).ifPresent(storageLines::add);
            defaultStatement(member, property).ifPresent(defaultLines::add);
            if (isInitParameter(property)) {
                params.add(member + ": " + mutableInitParamType(property) + " = vmf.UNSET");
                kwargLines.addAll(kwargAssignLines(member, property));
            }
        }

        List<String> initBody = new ArrayList<>(storageLines);
        initBody.addAll(behaviors.hookStatements(type));
        if (!defaultLines.isEmpty()) {
            initBody.add("self._vmf_apply_defaults()");
        }
        initBody.addAll(kwargLines);

        String sig = params.isEmpty() ? "def __init__(self) -> None:"
                : "def __init__(self, *, " + String.join(", ", params) + ") -> None:";
        result.put("initSignature", sig);
        result.put("initBody", List.copyOf(initBody));
        result.put("applyDefaults", List.copyOf(defaultLines));
    }

    private static boolean isInitParameter(Property property) {
        return property.getKind() != Property.Kind.CONTAINER || !property.getOppositeName().isEmpty();
    }

    private String mutableInitParamType(Property property) {
        if (property.getKind() == Property.Kind.MAP) {
            return "_vmf_collections_abc.Mapping[" + typeName(property.getKeyType()) + ", " + mapValueType(property)
                    + "] | _vmf_collections_abc.Iterable[tuple[" + typeName(property.getKeyType()) + ", " + mapValueType(property) + "]]";
        }
        if (property.isCollection()) {
            return "_vmf_collections_abc.Iterable[" + elementType(property) + "]";
        }
        return valueType(property, false);
    }

    private List<String> kwargAssignLines(String member, Property property) {
        if (property.getKind() == Property.Kind.MAP) {
            return List.of(
                    "if " + member + " is not vmf.UNSET:",
                    "    self." + member + ".clear()",
                    "    self." + member + ".put_all(" + member + ")");
        }
        if (property.isCollection()) {
            if (property.getKind() == Property.Kind.SCALAR) {
                return List.of(
                        "if " + member + " is not vmf.UNSET:",
                        "    self." + member + ".clear()",
                        "    self." + member + ".add_all(" + member + ")");
            }
            return List.of(
                    "if " + member + " is not vmf.UNSET:",
                    "    self." + member + ".clear()",
                    "    for _vmf_item in " + member + ":",
                    "        self." + member + ".add(_vmf_item)");
        }
        return List.of(
                "if " + member + " is not vmf.UNSET:",
                "    self." + member + " = " + member);
    }

    /** Storage field initialization inside a concrete mutable class's {@code __init__}. */
    private Optional<String> storageInitLine(String ownerType, String member, Property property) {
        String modelName = PythonNames.quoted(property.getName());
        ValueType value = property.getValueType();
        String target = typeName(value);
        switch (property.getKind()) {
            case CONTAINER:
                return Optional.empty();
            case CONTAINMENT: {
                String opposite = property.getOppositeName().isEmpty()
                        ? "None" : PythonNames.quoted(property.getOppositeName());
                String link = ownedByRole(property) ? "vmf.containment_link_of"
                        : "lambda _c: _c._vmf_container_link";
                String targetArg = targetTypeKwarg(value);
                if (property.isCollection()) {
                    String kind = property.isOrdered() ? "ContainmentList" : "ContainmentSet";
                    String keyArg = containmentKeyKwarg(property);
                    return Optional.of("self._vmf_col_" + member + ": vmf." + kind + "[" + ownerType + ", " + target
                            + "] = vmf." + kind + "(self, " + modelName + ", " + link + ", " + opposite
                            + keyArg + targetArg + ")");
                }
                return Optional.of("self._vmf_slot_" + property.getName() + ": vmf.ContainmentSlot["
                        + ownerType + ", " + target + "] = vmf.ContainmentSlot(self, " + modelName + ", "
                        + link + ", " + opposite + targetArg + ")");
            }
            case REFERENCE: {
                Optional<Property> slot = scalarSlotOrigin(property);
                if (slot.isPresent()) {
                    if (property.isCollection()) {
                        boolean nullable = slot.get().allowsNullElements();
                        String elem = nullable ? target + " | None" : target;
                        String check = runtimeCollectionCheck(value);
                        return Optional.of("self._vmf_col_" + member + ": vmf.ScalarList[" + elem
                                + "] = vmf.ScalarList(self, " + modelName + ", nullable=" + pyBool(nullable)
                                + (check.isEmpty() ? "" : ", check=" + check) + ")");
                    }
                    return Optional.of("self._vmf_value_" + member + ": " + target + " | None = None");
                }
                String opposite = property.getOppositeName();
                String targetArg = targetTypeKwarg(value);
                if (property.isCollection()) {
                    String oppArg = opposite.isEmpty() ? "None" : PythonNames.quoted(opposite);
                    if (!property.isOrdered()) {
                        return Optional.of("self._vmf_end_" + property.getName() + ": vmf.ReferenceSet[" + target
                                + "] = vmf.ReferenceSet(self, " + modelName + ", " + oppArg + targetArg + ")");
                    }
                    String uniqueArg = opposite.isEmpty() && property.isUnique() ? ", unique=True" : "";
                    return Optional.of("self._vmf_end_" + property.getName() + ": vmf.ReferenceList[" + target
                            + "] = vmf.ReferenceList(self, " + modelName + ", " + oppArg + uniqueArg + targetArg + ")");
                }
                if (opposite.isEmpty()) {
                    return Optional.of("self._vmf_value_" + member + ": " + target + " | None = None");
                }
                return Optional.of("self._vmf_ref_" + property.getName() + ": vmf.ReferenceSlot[" + target
                        + "] = vmf.ReferenceSlot(self, " + modelName + targetArg + ")");
            }
            case SCALAR: {
                if (property.isCollection()) {
                    return Optional.of(scalarCollectionInit(member, modelName, property, target));
                }
                String fieldType = value.isPrimitive() ? target : orNone(target);
                return Optional.of("self._vmf_value_" + member + ": " + fieldType + " = " + zeroValue(property));
            }
            case MAP: {
                String keyCheck = runtimeCollectionCheck(property.getKeyType());
                String valCheck = runtimeCollectionCheck(value);
                String bound = property.getUpperBound() >= 0 ? ", " + property.getUpperBound() : "";
                return Optional.of("self._vmf_col_" + member + ": vmf.ScalarMap[" + typeName(property.getKeyType())
                        + ", " + mapValueType(property) + "] = vmf.ScalarMap(self, " + modelName + bound
                        + (keyCheck.isEmpty() ? "" : ", key_check=" + keyCheck)
                        + (valCheck.isEmpty() ? "" : ", value_check=" + valCheck) + ")");
            }
            default:
                throw new IllegalStateException("Unsupported property kind " + property.getKind());
        }
    }

    private String scalarCollectionInit(String member, String modelName, Property property, String target) {
        String check = runtimeCollectionCheck(property.getValueType());
        String checkKw = check.isEmpty() ? "" : ", check=" + check;
        if (!property.isOrdered()) {
            String bound = property.getUpperBound() >= 0 ? ", " + property.getUpperBound() : "";
            return "self._vmf_col_" + member + ": vmf.ScalarSet[" + target + "] = vmf.ScalarSet(self, "
                    + modelName + bound + checkKw + ")";
        }
        String elemType = property.allowsNullElements() ? orNone(target) : target;
        List<String> kwargs = new ArrayList<>();
        if (property.isUnique()) {
            kwargs.add("unique=True");
        }
        if (!property.allowsNullElements()) {
            if (property.getUpperBound() >= 0) {
                kwargs.add("upper_bound=" + property.getUpperBound());
            }
            kwargs.add("nullable=False");
        }
        if (!check.isEmpty()) {
            kwargs.add("check=" + check);
        }
        String opts = kwargs.isEmpty() ? "" : ", " + String.join(", ", kwargs);
        return "self._vmf_col_" + member + ": vmf.ScalarList[" + elemType + "] = vmf.ScalarList(self, "
                + modelName + opts + ")";
    }

    private String containmentKeyKwarg(Property property) {
        Optional<ResolvedModel.EntryKey> key = property.getEntryKey();
        if (key.isEmpty()) {
            return "";
        }
        String keyModelName = key.get().getPropertyName();
        String keyMember = PythonNames.memberName(keyModelName, property.getName() + " key");
        return ", key=vmf.ContainmentKey(property=" + PythonNames.quoted(keyModelName)
                + ", of=lambda _c: _c." + keyMember
                + ", identity=" + pyBool(key.get().usesIdentity()) + ")";
    }

    private String targetTypeKwarg(ValueType value) {
        if (value.getModelType() == null) {
            return "";
        }
        return ", target_type=lambda: " + runtimeTypeName(value);
    }

    private Optional<String> defaultStatement(String member, Property property) {
        if (PythonCapabilities.hasCollectionDefault(property)) {
            return Optional.of(collectionDefault(member, property));
        }
        if (property.getKind() != Property.Kind.SCALAR || property.isCollection()) {
            return Optional.empty();
        }
        String initial = initialValue(property);
        if (initial.equals(zeroValue(property))) {
            return Optional.empty();
        }
        String checked = applyScalarCheck(property.getValueType(), initial, !property.getValueType().isPrimitive());
        return Optional.of("self._vmf_value_" + member + " = " + checked);
    }

    /** A getter-only trait is an abstract contract that mutable and immutable classes implement. */
    private List<String> traitMembers(Type type, Type base, Set<String> inherited, boolean hasBase,
                                      String readOnlyType) {
        List<String> members = new ArrayList<>();
        for (Property property : type.getEffectiveProperties()) {
            if (!inherited.contains(property.getName())
                    || !sameValueType(effectiveProperty(base, property.getName()).orElseThrow().getValueType(),
                            property.getValueType())) {
                members.add("@_vmf_builtins.property\n    @_vmf_abc.abstractmethod\n    def " + propertyName(type, property)
                        + "(self) -> " + valueType(property, false) + ": ...");
            }
        }
        if (hasBase) {
            members.add("@_vmf_abc.abstractmethod\n    def as_read_only(self) -> " + readOnlyType + ": ...");
        } else {
            members.add("@_vmf_abc.abstractmethod\n    def _vmf_validate_into(self, issues: list[vmf.ValidationIssue], "
                    + "path: str, model_path: str, pending: list[vmf.ValidationTask]) -> None: ...");
            members.add("@_vmf_abc.abstractmethod\n    def as_read_only(self) -> " + readOnlyType + ": ...");
            members.add("@_vmf_abc.abstractmethod\n    def content_equals(self, other: object) -> bool: ...");
            members.add("@_vmf_abc.abstractmethod\n    def content_hash_code(self) -> int: ...");
            members.add("@_vmf_builtins.property\n    @_vmf_abc.abstractmethod\n    def vmf_type(self) -> vmf.ModelType: ...");
        }
        return members;
    }

    /** An immutable class receives all its values via keyword args and rejects attribute writes. */
    private void prepareImmutable(Type type, Type base, Set<String> inherited, Map<String, Object> result) {
        List<String> params = new ArrayList<>();
        List<String> assignments = new ArrayList<>();
        List<String> getters = new ArrayList<>();
        for (Property property : type.getEffectiveProperties()) {
            String member = propertyName(type, property);
            String stored = valueType(property, true);
            String input = property.getKind() == Property.Kind.MAP
                    ? "_vmf_collections_abc.Mapping[" + typeName(property.getKeyType()) + ", " + mapValueType(property)
                            + "] | _vmf_collections_abc.Iterable[tuple[" + typeName(property.getKeyType()) + ", " + mapValueType(property) + "]]"
                    : property.isCollection() ? "_vmf_collections_abc.Iterable[" + elementType(property) + "]" : stored;
            params.add(member + ": " + input + " = vmf.UNSET");

            String field = "_vmf_value_" + member;
            String initExpr;
            if (property.isCollection()) {
                String fallback = PythonCapabilities.hasCollectionDefault(property)
                        ? collectionDefaultValues(property) : "()";
                initExpr = immutableCollection(property,
                        "(" + fallback + " if " + member + " is vmf.UNSET else " + member + ")");
            } else {
                String rawExpr = "(" + initialValue(property) + " if " + member + " is vmf.UNSET else " + member + ")";
                initExpr = applyValueCheck(property, rawExpr);
            }
            assignments.add("object.__setattr__(self, " + PythonNames.quoted(field) + ", " + initExpr + ")");

            if (!inherited.contains(property.getName())
                    || !sameValueType(effectiveProperty(base, property.getName()).orElseThrow().getValueType(),
                            property.getValueType())) {
                getters.add("@_vmf_builtins.property\n    def " + member + "(self) -> " + stored + ":\n        return self." + field);
            }
        }
        String sig = params.isEmpty() ? "def __init__(self) -> None:"
                : "def __init__(self, *, " + String.join(", ", params) + ") -> None:";
        result.put("initSignature", sig);
        result.put("assignments", List.copyOf(assignments));
        result.put("getters", List.copyOf(getters));
    }

    private String immutableCollection(Property property, String input) {
        boolean managed = property.getKind() == Property.Kind.MAP
                || property.getKind() == Property.Kind.SCALAR && !property.allowsNullElements();
        String bound = managed && property.getUpperBound() >= 0 ? "upper_bound=" + property.getUpperBound() : "";
        if (property.getKind() == Property.Kind.MAP) {
            List<String> opts = new ArrayList<>();
            if (!bound.isEmpty()) opts.add(bound);
            String kc = runtimeCollectionCheck(property.getKeyType());
            if (!kc.isEmpty()) opts.add("key_check=" + kc);
            String vc = runtimeCollectionCheck(property.getValueType());
            if (!vc.isEmpty()) opts.add("value_check=" + vc);
            return "vmf.ReadOnlyMap.of(" + input + formatKwargs(opts) + ")";
        }
        String check = runtimeCollectionCheck(property.getValueType());
        if (!property.isOrdered()) {
            List<String> opts = new ArrayList<>();
            if (!bound.isEmpty()) opts.add(bound);
            if (property.getKind() == Property.Kind.REFERENCE) opts.add("identity=True");
            if (!check.isEmpty()) opts.add("check=" + check);
            return "vmf.ReadOnlySet.of(" + input + formatKwargs(opts) + ")";
        }
        List<String> opts = new ArrayList<>();
        if (property.isUnique()) opts.add("unique=True");
        if (!bound.isEmpty()) opts.add(bound);
        if (property.getKind() == Property.Kind.SCALAR && !property.allowsNullElements()) {
            opts.add("nullable=False");
        } else if (property.getKind() == Property.Kind.REFERENCE) {
            Optional<Property> slot = scalarSlotOrigin(property);
            if (slot.isEmpty() || !slot.get().allowsNullElements()) {
                opts.add("nullable=False");
            }
            opts.add("identity=True");
        }
        if (!check.isEmpty()) opts.add("check=" + check);
        return "vmf.ReadOnlyList.of(" + input + formatKwargs(opts) + ")";
    }

    private static String formatKwargs(List<String> opts) {
        return opts.isEmpty() ? "" : ", " + String.join(", ", opts);
    }

    /** The read-only view Protocol of a mutable type or getter-only trait. */
    private Map<String, Object> prepareReadOnly(Type type) {
        preparing = type;
        String name = typeNames.get(type.getName());
        List<String> typeVars = new ArrayList<>();
        for (var param : type.getTypeParameters()) {
            typeVars.add(typeVarNames.get(type.getName()).get(param.getName()));
        }
        List<String> bases = new ArrayList<>();
        Map<String, ValueType> appByName = new LinkedHashMap<>();
        for (ValueType app : type.getSuperTypeApplications()) {
            appByName.put(app.getModelType(), app);
        }
        for (String baseName : pythonBases.get(type.getName())) {
            ValueType app = appByName.get(baseName);
            bases.add(READ_ONLY_PREFIX + (app != null ? baseTypeExpression(type, app) : typeNames.get(baseName)));
        }
        if (typeVars.isEmpty()) {
            bases.add("_vmf_typing.Protocol");
        } else {
            bases.add("_vmf_typing.Protocol[" + String.join(", ", typeVars) + "]");
        }

        List<String> members = new ArrayList<>();
        for (Property property : type.getEffectiveProperties()) {
            members.add("@_vmf_builtins.property\n    def " + propertyName(type, property) + "(self) -> "
                    + readOnlyType(property) + ": ...");
        }
        for (Property property : type.getEffectiveProperties()) {
            lookupName(type, property).ifPresent(lookup -> {
                ValueType key = property.getEntryKey().orElseThrow().getValueType();
                String keyType = key.getKind() == ValueType.Kind.MODEL
                        ? typeName(key) + " | " + readOnlyTypeName(key) : typeName(key);
                members.add("def " + lookup + "(self, key: " + keyType + ") -> "
                        + readOnlyTypeName(property.getValueType()) + " | None: ...");
            });
        }
        members.add("def as_read_only(self) -> " + applyTypeArgs(READ_ONLY_PREFIX + name, typeVars) + ": ...");
        members.add("def content_equals(self, other: object) -> bool: ...");
        members.add("def content_hash_code(self) -> int: ...");
        members.add("@_vmf_builtins.property\n    def vmf_type(self) -> vmf.ModelType: ...");
        if (!type.isGetterOnlyTrait()) {
            members.add("@_vmf_builtins.property\n    def vmf_changes(self) -> vmf.ReadOnlyModelChanges: ...");
        }
        return Map.of(
                "type", name,
                "declaration", "class " + READ_ONLY_PREFIX + name + "(" + String.join(", ", bases) + "):",
                "members", List.copyOf(members));
    }

    private String modelMetadata(Type type) {
        String metadata = modelTypeDeclaration(type);
        if (type.getEffectiveProperties().isEmpty()) return metadata;
        preparing = type;
        String properties = metadata + "\n\n" + descriptors(type, false);
        return type.isImmutable() ? properties : properties + "\n\n" + descriptors(type, true);
    }

    private String descriptors(Type type, boolean view) {
        String name = typeNames.get(type.getName());
        String ownerName = view ? READ_ONLY_PREFIX + name : name;
        String group = ownerName + "Properties";
        while (!emittedNames.add(group)) group += "_";
        var params = currentTypeVars();
        String owner = applyTypeArgs(ownerName, params);
        String bases = params.isEmpty() ? "" : "(" + applyTypeArgs("_vmf_typing.Generic", params) + ")";
        var result = new StringBuilder("class " + group + bases + ":");
        for (Property prop : type.getEffectiveProperties()) {
            String member = propertyName(type, prop);
            String descriptor = !view && !type.isImmutable() && !type.isGetterOnlyTrait()
                    && !prop.isGetterOnly() && !prop.isCollection() ? "WritableProperty" : "PropertyDescriptor";
            String value = view ? readOnlyType(prop) : valueType(prop, type.isImmutable());
            result.append("\n    ").append(member).append(": vmf.").append(descriptor)
                    .append("[").append(owner).append(", ").append(value).append("] = vmf.").append(descriptor)
                    .append("(").append(name).append(", ").append(PythonNames.quoted(prop.getDeclarationId())).append(", ")
                    .append(PythonNames.quoted(prop.getName())).append(", ").append(PythonNames.quoted(member))
                    .append(", ").append(PythonNames.quoted(prop.getKind().name().toLowerCase(java.util.Locale.ROOT)))
                    .append(view ? ", projected=True)" : ")");
        }
        return result.toString();
    }

    /** Registers the reflection metadata of a type: name, annotations, and properties in VMF order. */
    private String modelTypeDeclaration(Type type) {
        StringBuilder declaration = new StringBuilder("vmf.declare_model_type(")
                .append(typeNames.get(type.getName())).append(", ")
                .append(PythonNames.quoted(type.getQualifiedName())).append(", ")
                .append(pyBool(type.isImmutable())).append(", ")
                .append(annotations(type.getAnnotations())).append(", (");
        for (Property property : type.getEffectiveProperties()) {
            declaration.append("\n    (").append(PythonNames.quoted(property.getName())).append(", ")
                    .append(PythonNames.quoted(propertyName(type, property))).append(", ")
                    .append(annotations(property.getAnnotations())).append("),");
        }
        if (!type.getEffectiveProperties().isEmpty()) {
            declaration.append("\n");
        }
        declaration.append(")");
        List<String> lookups = type.getEffectiveProperties().stream()
                .map(property -> lookupName(type, property)).flatMap(Optional::stream)
                .map(PythonNames::quoted).collect(Collectors.toList());
        if (!lookups.isEmpty()) {
            declaration.append(", ").append(PythonNames.tupleLiteral(lookups));
        }
        if (!type.getEffectiveMethods().isEmpty()) {
            declaration.append(", methods=(");
            for (var method : type.getEffectiveMethods()) {
                var args = method.getParameters().stream().map(p -> PythonNames.quoted(
                        p.isVarArg() ? behaviors.varArgElementType(p) : behaviors.parameterType(p)))
                        .collect(Collectors.toList());
                declaration.append("\n    (").append(PythonNames.quoted(method.getName())).append(", ")
                        .append(PythonNames.quoted(PythonBehaviorRenderModel.classMethodName(type, method))).append(", ")
                        .append(PythonNames.quoted(behaviors.resultType(method.getReturnType()))).append(", ")
                        .append(PythonNames.tupleLiteral(args)).append(", ")
                        .append(method.getParameters().stream().anyMatch(p -> p.isVarArg()) ? "True" : "False")
                        .append("),");
            }
            declaration.append("\n)");
        }
        return declaration.append(")").toString();
    }

    private static String annotations(List<ResolvedModel.MetadataAnnotation> entries) {
        List<String> pairs = entries.stream()
                .map(annotation -> "(" + PythonNames.quoted(annotation.getKey()) + ", "
                        + PythonNames.quoted(annotation.getValue()) + ")")
                .collect(Collectors.toList());
        return PythonNames.tupleLiteral(pairs);
    }

    private String valueType(Property property, boolean immutable) {
        if (property.getKind() == Property.Kind.MAP) {
            return (immutable ? "vmf.ReadOnlyMap[" : "vmf.ScalarMap[")
                    + typeName(property.getKeyType()) + ", " + mapValueType(property) + "]";
        }
        if (property.isCollection()) {
            if (immutable) {
                return (property.isOrdered() ? "vmf.ReadOnlyList[" : "vmf.ReadOnlySet[")
                        + elementType(property) + "]";
            }
            if (property.getKind() == Property.Kind.CONTAINMENT) {
                String owner = applyTypeArgs(typeNames.get(preparing.getName()), currentTypeVars());
                return (property.isOrdered() ? "vmf.ContainmentList[" : "vmf.ContainmentSet[")
                        + owner + ", " + elementType(property) + "]";
            }
            if (property.getKind() == Property.Kind.REFERENCE && scalarSlotOrigin(property).isEmpty()) {
                return (property.isOrdered() ? "vmf.ReferenceList[" : "vmf.ReferenceSet[")
                        + elementType(property) + "]";
            }
            return (property.isOrdered() ? "vmf.ScalarList[" : "vmf.ScalarSet[") + elementType(property) + "]";
        }
        ValueType value = property.getValueType();
        return value.isPrimitive() ? typeName(value) : orNone(typeName(value));
    }

    private List<String> currentTypeVars() {
        if (preparing == null || preparing.getTypeParameters().isEmpty()) {
            return List.of();
        }
        return new ArrayList<>(typeVarNames.get(preparing.getName()).values());
    }

    private String elementType(Property property) {
        String type = typeName(property.getValueType());
        return property.getKind() == Property.Kind.SCALAR && property.allowsNullElements() ? orNone(type) : type;
    }

    static String orNone(String type) {
        return type.equals("_vmf_typing.Any") ? type : type + " | None";
    }

    private String mapValueType(Property property) {
        return typeName(property.getValueType()) + " | None";
    }

    static Optional<String> lookupName(Type owner, Property property) {
        return property.getEntryKey().map(key -> PythonNames.lookupName(
                property.getName(), key.getPropertyName(), owner.getQualifiedName() + "." + property.getName()));
    }

    private String readOnlyType(Property property) {
        ValueType value = property.getValueType();
        if (property.getKind() == Property.Kind.MAP) {
            return "vmf.ReadOnlyMap[" + typeName(property.getKeyType()) + ", " + mapValueType(property) + "]";
        }
        if (property.getKind() == Property.Kind.SCALAR) {
            return property.isCollection()
                    ? (property.isOrdered() ? "vmf.ReadOnlyList[" : "vmf.ReadOnlySet[") + elementType(property) + "]"
                    : value.isPrimitive() ? typeName(value) : orNone(typeName(value));
        }
        String element = readOnlyTypeName(value);
        if (!property.isCollection()) {
            return element + " | None";
        }
        return (property.isOrdered() ? "vmf.ReadOnlyList[" : "vmf.ReadOnlySet[") + element + "]";
    }

    private String readOnlyTypeName(ValueType value) {
        if (value.getKind() == ValueType.Kind.PARAMETER) {
            return value.getModelType() == null ? typeName(value) : "_vmf_typing.Any";
        }
        boolean immutable = model.findType(value.getModelType()).filter(Type::isImmutable).isPresent();
        return immutable ? typeName(value) : READ_ONLY_PREFIX + typeName(value);
    }

    private Map<String, Object> prepareMutableMember(String ownerType, String member, Property property) {
        String target = typeName(property.getValueType());
        String modelName = property.getName();
        switch (property.getKind()) {
            case CONTAINMENT: {
                if (property.isCollection()) {
                    String colType = (property.isOrdered() ? "vmf.ContainmentList[" : "vmf.ContainmentSet[")
                            + ownerType + ", " + target + "]";
                    StringBuilder decl = new StringBuilder();
                    decl.append("@_vmf_builtins.property\n    def ").append(member).append("(self) -> ").append(colType)
                            .append(":\n        return self._vmf_col_").append(member);
                    property.getEntryKey().ifPresent(key -> {
                        String lookup = PythonNames.lookupName(property.getName(), key.getPropertyName(),
                                ownerType + "." + property.getName());
                        String keyType = typeName(key.getValueType());
                        decl.append("\n\n    def ").append(lookup).append("(self, key: ").append(keyType)
                                .append(") -> ").append(target).append(" | None:\n        return self._vmf_col_")
                                .append(member).append(".find_by_key(key)");
                    });
                    return memberBlock(decl.toString());
                }
                return memberBlock("@_vmf_builtins.property\n    def " + member + "(self) -> " + target + " | None:\n"
                        + "        return self._vmf_slot_" + modelName + ".value\n\n"
                        + "    @" + member + ".setter\n    def " + member + "(self, value: " + target + " | None) -> None:\n"
                        + "        self._vmf_slot_" + modelName + ".set(value)");
            }
            case CONTAINER:
                return prepareContainer(member, property, target);
            case REFERENCE: {
                Optional<Property> slot = scalarSlotOrigin(property);
                if (slot.isPresent()) {
                    if (property.isCollection()) {
                        String elem = slot.get().allowsNullElements() ? target + " | None" : target;
                        return memberBlock("@_vmf_builtins.property\n    def " + member + "(self) -> vmf.ScalarList[" + elem
                                + "]:\n        return self._vmf_col_" + member);
                    }
                    return valueAccessor(member, modelName, target + " | None",
                            applyValueCheck(property, "value"), true);
                }
                String opposite = property.getOppositeName();
                if (property.isCollection()) {
                    String colType = (property.isOrdered() ? "vmf.ReferenceList[" : "vmf.ReferenceSet[")
                            + target + "]";
                    return memberBlock("@_vmf_builtins.property\n    def " + member + "(self) -> " + colType
                            + ":\n        return self._vmf_end_" + modelName);
                }
                if (opposite.isEmpty()) {
                    return valueAccessor(member, modelName, target + " | None",
                            applyValueCheck(property, "value"), true);
                }
                return memberBlock("@_vmf_builtins.property\n    def " + member + "(self) -> " + target + " | None:\n"
                        + "        return self._vmf_ref_" + modelName + ".value\n\n"
                        + "    @" + member + ".setter\n    def " + member + "(self, value: " + target + " | None) -> None:\n"
                        + "        vmf.set_reference(self._vmf_ref_" + modelName + ", value, "
                        + PythonNames.quoted(opposite) + ")");
            }
            case SCALAR: {
                ValueType value = property.getValueType();
                if (property.isCollection()) {
                    String colType = (property.isOrdered() ? "vmf.ScalarList[" : "vmf.ScalarSet[")
                            + elementType(property) + "]";
                    return memberBlock("@_vmf_builtins.property\n    def " + member + "(self) -> " + colType
                            + ":\n        return self._vmf_col_" + member);
                }
                String pyType = value.isPrimitive() ? target : orNone(target);
                String checkExpr = applyScalarCheck(value, "value", !value.isPrimitive());
                return valueAccessor(member, modelName, pyType, checkExpr, false);
            }
            case MAP: {
                String mapType = "vmf.ScalarMap[" + typeName(property.getKeyType()) + ", "
                        + mapValueType(property) + "]";
                return memberBlock("@_vmf_builtins.property\n    def " + member + "(self) -> " + mapType
                        + ":\n        return self._vmf_col_" + member);
            }
            default:
                throw new IllegalStateException("Unsupported property kind " + property.getKind());
        }
    }

    private static Map<String, Object> valueAccessor(String member, String modelName, String pyType,
                                                     String checkExpr, boolean identityCompare) {
        String field = "_vmf_value_" + member;
        String cmp = identityCompare ? "previous is not next_val"
                : "not vmf.same_stored_value(previous, next_val)";
        String decl = "@_vmf_builtins.property\n"
                + "    def " + member + "(self) -> " + pyType + ":\n"
                + "        return self." + field + "\n\n"
                + "    @" + member + ".setter\n"
                + "    def " + member + "(self, value: " + pyType + ") -> None:\n"
                + "        next_val = " + checkExpr + "\n"
                + "        previous = self." + field + "\n"
                + "        if " + cmp + ":\n"
                + "            vmf.will_set(self._vmf_container_link, self, " + PythonNames.quoted(modelName)
                + ", next_val)\n"
                + "            self." + field + " = next_val\n"
                + "            vmf.did_set(self, " + PythonNames.quoted(modelName) + ", " + PythonNames.quoted(field)
                + ", previous, next_val)";
        return memberBlock(decl);
    }

    private Map<String, Object> prepareContainer(String member, Property property, String target) {
        Type containerType = model.findType(property.getValueType().getModelType()).orElseThrow();
        List<String> owners = new ArrayList<>();
        String attach = "";
        if (property.getOppositeName().isEmpty()) {
            for (Type candidate : model.getTypes()) {
                if (!isSubtype(candidate, containerType.getName())) {
                    continue;
                }
                for (Property containment : candidate.getEffectiveProperties()) {
                    if (containment.getKind() == Property.Kind.CONTAINMENT
                            && containment.getOppositeName().equals(property.getName())
                            && !owners.contains(containment.getName())) {
                        owners.add(containment.getName());
                    }
                }
            }
        } else {
            String opposite = property.getOppositeName();
            owners.add(opposite);
            for (Property alternate : containerType.getEffectiveProperties()) {
                if (alternate.getKind() == Property.Kind.CONTAINMENT && !alternate.getName().equals(opposite)
                        && alternate.getOppositeName().equals(property.getName())) {
                    owners.add(alternate.getName());
                }
            }
            Property inverse = containerType.getEffectiveProperties().stream()
                    .filter(candidate -> candidate.getName().equals(opposite)).findFirst().orElseThrow();
            String oppMember = propertyName(containerType, inverse);
            attach = inverse.isCollection() ? "value." + oppMember + ".add(self)" : "value." + oppMember + " = self";
        }
        String ownersTuple = PythonNames.tupleLiteral(owners.stream()
                .map(PythonNames::quoted).collect(Collectors.toList()));
        String ownerClass = typeNames.get(containerType.getName());
        StringBuilder decl = new StringBuilder();
        decl.append("@_vmf_builtins.property\n    def ").append(member).append("(self) -> ").append(target).append(" | None:\n")
                .append("        return vmf.container_of(self._vmf_container_link, ").append(ownerClass)
                .append(", ").append(ownersTuple).append(")");
        if (!attach.isEmpty()) {
            decl.append("\n\n    @").append(member).append(".setter\n    def ").append(member)
                    .append("(self, value: ").append(target).append(" | None) -> None:\n")
                    .append("        if value is not None:\n")
                    .append("            vmf.check_model(").append(ownerClass).append(", value, False)\n")
                    .append("            ").append(attach).append("\n")
                    .append("        elif self.").append(member).append(" is not None:\n")
                    .append("            self._vmf_container_link.detach(self)");
        }
        return memberBlock(decl.toString());
    }

    private String applyValueCheck(Property property, String expr) {
        ValueType value = property.getValueType();
        if (property.getKind() == Property.Kind.REFERENCE) {
            if (value.getModelType() != null) {
                return "vmf.check_model(" + runtimeTypeName(value) + ", " + expr + ", True)";
            }
            return expr;
        }
        return applyScalarCheck(value, expr, !value.isPrimitive());
    }

    private String applyScalarCheck(ValueType value, String expr, boolean nullable) {
        String nullArg = pyBool(nullable);
        switch (value.getKind()) {
            case BOOLEAN: return "vmf.check_bool(" + expr + ", " + nullArg + ")";
            case INT8: return "vmf.check_int8(" + expr + ", " + nullArg + ")";
            case INT16: return "vmf.check_int16(" + expr + ", " + nullArg + ")";
            case INT32: return "vmf.check_int32(" + expr + ", " + nullArg + ")";
            case INT64: return "vmf.check_int64(" + expr + ", " + nullArg + ")";
            case FLOAT32: return "vmf.check_float32(" + expr + ", " + nullArg + ")";
            case FLOAT64: return "vmf.check_float64(" + expr + ", " + nullArg + ")";
            case CHAR: return "vmf.check_char(" + expr + ", " + nullArg + ")";
            case STRING: return "vmf.check_str(" + expr + ", " + nullArg + ")";
            case EXTERNAL: {
                var mapping = externals.mapping(value);
                if (mapping.getScalarType().equals("uuid")) {
                    return "vmf.canonical_uuid(" + expr + ", " + nullArg + ")";
                }
                if (mapping.getScalarType().equals("object")) {
                    return "vmf.untyped(" + expr + ")";
                }
                if (mapping.getLiterals() != null) {
                    return (nullable ? mapping.getEnumOptCheck() : mapping.getEnumReqCheck()) + "(" + expr + ")";
                }
                return expr;
            }
            case PARAMETER: {
                if (preparing != null) {
                    var param = preparing.getTypeParameters().stream()
                            .filter(p -> p.getName().equals(value.getParameterName())).findFirst();
                    if (param.isPresent() && param.get().isNumberBound()) {
                        return "vmf.check_number(" + expr + ", " + nullArg + ")";
                    }
                }
                if (value.getModelType() != null) {
                    return "vmf.check_model(" + runtimeTypeName(value) + ", " + expr + ", " + nullArg + ")";
                }
                return expr;
            }
            case MODEL:
                return "vmf.check_model(" + runtimeTypeName(value) + ", " + expr + ", " + nullArg + ")";
            default:
                return expr;
        }
    }

    /** Element/key/value runtime validator callable for collections (called on non-None elements). */
    private String runtimeCollectionCheck(ValueType value) {
        switch (value.getKind()) {
            case BOOLEAN: return "vmf.check_bool";
            case INT8: return "vmf.check_int8";
            case INT16: return "vmf.check_int16";
            case INT32: return "vmf.check_int32";
            case INT64: return "vmf.check_int64";
            case FLOAT32: return "vmf.check_float32";
            case FLOAT64: return "vmf.check_float64";
            case CHAR: return "vmf.check_char";
            case STRING: return "vmf.check_str";
            case EXTERNAL: {
                var mapping = externals.mapping(value);
                if (mapping.getScalarType().equals("uuid")) return "vmf.canonical_uuid";
                if (mapping.getLiterals() != null) return mapping.getEnumReqCheck();
                return "";
            }
            case PARAMETER: {
                if (preparing != null) {
                    var param = preparing.getTypeParameters().stream()
                            .filter(p -> p.getName().equals(value.getParameterName())).findFirst();
                    if (param.isPresent() && param.get().isNumberBound()) {
                        return "vmf.check_number";
                    }
                }
                if (value.getModelType() != null) {
                    String target = runtimeTypeName(value);
                    return "lambda _v: vmf.check_model(" + target + ", _v, False)";
                }
                return "";
            }
            case MODEL: {
                String target = runtimeTypeName(value);
                return "lambda _v: vmf.check_model(" + target + ", _v, False)";
            }
            default:
                return "";
        }
    }

    private Optional<Property> scalarSlotOrigin(Property property) {
        return model.findType(property.getDeclaringType())
                .flatMap(declaring -> declaring.getProperties().stream()
                        .filter(origin -> origin.getName().equals(property.getName())).findFirst())
                .filter(origin -> origin.getKind() == Property.Kind.SCALAR
                        && origin.getValueType().getKind() == ValueType.Kind.PARAMETER);
    }

    private boolean ownedByRole(Property property) {
        String target = property.getValueType().getModelType();
        return target != null && model.findType(target).filter(Type::isGetterOnlyTrait).isPresent();
    }

    private boolean isSubtype(Type type, String superTypeName) {
        if (type.getName().equals(superTypeName)) return true;
        for (String parent : type.getSuperTypes()) {
            Optional<Type> parentType = model.findType(parent);
            if (parentType.isPresent() && isSubtype(parentType.get(), superTypeName)) return true;
        }
        return false;
    }

    private String initialValue(Property property) {
        if (property.hasDeclaredDefault() && property.getScalarDefault().isPresent()) {
            ResolvedModel.ScalarDefault declared = property.getScalarDefault().get();
            return declared.isNull() ? "None" : literal(declared.getKind(), declared.getValue());
        }
        if (PythonCapabilities.bindsDefault(property)) {
            return boundDefault(property);
        }
        var literal = PythonCapabilities.literalDefault(model, property);
        if (literal.isPresent()) {
            return PythonNames.quoted(literal.get());
        }
        return zeroValue(property);
    }

    private String boundDefault(Property property) {
        String owner = property.getDeclaringType();
        Type declaringType = model.findType(owner).orElseThrow();
        String propMember = propertyName(declaringType, property);
        String key = "defaults." + owner + "." + propMember;
        ValueType value = property.getValueType();
        String type = property.getKind() == Property.Kind.MAP
                ? "_vmf_collections_abc.Mapping[" + typeName(property.getKeyType()) + ", " + mapValueType(property)
                        + "] | _vmf_collections_abc.Iterable[tuple[" + typeName(property.getKeyType()) + ", " + mapValueType(property) + "]]"
                : property.isCollection() ? "_vmf_collections_abc.Iterable[" + typeName(value) + "]"
                : value.isPrimitive() ? typeName(value) : orNone(typeName(value));
        boundDefaults.computeIfAbsent(owner, unused -> new TreeMap<>()).put(propMember, type);
        String call = "_vmf_bindings.get(" + PythonNames.quoted(key) + ")()";
        return isUuid(value) && !property.isCollection() ? "vmf.canonical_uuid(" + call + ", True)" : call;
    }

    private String collectionDefault(String member, Property property) {
        String collection = "self." + member;
        String clear = collection + ".clear()\n        ";
        if (property.getKind() == Property.Kind.REFERENCE && PythonCapabilities.bindsCollectionDefault(property)) {
            return clear + "for _vmf_member in " + boundDefault(property) + ":\n            "
                    + collection + ".add(_vmf_member)";
        }
        if (property.getKind() == Property.Kind.REFERENCE) {
            return clear + collection + ".add(" + newMember(property) + ")";
        }
        return clear + collection + (property.getKind() == Property.Kind.MAP ? ".put_all(" : ".add_all(")
                + collectionDefaultValues(property) + ")";
    }

    private String collectionDefaultValues(Property property) {
        if (PythonCapabilities.bindsCollectionDefault(property)) {
            return boundDefault(property);
        }
        if (property.getKind() == Property.Kind.REFERENCE) {
            return "(" + newMember(property) + ",)";
        }
        ResolvedModel.CollectionDefault literal = property.getCollectionDefault().orElseThrow();
        List<String> values = new ArrayList<>();
        for (int index = 0; index < literal.getValues().size(); index++) {
            ResolvedModel.ScalarDefault value = literal.getValues().get(index);
            String text = literal(value.getKind(), value.getValue());
            if (property.getKind() == Property.Kind.MAP) {
                ResolvedModel.ScalarDefault key = literal.getKeys().get(index);
                text = "(" + literal(key.getKind(), key.getValue()) + ", " + text + ")";
            }
            values.add(text);
        }
        return PythonNames.tupleLiteral(values);
    }

    private String newMember(Property property) {
        ResolvedModel.ReferenceSetDefault recipe = property.getReferenceSetDefault().orElseThrow();
        Type target = model.findType(property.getValueType().getModelType()).orElseThrow();
        List<String> kwargs = new ArrayList<>();
        recipe.getAssignments().forEach((name, value) -> {
            Property assigned = effectiveProperty(target, name).orElseThrow();
            kwargs.add(propertyName(target, assigned) + "=" + literal(value.getKind(), value.getValue()));
        });
        kwargs.sort(Comparator.naturalOrder());
        return typeName(target) + "(" + String.join(", ", kwargs) + ")";
    }

    boolean writesNull(Property property) {
        return !property.isCollection() && !property.getValueType().isPrimitive()
                && (property.getScalarDefault().filter(value -> !value.isNull()).isPresent()
                    || PythonCapabilities.bindsDefault(property)
                    || PythonCapabilities.literalDefault(model, property).isPresent());
    }

    String scalarData(Property property) {
        ValueType value = property.getValueType();
        String kind = value.getKind().name().toLowerCase(Locale.ROOT);
        String extra = "";
        if (value.getKind() == ValueType.Kind.EXTERNAL) {
            var mapping = externals.mapping(value);
            kind = mapping.getScalarType();
            if (mapping.getLiterals() != null) {
                List<String> quotedLits = mapping.getLiterals().stream()
                        .map(PythonNames::quoted).collect(Collectors.toList());
                extra = ", literals=" + PythonNames.tupleLiteral(quotedLits);
            }
            if (mapping.needsCodec()) {
                codecs.put(mapping.getKey(), mapping.getTypeName());
                String key = "externals." + mapping.getKey();
                extra = ", codec=lambda: _vmf_bindings.get(" + PythonNames.quoted(key) + ")";
            }
        }
        boolean nullable = property.isCollection() ? property.allowsNullElements() : !value.isPrimitive();
        return "scalar_type=\"" + kind + "\", nullable=" + pyBool(nullable) + extra
                + (writesNull(property) ? ", write_null=True" : "");
    }

    private static boolean isUuid(ValueType value) {
        return PythonCapabilities.UUID.equals(value.getExternalType());
    }

    private static String zeroValue(Property property) {
        ValueType value = property.getValueType();
        if (!value.isPrimitive()) {
            return "None";
        }
        switch (value.getKind()) {
            case BOOLEAN: return "False";
            case FLOAT32:
            case FLOAT64: return "0.0";
            case CHAR: return PythonNames.quoted("\u0000");
            default: return "0";
        }
    }

    private static String literal(ValueType.Kind kind, Object value) {
        switch (kind) {
            case STRING:
            case CHAR:
                return PythonNames.quoted(String.valueOf(value));
            case BOOLEAN:
                return Boolean.TRUE.equals(value) ? "True" : "False";
            case INT8:
            case INT16:
            case INT32:
                return String.valueOf(((Number) value).intValue());
            case INT64:
                return String.valueOf(((Number) value).longValue());
            case FLOAT32: {
                float number = ((Number) value).floatValue();
                if (Float.isNaN(number)) return "float(\"nan\")";
                if (Float.isInfinite(number)) return number > 0 ? "float(\"inf\")" : "float(\"-inf\")";
                return Float.toString(number);
            }
            case FLOAT64: {
                double number = ((Number) value).doubleValue();
                if (Double.isNaN(number)) return "float(\"nan\")";
                if (Double.isInfinite(number)) return number > 0 ? "float(\"inf\")" : "float(\"-inf\")";
                return Double.toString(number);
            }
            default:
                throw new IllegalStateException("Unsupported Python default of kind " + kind);
        }
    }

    private static Map<String, Object> memberBlock(String declaration) {
        return Map.of("declaration", declaration);
    }

    static String equalityModeName(Type type) {
        switch (type.getEquality()) {
            case CONTAINMENT_AND_EXTERNAL: return "containment_and_external";
            case ALL: return "all";
            default: return "instance";
        }
    }

    static String pyBool(boolean value) {
        return value ? "True" : "False";
    }

    String typeName(Type type) {
        return typeNames.get(type.getName());
    }

    private String typeVarDeclaration(String varName, ResolvedModel.TypeParameter parameter) {
        if (parameter.getBound() == null) {
            return varName + " = _vmf_typing.TypeVar(" + PythonNames.quoted(varName) + ")";
        }
        if (parameter.isNumberBound()) {
            return varName + " = _vmf_typing.TypeVar(" + PythonNames.quoted(varName) + ", bound=_vmf_typing.Union[int, float])";
        }
        String modelBound = parameter.getBound().getModelType();
        if (modelBound != null) {
            return varName + " = _vmf_typing.TypeVar(" + PythonNames.quoted(varName) + ", bound="
                    + PythonNames.quoted(typeNames.get(modelBound)) + ")";
        }
        return varName + " = _vmf_typing.TypeVar(" + PythonNames.quoted(varName) + ")";
    }

    private String typeVarFor(Type owner, String paramName) {
        Map<String, String> vars = typeVarNames.get(owner.getName());
        if (vars != null && vars.containsKey(paramName)) {
            return vars.get(paramName);
        }
        return "_vmf_typing.Any";
    }

    String typeName(ValueType value) {
        switch (value.getKind()) {
            case BOOLEAN: return "bool";
            case INT8:
            case INT16:
            case INT32:
            case INT64: return "int";
            case FLOAT32:
            case FLOAT64: return "float";
            case CHAR:
            case STRING: return "str";
            case PARAMETER:
                return preparing == null ? "_vmf_typing.Any" : typeVarFor(preparing, value.getParameterName());
            case MODEL:
                return applyTypeArgs(typeNames.get(value.getModelType()),
                        value.getArguments().stream().map(this::typeName).collect(Collectors.toList()));
            case EXTERNAL:
                return externals.mapping(value).getTypeName();
            default:
                throw new IllegalStateException("Unsupported Python type " + value.getKind());
        }
    }

    String runtimeTypeName(ValueType value) {
        return typeNames.get(value.getModelType());
    }

    private static String applyTypeArgs(String name, List<String> arguments) {
        return arguments.isEmpty() ? name : name + "[" + String.join(", ", arguments) + "]";
    }

    static String propertyName(Type owner, Property property) {
        return PythonNames.memberName(property.getName(), owner.getQualifiedName() + "." + property.getName());
    }
}
