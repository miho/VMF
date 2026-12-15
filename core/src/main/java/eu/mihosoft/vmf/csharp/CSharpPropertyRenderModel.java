package eu.mihosoft.vmf.csharp;

import eu.mihosoft.vmf.core.codegen.ResolvedModel.Property;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.Type;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Typed property access over the same effective declarations as the static model catalog. */
final class CSharpPropertyRenderModel {
    private static final String RUNTIME = "global::Mihosoft.Vmf.Runtime.";
    private final CSharpRenderModel source;
    private final CSharpHierarchyRenderModel hierarchy;
    private final CSharpReadOnlyRenderModel readOnly;
    private final Map<Type, Set<String>> reserved = new HashMap<>();
    private final Set<String> modelNames = new HashSet<>();

    CSharpPropertyRenderModel(CSharpRenderModel source, CSharpHierarchyRenderModel hierarchy,
                              CSharpReadOnlyRenderModel readOnly, List<Type> types) {
        this.source = source;
        this.hierarchy = hierarchy;
        this.readOnly = readOnly;
        // A nested type inherited from a base must not shadow a member introduced in a subclass.
        for (var type : types) {
            modelNames.add(source.typeName(type));
            var members = reserved.computeIfAbsent(family(type), ignored -> new HashSet<>());
            type.getEffectiveProperties().forEach(field -> members.add(CSharpRenderModel.propertyName(type, field)));
            type.getEffectiveMethods().forEach(method -> members.add(CSharpCallableSignatures.methodName(type, method)));
            type.getTypeParameters().forEach(parameter -> members.add(parameter.getName()));
        }
    }

    private Type family(Type type) {
        while (hierarchy.primaryBase(type) != null) type = hierarchy.primaryBase(type);
        return type;
    }

    private String groupName(Type type, String candidate) {
        var members = reserved.get(family(type));
        while (modelNames.contains(candidate) || members.contains(candidate)) candidate = "Vmf" + candidate;
        return candidate;
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> groups(Type type, String declaration, Map<String, Object> view) {
        if (type.getEffectiveProperties().isEmpty()) return List.of();
        var fields = new ArrayList<Map<String, String>>();
        var projections = new ArrayList<Map<String, String>>();
        String owner = hierarchy.contains(type.getName()) ? "I" + declaration : declaration;
        List<Map<String, String>> projected = (List<Map<String, String>>) view.get("effective");
        for (var property : type.getEffectiveProperties()) {
            String member = CSharpRenderModel.propertyName(type, property);
            if (type.isImmutable()) {
                fields.add(field(property, member, "ModelPropertyDescriptor<" + owner + ", "
                        + source.getImmutable().propertyType(property) + ">", ""));
                continue;
            }
            String viewType = projected.get(projections.size()).get("type");
            String viewOwner = (String) view.get("returnType");
            fields.add(observable(type, property, member, owner, hierarchy.mutableContract(type, property), null));
            // Secondary getter traits are implemented via their read-only interface.
            projections.add(observable(type, property, member, viewOwner, viewType,
                    type.isGetterOnlyTrait() ? viewOwner : owner));
        }
        var parent = hierarchy.primaryBase(type);
        boolean hides = parent != null && !parent.getEffectiveProperties().isEmpty();
        String catalog = "__vmfType";
        while (reserved.get(family(type)).contains(catalog)) catalog += "_";
        var primary = Map.<String, Object>of("name", groupName(type, "Properties"),
                "modifier", hides ? "new " : "", "catalog", catalog, "fields", fields);
        if (type.isImmutable()) return List.of(primary);
        return List.of(primary, Map.of("name", groupName(type, "ReadOnlyProperties"),
                "modifier", hides && !parent.isImmutable() ? "new " : "", "catalog", catalog, "fields", projections));
    }

    private Map<String, String> observable(Type type, Property property, String member, String owner,
                                            String value, String viewOf) {
        boolean project = viewOf != null;
        String root = RUNTIME + (project ? "IReadOnlyModelView" : "IModelLinkAccess");
        String arguments = owner + ", " + value;
        String options = project ? ", viewOf: typeof(" + viewOf + ")" : "";
        String descriptor;
        if (property.isCollection()) {
            String key = property.getKind() == Property.Kind.MAP ? CSharpScalarCollections.keyType(source, property) : "object";
            descriptor = "ModelCollectionProperty<" + arguments + ", " + item(property, project) + ", " + key + ", " + root + ">";
        } else if (project || !CSharpHierarchyRenderModel.exposesSetter(type, property) || property.isSharedContainer()
                || hierarchy.declaresRelationshipGetter(type, property)
                || hierarchy.declaresObjectAlternativeGetter(type, property)) {
            descriptor = "ModelValueProperty<" + arguments + ", " + root + ">";
        } else {
            descriptor = "WritableModelProperty<" + arguments + ">";
            options = ", static (model, value) => model." + member + " = value";
        }
        return field(property, member, descriptor, options);
    }

    private static Map<String, String> field(Property property, String member, String descriptor, String options) {
        return Map.of("logicalName", CSharpSnapshotRenderModel.literal(property.getName()), "member", member,
                "descriptor", descriptor, "options", options);
    }

    private String item(Property property, boolean project) {
        if (CSharpScalarCollections.isScalarCollection(property) || source.usesScalarListForImmutableValues(property)) {
            return CSharpScalarCollections.valueType(source, property);
        }
        String value = project ? readOnly.readOnlyType(property.getValueType(), false) : source.propertyValueTypeName(property);
        return value + (CSharpRenderModel.isOrdinaryContainment(property)
                || property.getKind() == Property.Kind.REFERENCE && !property.isUnique() ? "?" : "");
    }

}
