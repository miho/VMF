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
import eu.mihosoft.vmf.core.codegen.ResolvedModel.CallableMethod;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.CallableParameter;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.CallableType;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.Type;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.ValueType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Delegated methods ({@code @DelegateTo}) and construction hooks for Python. Each model type that declares
 * methods or a hook gets a {@code <Type>Behavior(Protocol)} whose methods receive the caller first.
 */
final class PythonBehaviorRenderModel {
    static final String REPLACE = "replace_behavior";

    private final ResolvedModel model;
    private final PythonRenderModel source;
    /** Declaring types and the methods they declare, in model order. */
    private final Map<String, List<CallableMethod>> declared = new LinkedHashMap<>();
    /** Declaring types whose behavior the bindings create, with their hook name if they declare one. */
    private final Map<String, String> bound = new LinkedHashMap<>();

    PythonBehaviorRenderModel(ResolvedModel model, PythonRenderModel source, Set<String> emittedNames) {
        this.model = model;
        this.source = source;
        for (Type type : model.getTypes()) {
            for (CallableMethod method : type.getEffectiveMethods()) {
                var methods = declared.computeIfAbsent(method.getDeclaringType(), unused -> new ArrayList<>());
                if (methods.stream().noneMatch(known -> sameSlot(known, method))) {
                    methods.add(method);
                }
                if (!method.getJavaBinding().isBlank()) {
                    bound.putIfAbsent(method.getDeclaringType(), "");
                }
            }
            hook(type).ifPresent(hook -> {
                declared.computeIfAbsent(hook.getDeclaringType(), unused -> new ArrayList<>());
                bound.put(hook.getDeclaringType(), hook.getName());
            });
        }
        for (String declaring : declared.keySet()) {
            String name = protocolName(declaring);
            if (!emittedNames.add(name)) {
                throw new IllegalArgumentException("Cannot generate Python behavior for " + declaring
                        + ": '" + name + "' conflicts with another Python declaration");
            }
        }
    }

    boolean isEmpty() {
        return declared.isEmpty();
    }

    /** The construction hook a mutable type runs; immutable objects have none, as in Java. */
    private Optional<ResolvedModel.ConstructionHook> hook(Type type) {
        return type.isImmutable() ? Optional.empty() : type.getConstructionHook();
    }

    boolean hasHook(Type type) {
        return hook(type).isPresent();
    }

    /** The {@code <Type>Behavior(Protocol)} classes. */
    List<String> getProtocols() {
        var result = new ArrayList<String>();
        for (var entry : declared.entrySet()) {
            Type owner = declaringType(entry.getKey());
            String caller = source.typeName(owner);
            var lines = new ArrayList<String>();
            lines.add("class " + protocolName(entry.getKey()) + "(_vmf_typing.Protocol):");
            lines.add("    \"\"\"Behavior contract for methods declared on " + caller + ".\"\"\"");
            String hook = bound.getOrDefault(entry.getKey(), "");
            boolean hasBody = false;
            if (!hook.isEmpty()) {
                hasBody = true;
                String hookMember = PythonNames.memberName(hook, owner.getQualifiedName() + "." + hook);
                lines.add("    def " + hookMember + "(self, caller: " + caller + ") -> None: ...");
            }
            Map<String, List<CallableMethod>> grouped = new LinkedHashMap<>();
            for (CallableMethod method : entry.getValue()) {
                grouped.computeIfAbsent(behaviorMethodName(owner, method), unused -> new ArrayList<>()).add(method);
            }
            for (var group : grouped.entrySet()) {
                hasBody = true;
                String pyName = group.getKey();
                boolean overloaded = group.getValue().size() > 1;
                for (CallableMethod method : group.getValue()) {
                    var parameters = new ArrayList<String>();
                    parameters.add("self");
                    parameters.add("caller: " + caller);
                    for (CallableParameter parameter : method.getParameters()) {
                        parameters.add(paramName(parameter) + ": " + parameterType(parameter));
                    }
                    if (overloaded) {
                        lines.add("    @_vmf_typing.overload");
                    }
                    String retType = PythonCapabilities.isToString(method)
                            ? "str" : resultType(method.getReturnType());
                    lines.add("    def " + pyName + "(" + String.join(", ", parameters) + ") -> "
                            + retType + ": ...");
                }
            }
            if (!hasBody) {
                lines.add("    pass");
            }
            result.add(String.join("\n", lines));
        }
        return result;
    }

    /** {@code ModelBindings.behaviors} members, by declaring type. */
    Map<String, String> getBindings() {
        var result = new LinkedHashMap<String, String>();
        for (String declaring : bound.keySet()) {
            result.put(declaring, "_vmf_typing.Callable[[], " + protocolName(declaring) + "]");
        }
        return result;
    }

    /** The module functions that create default behaviors from the installed bindings. */
    List<String> getFactories() {
        return bound.keySet().stream().map(declaring -> "def " + factory(declaring) + "() -> "
                + protocolName(declaring) + ":\n    return _vmf_bindings.get("
                + PythonNames.quoted("behaviors." + declaring) + ")()").collect(Collectors.toList());
    }

