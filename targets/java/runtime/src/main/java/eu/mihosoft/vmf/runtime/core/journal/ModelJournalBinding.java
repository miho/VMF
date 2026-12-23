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
package eu.mihosoft.vmf.runtime.core.journal;

import eu.mihosoft.vmf.runtime.core.Annotation;
import eu.mihosoft.vmf.runtime.core.Builder;
import eu.mihosoft.vmf.runtime.core.Immutable;
import eu.mihosoft.vmf.runtime.core.ModelRegistry;
import eu.mihosoft.vmf.runtime.core.Property;
import eu.mihosoft.vmf.runtime.core.Reflect;
import eu.mihosoft.vmf.runtime.core.Type;
import eu.mihosoft.vmf.runtime.core.VObject;
import eu.mihosoft.vmf.runtime.core.internal.ReflectImpl;
import eu.mihosoft.vmf.runtime.core.internal.VObjectInternal;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Automatic {@link JournalBinding} backed by generated VMF model metadata and {@code @Id}
 * properties.
 *
 * <p>Eliminates hand-written {@code id(...)}, {@code type(...)}, and {@code create(...)} switch
 * tables for models whose types declare an {@code @Id} property. Wire type names default to
 * {@code vmf:wire:type} annotations when present, or the generated type's qualified name
 * otherwise, and can be refined with {@link #withTypeAlias(String, Class)} or
 * {@link #withSimpleTypeNames()}.</p>
 */
public final class ModelJournalBinding implements JournalBinding {
    private static final String TYPE_ID_PROPERTY_KEY = "vmf:type:id-property";
    private static final String PROPERTY_ID_KEY = "vmf:property:id";
    private static final String WIRE_TYPE_KEY = "vmf:wire:type";
    private static final String WIRE_TYPE_JOURNAL_KEY = "vmf:wire:type:journal";
    private static final String WIRE_NAME_KEY = "vmf:wire:name";
    private static final String WIRE_NAME_JOURNAL_KEY = "vmf:wire:name:journal";
    private static final String LEGACY_WIRE_RENAME_KEY = "vmf:jackson:rename";

    private final String modelId;
    private final int modelVersion;
    private final JournalValueCodecs valueCodecs;
    private final boolean wirePropertyNames;
    private final Map<String, TypeEntry> byModelName;
    private final Map<String, TypeEntry> byWireName;

    private ModelJournalBinding(String modelId, int modelVersion, JournalValueCodecs valueCodecs,
                                boolean wirePropertyNames, Map<String, TypeEntry> byModelName,
                                Map<String, TypeEntry> byWireName) {
        this.modelId = requireNonBlank(modelId, "modelId");
        if (modelVersion < 1) {
            throw new IllegalArgumentException("modelVersion must be >= 1, got " + modelVersion);
        }
        this.modelVersion = modelVersion;
        this.valueCodecs = Objects.requireNonNull(valueCodecs, "valueCodecs");
        this.wirePropertyNames = wirePropertyNames;
        this.byModelName = Map.copyOf(byModelName);
        this.byWireName = Map.copyOf(byWireName);
    }

    static ModelJournalBinding forModel(String modelId, int modelVersion, Class<? extends VObject> anchorType) {
        Objects.requireNonNull(anchorType, "anchorType");
        List<Type> types = discoverTypes(anchorType);
        return build(modelId, modelVersion, types, anchorType.getClassLoader());
    }

    static ModelJournalBinding forModel(String modelId, int modelVersion, ModelRegistry registry) {
        Objects.requireNonNull(registry, "registry");
        List<Type> types = registry.allTypes();
        ClassLoader loader = types.stream()
                .map(t -> registry.findJavaType(t.getName()).orElse(null))
                .filter(Objects::nonNull)
                .map(Class::getClassLoader)
                .findFirst()
                .orElse(Thread.currentThread().getContextClassLoader());
        return build(modelId, modelVersion, types, loader);
    }

    /** Returns a copy using the supplied custom {@link JournalValueCodecs}. */
    public ModelJournalBinding withValueCodecs(JournalValueCodecs codecs) {
        return new ModelJournalBinding(modelId, modelVersion, Objects.requireNonNull(codecs, "codecs"),
                wirePropertyNames, byModelName, byWireName);
    }

    /** Returns a copy that registers an explicit wire type alias for one concrete model type. */
    public ModelJournalBinding withTypeAlias(String alias, Class<? extends VObject> modelType) {
        Objects.requireNonNull(modelType, "modelType");
        String checkedAlias = requireNonBlank(alias, "alias");
        TypeEntry existing = byModelName.get(modelType.getName());
        if (existing == null) {
            throw new IllegalArgumentException("Model type is not registered in this binding: " + modelType.getName());
        }
        Map<String, TypeEntry> nextModel = new LinkedHashMap<>(byModelName);
        Map<String, TypeEntry> nextWire = new LinkedHashMap<>();
        TypeEntry updated = existing.withWireName(checkedAlias);
        nextModel.put(existing.modelName, updated);
        for (TypeEntry entry : nextModel.values()) {
            TypeEntry clash = nextWire.putIfAbsent(entry.wireName, entry);
            if (clash != null) {
                throw new IllegalArgumentException("Wire type name '" + entry.wireName + "' conflicts between "
                        + clash.modelName + " and " + entry.modelName);
            }
        }
        return new ModelJournalBinding(modelId, modelVersion, valueCodecs, wirePropertyNames, nextModel, nextWire);
    }

    /**
     * Returns a copy that uses each type's simple class name as its wire type name when the type
     * does not declare an explicit {@code vmf:wire:type} annotation.
     */
    public ModelJournalBinding withSimpleTypeNames() {
        Map<String, TypeEntry> nextModel = new LinkedHashMap<>(byModelName.size());
        Map<String, TypeEntry> nextWire = new LinkedHashMap<>(byModelName.size());
        for (TypeEntry entry : byModelName.values()) {
            String name = entry.explicitWireName ? entry.wireName : entry.modelClass.getSimpleName();
            TypeEntry updated = entry.withWireName(name);
            nextModel.put(updated.modelName, updated);
            TypeEntry clash = nextWire.putIfAbsent(updated.wireName, updated);
            if (clash != null) {
                throw new IllegalArgumentException("Simple wire type name '" + updated.wireName
                        + "' conflicts between " + clash.modelName + " and " + updated.modelName);
            }
        }
        return new ModelJournalBinding(modelId, modelVersion, valueCodecs, wirePropertyNames, nextModel, nextWire);
    }

    /**
     * Returns a copy using journal-specific wire property names, falling back to the default
     * wire name, legacy {@code vmf:jackson:rename}, then the model property name.
     */
    public ModelJournalBinding withWirePropertyNames() {
        return new ModelJournalBinding(modelId, modelVersion, valueCodecs, true, byModelName, byWireName);
    }

    @Override
    public String modelId() {
        return modelId;
    }

    @Override
    public int modelVersion() {
        return modelVersion;
    }

    @Override
    public String id(VObject object) {
        Objects.requireNonNull(object, "object");
        TypeEntry entry = entryFor(object);
        if (entry.idPropertyName == null) {
            throw new IllegalArgumentException("Model type '" + entry.modelName
                    + "' does not declare an @Id property. Annotate an identifier property with @Id "
                    + "or provide a custom JournalBinding.");
        }
        Object value;
        if (object instanceof VObjectInternal && entry.idPropertyIndex >= 0) {
            value = ((VObjectInternal) object)._vmf_getPropertyValueById(entry.idPropertyIndex);
        } else {
            value = object.vmf().reflect().propertyByName(entry.idPropertyName)
                    .orElseThrow(() -> new IllegalArgumentException("Missing @Id property '"
                            + entry.idPropertyName + "' on " + entry.modelName))
                    .get();
        }
        if (value == null) {
            throw new IllegalArgumentException("Null @Id value on " + entry.modelName + "." + entry.idPropertyName);
        }
        String text = formatId(value);
        if (text.isBlank()) {
            throw new IllegalArgumentException("Blank @Id value on " + entry.modelName + "." + entry.idPropertyName);
        }
        return text;
    }

    @Override
    public String type(VObject object) {
        Objects.requireNonNull(object, "object");
        return entryFor(object).wireName;
    }

    @Override
    public VObject create(String type, String id) {
        TypeEntry entry = entryForWireName(type);
        requireNonBlank(id, "id");
        try {
            Builder builder = (Builder) entry.newBuilder.invoke(null);
            if (!entry.immutable && entry.withId != null) {
                entry.withId.invoke(builder, parseId(id, entry.uuidId));
            }
            return builder.build();
        } catch (ReflectiveOperationException ex) {
            throw new IllegalArgumentException("Cannot instantiate journal type '" + type + "'", ex);
        }
    }

    @Override
    public VObject createImmutable(String type, String id, Function<Builder, VObject> initialize) {
        TypeEntry entry = entryForWireName(type);
        requireNonBlank(id, "id");
        if (!entry.immutable) {
            throw new IllegalArgumentException("Expected an immutable type for '" + type + "'");
        }
        try {
            Builder builder = (Builder) entry.newBuilder.invoke(null);
            if (entry.withId != null) {
                entry.withId.invoke(builder, parseId(id, entry.uuidId));
            }
            return initialize.apply(builder);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalArgumentException("Cannot instantiate immutable journal type '" + type + "'", ex);
        }
    }

    @Override
    public JournalValueCodecs valueCodecs() {
        return valueCodecs;
    }

    @Override
    public String propertyKey(VObject object, String propertyName) {
        if (!wirePropertyNames) return propertyName;
        return entryFor(object).modelToWireProperty.getOrDefault(propertyName, propertyName);
    }

    @Override
    public String propertyName(VObject object, String propertyKey) {
        if (!wirePropertyNames) return propertyKey;
        return entryFor(object).wireToModelProperty.getOrDefault(propertyKey, propertyKey);
    }

    String idPropertyName(VObject object) {
        return entryFor(object).idPropertyName;
    }

    private TypeEntry entryFor(VObject object) {
        String name = object.vmf().reflect().type().getName();
        TypeEntry entry = byModelName.get(name);
        if (entry == null) {
            throw new IllegalArgumentException("Unregistered journal model type: " + name);
        }
        return entry;
    }

    private TypeEntry entryForWireName(String wireName) {
        TypeEntry entry = byWireName.get(wireName);
        if (entry == null) {
            throw new IllegalArgumentException("Unknown journal wire type: " + wireName);
        }
        return entry;
    }

    private static String formatId(Object value) {
        if (value instanceof UUID) {
            return value.toString().toLowerCase(Locale.ROOT);
        }
        return value.toString();
    }

    private static Object parseId(String id, boolean uuid) {
        if (!uuid) return id;
        return UUID.fromString(id);
    }

    private static ModelJournalBinding build(String modelId, int modelVersion, List<Type> types, ClassLoader loader) {
        Map<String, TypeEntry> byModel = new LinkedHashMap<>();
        Map<String, TypeEntry> byWire = new LinkedHashMap<>();
        for (Type type : types) {
            if (type.isInterfaceOnly()) continue;
            Class<?> modelClass;
            try {
                modelClass = Class.forName(type.getName(), false, loader);
            } catch (ClassNotFoundException ex) {
                throw new IllegalArgumentException("Cannot load VMF model type " + type.getName(), ex);
            }
            if (!VObject.class.isAssignableFrom(modelClass)) continue;
            TypeEntry entry = inspectType(type, modelClass);
            byModel.put(entry.modelName, entry);
            TypeEntry clash = byWire.putIfAbsent(entry.wireName, entry);
            if (clash != null) {
                throw new IllegalArgumentException("Conflicting wire type '" + entry.wireName
                        + "' between " + clash.modelName + " and " + entry.modelName);
            }
        }
        if (byModel.isEmpty()) {
            throw new IllegalArgumentException("No concrete VMF model types found for journal binding '" + modelId + "'");
        }
        return new ModelJournalBinding(modelId, modelVersion, JournalValueCodecs.standard(), false, byModel, byWire);
    }

    private static TypeEntry inspectType(Type type, Class<?> modelClass) {
        Optional<ReflectImpl> declaration = ReflectImpl.generatedDeclaration(modelClass);
        List<Annotation> typeAnnotations = declaration.map(Reflect::annotations)
                .orElseGet(() -> type.reflect().annotations());
        List<Property> properties = declaration.map(ReflectImpl::readProperties)
                .orElseGet(() -> type.reflect().properties());

        Optional<String> explicitWire = typeAnnotations.stream()
                .filter(a -> WIRE_TYPE_JOURNAL_KEY.equals(a.getKey()))
                .map(Annotation::getValue)
                .findFirst()
                .or(() -> typeAnnotations.stream()
                        .filter(a -> WIRE_TYPE_KEY.equals(a.getKey()))
                        .map(Annotation::getValue)
                        .findFirst());
        String wireName = explicitWire.orElse(type.getName());
        if (wireName.isBlank()) {
            throw new IllegalArgumentException("Blank vmf:wire:type annotation on " + type.getName());
        }

        String idPropertyName = typeAnnotations.stream()
                .filter(a -> TYPE_ID_PROPERTY_KEY.equals(a.getKey()))
                .map(Annotation::getValue)
                .findFirst()
                .orElse(null);

        Property idProperty = null;
        int idPropertyIndex = -1;
        Map<String, String> modelToWire = new HashMap<>();
        Map<String, String> wireToModel = new HashMap<>();
        for (int i = 0; i < properties.size(); i++) {
            Property p = properties.get(i);
            boolean isId = (idPropertyName != null && idPropertyName.equals(p.getName()))
                    || p.annotationByKey(PROPERTY_ID_KEY).map(a -> "true".equals(a.getValue())).orElse(false);
            if (isId) {
                idProperty = p;
                idPropertyName = p.getName();
                idPropertyIndex = i;
            }
            String wireProp = p.annotationByKey(WIRE_NAME_JOURNAL_KEY)
                    .or(() -> p.annotationByKey(WIRE_NAME_KEY))
                    .or(() -> p.annotationByKey(LEGACY_WIRE_RENAME_KEY))
                    .map(Annotation::getValue)
                    .orElse(p.getName());
            modelToWire.put(p.getName(), wireProp);
            wireToModel.put(wireProp, p.getName());
        }

        boolean immutable = Immutable.class.isAssignableFrom(modelClass);
        boolean uuidId = idProperty != null && UUID.class.getName().equals(idProperty.getType().getName());
        Method newBuilder;
        Method withId = null;
        try {
            newBuilder = modelClass.getDeclaredMethod("newBuilder");
            if (idPropertyName != null) {
                Class<?> builderClass = Class.forName(modelClass.getName() + "$Builder", false,
                        modelClass.getClassLoader());
                withId = findBuilderIdSetter(builderClass, idPropertyName, uuidId ? UUID.class : String.class);
            }
        } catch (ReflectiveOperationException ex) {
            throw new IllegalArgumentException("Cannot inspect builder of " + modelClass.getName(), ex);
        }

        return new TypeEntry(type.getName(), modelClass, wireName, explicitWire.isPresent(), immutable,
                idPropertyName, idPropertyIndex, uuidId, newBuilder, withId,
                Collections.unmodifiableMap(modelToWire), Collections.unmodifiableMap(wireToModel));
    }

    private static Method findBuilderIdSetter(Class<?> builderClass, String propertyName, Class<?> paramType) {
        String expected = "with" + propertyName;
        for (Method m : builderClass.getDeclaredMethods()) {
            if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == paramType
                    && m.getName().equalsIgnoreCase(expected)) {
                return m;
            }
        }
        throw new IllegalArgumentException("Cannot find builder setter 'with" + propertyName + "("
                + paramType.getSimpleName() + ")' on " + builderClass.getName());
    }

    private static List<Type> discoverTypes(Class<? extends VObject> anchorType) {
        Optional<ReflectImpl> declaration = ReflectImpl.generatedDeclaration(anchorType);
        if (declaration.isPresent()) {
            return declaration.get().allTypes();
        }
        String packageName = anchorType.getPackageName();
        String shortPkg = packageName.substring(packageName.lastIndexOf('.') + 1);
        String catalogName = packageName + "." + shortPkg.substring(0, 1).toUpperCase(Locale.ROOT)
                + shortPkg.substring(1) + "Model__VMF_API";
        try {
            Class<?> catalog = Class.forName(catalogName, false, anchorType.getClassLoader());
            Method getTypes = catalog.getMethod("getTypes");
            if (!Modifier.isStatic(getTypes.getModifiers())) {
                throw new IllegalArgumentException("Invalid VMF model catalog: " + catalogName);
            }
            List<?> raw = (List<?>) getTypes.invoke(null);
            return raw.stream().map(Type.class::cast).collect(Collectors.toList());
        } catch (ReflectiveOperationException ex) {
            throw new IllegalArgumentException("Cannot discover VMF model types from " + anchorType.getName(), ex);
        }
    }

    private static String requireNonBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be null or blank");
        }
        return value;
    }

    private static final class TypeEntry {
        final String modelName;
        final Class<?> modelClass;
        final String wireName;
        final boolean explicitWireName;
        final boolean immutable;
        final String idPropertyName;
        final int idPropertyIndex;
        final boolean uuidId;
        final Method newBuilder;
        final Method withId;
        final Map<String, String> modelToWireProperty;
        final Map<String, String> wireToModelProperty;

        TypeEntry(String modelName, Class<?> modelClass, String wireName, boolean explicitWireName, boolean immutable,
                  String idPropertyName, int idPropertyIndex, boolean uuidId, Method newBuilder, Method withId,
                  Map<String, String> modelToWireProperty, Map<String, String> wireToModelProperty) {
            this.modelName = modelName;
            this.modelClass = modelClass;
            this.wireName = wireName;
            this.explicitWireName = explicitWireName;
            this.immutable = immutable;
            this.idPropertyName = idPropertyName;
            this.idPropertyIndex = idPropertyIndex;
            this.uuidId = uuidId;
            this.newBuilder = newBuilder;
            this.withId = withId;
            this.modelToWireProperty = modelToWireProperty;
            this.wireToModelProperty = wireToModelProperty;
        }

        TypeEntry withWireName(String nextWireName) {
            return new TypeEntry(modelName, modelClass, nextWireName, explicitWireName, immutable,
                    idPropertyName, idPropertyIndex, uuidId, newBuilder, withId,
                    modelToWireProperty, wireToModelProperty);
        }
    }
}