    /** The lines of a class {@code __init__} that run the construction hook, or empty list if none. */
    List<String> hookStatements(Type type) {
        return hook(type).map(hook -> {
            String hookMember = PythonNames.memberName(hook.getName(),
                    hook.getDeclaringType() + "." + hook.getName());
            return List.of(
                    "_vmf_bh = vmf.default_behavior_of(self, " + PythonNames.quoted(hook.getDeclaringType())
                            + ", " + factory(hook.getDeclaringType()) + ")",
                    "_vmf_hook = getattr(_vmf_bh, " + PythonNames.quoted(hookMember) + ", None)",
                    "if callable(_vmf_hook):",
                    "    _vmf_hook(self)");
        }).orElse(List.of());
    }

    /** {@code vmf.declare_behavior} for the classes with delegated methods, used to check replacements. */
    List<String> getDeclarations(List<Type> ordered) {
        var result = new ArrayList<String>();
        for (Type type : ordered) {
            if (type.isImmutable() || type.isGetterOnlyTrait() || type.getEffectiveMethods().isEmpty()) {
                continue;
            }
            List<String> names = type.getEffectiveMethods().stream()
                    .map(method -> behaviorMethodName(type, method))
                    .distinct()
                    .map(PythonNames::quoted)
                    .collect(Collectors.toList());
            result.add("vmf.declare_behavior(" + source.typeName(type) + ", " + PythonNames.tupleLiteral(names)
                    + (type.hasQueryMethods() ? ", True" : "") + ")");
        }
        return result;
    }

    /**
     * The methods a class declares: the effective methods it does not inherit unchanged from its primary base.
     */
    List<String> methods(Type type, Type base, Set<String> members) {
        var names = new LinkedHashMap<String, List<CallableMethod>>();
        for (CallableMethod method : type.getEffectiveMethods()) {
            String classMethod = classMethodName(type, method);
            names.computeIfAbsent(classMethod, unused -> new ArrayList<>()).add(method);
        }
        var result = new ArrayList<String>();
        for (var group : names.entrySet()) {
            String className = group.getKey();
            boolean inherited = base != null && group.getValue().stream().allMatch(method -> base.getEffectiveMethods()
                    .stream().anyMatch(candidate -> sameSlot(candidate, method)
                            && candidate.getDeclaringType().equals(method.getDeclaringType())
                            && candidate.getJavaBinding().equals(method.getJavaBinding())));
            if (inherited) {
                continue;
            }
            boolean toString = group.getValue().size() == 1 && PythonCapabilities.isToString(group.getValue().get(0));
            if (!toString && (members.contains(className) || className.equals(REPLACE))) {
                throw new IllegalArgumentException("Cannot generate Python for " + type.getQualifiedName() + "."
                        + className + ": the method name conflicts with another Python member");
            }
            String bhName = behaviorMethodName(type, group.getValue().get(0));
            result.add(group.getValue().size() == 1
                    ? single(className, bhName, group.getValue().get(0))
                    : overloads(type, className, bhName, group.getValue()));
        }
        return result;
    }

    /** {@code replace_behavior} of a mutable class whose delegated methods differ from its base class. */
    String replace(Type type, Type base) {
        if (!replaces(type)) {
            return "";
        }
        var contracts = contracts(type);
        boolean override = base != null && replaces(base);
        if (override && contracts(base).equals(contracts)) {
            return "";
        }
        String paramType = contracts.size() == 1 ? contracts.iterator().next() : "_vmf_typing.Any";
        return "def " + REPLACE + "(self, behavior: " + paramType + ") -> None:\n"
                + "        \"\"\"Replaces the delegated behavior of this object.\"\"\"\n"
                + "        vmf.replace_behavior(self, behavior)";
    }

    private static boolean replaces(Type type) {
        return !type.isImmutable() && !type.isGetterOnlyTrait() && !type.getEffectiveMethods().isEmpty();
    }

    private Set<String> contracts(Type type) {
        var result = new LinkedHashSet<String>();
        type.getEffectiveMethods().forEach(method -> result.add(protocolName(method.getDeclaringType())));
        Type base = source.primaryType(type);
        var secondaries = type.getSuperTypes().stream().map(this::declaringType)
                .filter(parent -> parent != base && replaces(parent)).collect(Collectors.toList());
        if (!secondaries.isEmpty()) {
            if (base != null && replaces(base)) {
                result.addAll(contracts(base));
            }
            secondaries.forEach(parent -> result.addAll(contracts(parent)));
        }
        return result;
    }

    private String single(String className, String bhName, CallableMethod method) {
        var parameters = new ArrayList<String>();
        var arguments = new ArrayList<String>();
        parameters.add("self");
        arguments.add("self");
        for (CallableParameter parameter : method.getParameters()) {
            String local = paramName(parameter);
            parameters.add(parameter.isVarArg() ? "*" + local + ": " + varArgElementType(parameter)
                    : local + ": " + parameterType(parameter));
            arguments.add(local);
        }
        String call = behavior(method) + "." + bhName + "(" + String.join(", ", arguments) + ")";
        if (method.isQuery()) call = "vmf.delegated_query(lambda: " + call + ")";
        boolean returnsValue = method.getReturnType().getKind() != CallableType.Kind.VOID;
        String retType = PythonCapabilities.isToString(method)
                ? "str" : resultType(method.getReturnType());
        return "def " + className + "(" + String.join(", ", parameters) + ") -> "
                + retType + ":\n"
                + "        " + (returnsValue ? "return " : "") + call;
    }

    private String overloads(Type type, String className, String bhName, List<CallableMethod> group) {
        var text = new StringBuilder();
        var branches = new StringBuilder();
        var counts = new ArrayList<String>();
        for (CallableMethod method : group) {
            var parameters = new ArrayList<String>();
            var arguments = new ArrayList<String>();
            parameters.add("self");
            arguments.add("self");
            int index = 0;
            for (CallableParameter parameter : method.getParameters()) {
                parameters.add(paramName(parameter) + ": " + parameterType(parameter));
                arguments.add("args[" + index++ + "]");
            }
            text.append("@_vmf_typing.overload\n    def ").append(className).append("(")
                    .append(String.join(", ", parameters)).append(") -> ")
                    .append(resultType(method.getReturnType())).append(": ...\n    ");
            counts.add(String.valueOf(method.getParameters().size()));
            String call = behavior(method) + "." + bhName + "(" + String.join(", ", arguments) + ")";
            if (method.isQuery()) call = "vmf.delegated_query(lambda: " + call + ")";
            branches.append("        if len(args) == ").append(method.getParameters().size()).append(":\n");
            if (method.getReturnType().getKind() == CallableType.Kind.VOID) {
                branches.append("            ").append(call).append("\n            return None\n");
            } else {
                branches.append("            return ").append(call).append("\n");
            }
        }
        String expected = String.join(" or ", counts);
        return text + "def " + className + "(self, *args: _vmf_typing.Any) -> _vmf_typing.Any:\n"
                + branches
                + "        raise TypeError(f\"" + source.typeName(type) + "." + className + " takes "
                + expected + " arguments, not {len(args)}.\")";
    }

    private String behavior(CallableMethod method) {
        String declaring = method.getDeclaringType();
        if (method.getJavaBinding().isBlank()) {
            String key = declaring + "." + method.getName();
            return "vmf.behavior_of(self, " + PythonNames.quoted(key)
                    + ", vmf.unbound_behavior(" + PythonNames.quoted(key) + "))";
        }
        return "vmf.behavior_of(self, " + PythonNames.quoted(declaring) + ", " + factory(declaring) + ")";
    }

    private Type declaringType(String name) {
        return model.findType(name).orElseThrow(() -> new IllegalArgumentException(
                "Cannot generate Python behavior: " + name + " is not a model type"));
    }

    static String protocolName(String declaring) {
        return declaring + "Behavior";
    }

    private static String factory(String declaring) {
        return "_vmf_behavior_" + declaring;
    }

    private static boolean sameSlot(CallableMethod left, CallableMethod right) {
        return left.getName().equals(right.getName()) && left.getParameters().size() == right.getParameters().size();
    }

    /** Python method name on the generated model class ({@code __str__} for delegated {@code toString()}). */
    static String classMethodName(Type owner, CallableMethod method) {
        if (PythonCapabilities.isToString(method)) {
            return "__str__";
        }
        return PythonNames.memberName(method.getName(), owner.getQualifiedName() + "." + method.getName());
    }

    /** Python method name on the {@code <Type>Behavior} protocol ({@code to_string} for delegated {@code toString()}). */
    static String behaviorMethodName(Type owner, CallableMethod method) {
        if (PythonCapabilities.isToString(method)) {
            return "to_string";
        }
        return PythonNames.memberName(method.getName(), owner.getQualifiedName() + "." + method.getName());
    }

    private static String paramName(CallableParameter parameter) {
        return PythonNames.parameterName(parameter.getName(), "parameter " + parameter.getName());
    }

    String parameterType(CallableParameter parameter) {
        return type(parameter.getType(), true);
    }

    String varArgElementType(CallableParameter parameter) {
        return type(parameter.getType().getElementType(), true);
    }

    String resultType(CallableType type) {
        return type(type, false);
    }

    private String type(CallableType type, boolean parameter) {
        switch (type.getKind()) {
            case VOID:
                return "None";
            case VALUE: {
                ValueType value = type.getValueType();
                String name = source.typeName(value);
                return value.isPrimitive() || name.equals("_vmf_typing.Any") ? name : name + " | None";
            }
            case ARRAY:
            case LIST: {
                String elem = type(type.getElementType(), parameter);
                return (parameter ? "_vmf_collections_abc.Sequence[" : "list[") + elem + "] | None";
            }
            default:
                throw new IllegalStateException("Unsupported Python callable type " + type.getKind());
        }
    }
}
