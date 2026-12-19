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
package eu.mihosoft.vmf.runtime.core;

import eu.mihosoft.vmf.runtime.core.internal.InterfaceMetadata;
import eu.mihosoft.vmf.runtime.core.internal.ReflectImpl;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Represents a type, e.g. {@code java.lang.Integer} or {@code your.pkg.ModelType}.
 * 
 * @see {@link Property}
 * @see {@link Reflect}
 * @see {@link Annotation}
 */
public final class Type {

    private final boolean modelType;
    private final boolean listType;
    private final boolean interfaceOnly;
    private final String name;
    private final TypeDescriptor descriptor;
    // Java declarations preserve loader identity; portable descriptors intentionally contain names.
    private final List<java.lang.reflect.Type> boundArguments;

    private final Class<?> modelClass;

    private List<Type> superTypes;
    private Reflect declaration;
    private VObject prototype;

    private Type(boolean modelType, boolean listType, boolean interfaceOnly, String name, Class<?> modelClass, TypeDescriptor descriptor) {
        this(modelType, listType, interfaceOnly, name, modelClass, descriptor, List.of());
    }

    private Type(boolean modelType, boolean listType, boolean interfaceOnly, String name, Class<?> modelClass,
                 TypeDescriptor descriptor, List<java.lang.reflect.Type> boundArguments) {
        this.descriptor = descriptor;
        this.boundArguments = boundArguments;
        this.modelType = modelType;
        this.listType = listType;
        this.interfaceOnly = interfaceOnly;
        this.name = name;
        this.modelClass = modelClass;
    }

//    @Deprecated
//    public static Type newInstance(boolean modelType, boolean listType, String name, Class<?> modelClass) {
//        return new Type(modelType, listType, false, name, modelClass);
//    }

    @Deprecated
    public static Type newInstance(boolean modelType, boolean listType, boolean interfaceOnly, String name, Class<?> modelClass) {
        return new Type(modelType, listType, interfaceOnly, name, modelClass, TypeDescriptor.fromTypeName(name));
    }

    /**
     * Returns the name of this type.
     * @return name of this type (full type name, including package name)
     */
    public String getName() {
        return this.name;
    }

    Class<?> javaClass() {
        return modelClass;
    }

    /**
     * Returns the element type of a list, scalar set, or reference set.
     * @return the element type name when the collection has one element type
     */
    public Optional<String> getElementTypeName() {

        if ((!listType && !isSetType() && !isReferenceSetType()) || descriptor.getArguments().size() != 1) return Optional.empty();
        return Optional.of(descriptor.getArguments().get(0).toString());
    }

    /** Returns the structured declaration of this type. */
    public TypeDescriptor getDescriptor() { return descriptor; }

    /** Indicates a scalar whose Java type is an enum. */
    public boolean isEnumType() {
        return !listType && modelClass != null && modelClass.isEnum();
    }

    /** Returns the enum constants in declaration order, or an empty array for other types. */
    public Object[] getEnumConstants() {
        return isEnumType() ? modelClass.getEnumConstants() : new Object[0];
    }

    /** Indicates whether the property is a managed VMF map. */
    public boolean isMapType() {
        return modelClass == eu.mihosoft.vcollections.VMap.class && descriptor.getArguments().size() == 2;
    }

    /** Indicates whether the property is a managed, unordered set. */
    public boolean isSetType() {
        return modelClass == eu.mihosoft.vcollections.VSet.class && descriptor.getArguments().size() == 1;
    }

    /** Indicates a collection of unique model references. The property's multiplicity specifies ordering. */
    public boolean isReferenceSetType() {
        return (modelClass == RefSet.class || modelClass == OrderedRefSet.class) && descriptor.getArguments().size() == 1;
    }

    static Type propertyType(boolean model, boolean list, String name,
                             Class<?> javaClass, TypeDescriptor descriptor) {
        boolean interfaceOnly = model && !list && isInterfaceDeclaration(javaClass);
        boolean publicList = list && javaClass != RefSet.class && javaClass != OrderedRefSet.class;
        return new Type(model, publicList, interfaceOnly, name, javaClass, descriptor);
    }

    private static boolean isInterfaceDeclaration(Class<?> raw) {
        // Legacy interfaces have no marker. Current declarations can also inherit
        // Mutable or Immutable from a concrete supertype.
        return (!Mutable.class.isAssignableFrom(raw) && !Immutable.class.isAssignableFrom(raw))
                || raw.isAnnotationPresent(InterfaceMetadata.Declaration.class);
    }

    /**
     * Indicates whether this type is a model type.
     * @return {@code true} if this is a model type
     */
    public boolean isModelType() {
        return this.modelType;
    }

    /**
     * Tests whether this model object type strictly inherits the given model type.
     * A declaration with no arguments matches all its applications. A parameterized
     * supertype must also match the arguments after inheritance substitution.
     * Declaration identity includes the defining Java class loader.
     *
     * @param supertype model declaration or application to look for
     * @return true for a proper model supertype, including indirect inheritance
     */
    public boolean isModelSubtypeOf(Type supertype) {
        Objects.requireNonNull(supertype, "supertype");
        if (!modelType || listType || isReferenceSetType() || !supertype.modelType || supertype.listType || supertype.isReferenceSetType()
                || modelClass == supertype.modelClass || !supertype.modelClass.isAssignableFrom(modelClass)) {
            return false;
        }
        if (supertype.descriptor.getArguments().isEmpty()) return true;
        for (Type parent : superTypes()) {
            if (parent.modelClass == supertype.modelClass && parent.descriptor.equals(supertype.descriptor)
                    && parent.boundArguments.equals(supertype.boundArguments)) return true;
            if (parent.isModelSubtypeOf(supertype)) return true;
        }
        return false;
    }

    /**
     * Indicates whether this type is a list type.
     * @return {@code true} if this is a list type
     */
    public boolean isListType() {
        return listType;
    }

    /**
     * Indicates whether this type is an interface-only type.
     * @return {@code true} if this is an interface-only type
     */
    public boolean isInterfaceOnly() {
        return interfaceOnly;
    }

    /**
     * Whether this declaration denotes a concrete VMF model object. Scalar and collection
     * property types and interface-only declarations cannot be constructed.
     * @return true for a concrete mutable or immutable model declaration
     */
    public boolean canInstantiate() {
        return modelType && !interfaceOnly && !listType && modelClass != null
                && VObject.class.isAssignableFrom(modelClass) && !isInterfaceDeclaration(modelClass);
    }

    /**
     * Creates a fresh object with the generated defaults and construction hooks.
     * Mutable types use their native factory. Immutable types use an empty builder.
     * @return a new instance of this type
     * @throws IllegalStateException if this type is not constructible
     */
    public VObject newInstance() {
        if (canInstantiate() && Immutable.class.isAssignableFrom(modelClass)) {
            return newBuilder().build();
        }
        return invokeFactory("newInstance", VObject.class);
    }

    /**
     * Creates a fresh generated builder. Use {@link Builder#with(String, Object)}
     * for initialization by logical property name.
     * @return a new builder for this type
     * @throws IllegalStateException if this type is not constructible
     */
    public Builder newBuilder() {
        return invokeFactory("newBuilder", Builder.class);
    }

    private <T> T invokeFactory(String method, Class<T> resultType) {
        if (!canInstantiate()) {
            throw new IllegalStateException("Cannot construct " + name + ": expected a concrete VMF model type");
        }
        try {
            return resultType.cast(modelClass.getMethod(method).invoke(null));
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IllegalStateException("Failed to invoke " + name + "." + method + "()", cause);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot invoke " + name + "." + method + "()", failure);
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Type type = (Type) o;
        return modelType == type.modelType && listType == type.listType &&
                modelClass == type.modelClass && Objects.equals(name, type.name) && descriptor.equals(type.descriptor)
                && boundArguments.equals(type.boundArguments);
    }

    @Override
    public int hashCode() {
        return Objects.hash(modelType, listType, name, descriptor, modelClass, boundArguments);
    }

    @Override
    public String toString() {
        return "[ name=" + name + ", modelType=" + modelType + ", listType=" + listType + ", cls: " + modelClass + " ]";
    }

    /**
     * Returns the reflection API of this type (static reflection only).
     * For generated interface-only types this exposes the effective declarations,
     * including inherited properties, without instantiating a concrete subtype.
     * Type arguments are resolved in the context of this type. For concrete types the
     * declaration is cached. Current models supply it without running a construction hook.
     * @return the reflection API of this type (static reflection only)
     * @throws IllegalStateException if an interface-only model was generated without static metadata
     */
    @SuppressWarnings("deprecation")
    public synchronized Reflect reflect() {

        if (interfaceOnly) {
            return new InterfaceReflection(this);
        }
        if (declaration != null) return declaration;
        if (!canInstantiate()) {
            throw new IllegalStateException("Cannot reflect " + name + ": expected a VMF model declaration");
        }

        // Reading declarations must not run a model hook before the requested construction.
        // Models generated before static metadata was available still need a prototype.
        declaration = ReflectImpl.generatedDeclaration(modelClass).orElseGet(() -> {
            ReflectImpl reflect = (ReflectImpl) getPrototype().vmf().reflect();
            reflect.setStaticOnly(true);
            return reflect;
        });
        return declaration;
    }

    private VObject getPrototype() {
        if (prototype == null) prototype = newBuilder().build();
        return prototype;
    }


    /**
     * Returns the super types of this model type.
     * Current generated models supply this metadata without constructing a model instance.
     * @return list of super types of this type if this is a model type; returns an empty list otherwise
     * (for non-model types, such as {@code java.lang.String} and list types, regardless of the element type)
     */
    @SuppressWarnings("deprecation")
    public List<Type> superTypes() {

        if (superTypes == null) {
            List<Type> parents = new ArrayList<>();
            if (isModelType() && !isListType() && !isReferenceSetType()) {
                if (interfaceOnly) {
                    // Interface-only types have no prototype. Their generated Java supertypes
                    // retain the declared argument expressions, including forwarded type variables.
                    for (java.lang.reflect.Type parent : modelClass.getGenericInterfaces()) {
                        Class<?> raw = parent instanceof ParameterizedType
                                ? (Class<?>) ((ParameterizedType) parent).getRawType() : (Class<?>) parent;
                        if (raw == VObject.class || !VObject.class.isAssignableFrom(raw)) continue;
                        parents.add(parentType(raw, resolveArgument(parent), parent));
                    }
                } else {
                    String[] declarations = ReflectImpl.readDeclaredSuperTypeNames(modelClass, this::getPrototype);
                    for (String declared : declarations) {
                        TypeDescriptor parent = TypeDescriptor.fromTypeName(declared);
                        try {
                            Class<?> raw = Class.forName(parent.getName(), false, modelClass.getClassLoader());
                            parents.add(parentType(raw, parent, parent.getArguments().isEmpty() ? raw : declaredApplication(raw)));
                        } catch (ClassNotFoundException ex) {
                            throw new IllegalStateException("Cannot resolve model supertype " + declared, ex);
                        }
                    }
                }
            }
            superTypes = parents;
        }

        return superTypes;
    }

    // Generated property names are relative to the declaring interface. Substitute once
    // per variable, even when a forwarded argument has the same name in a different scope.
    TypeDescriptor bindPropertyType(TypeDescriptor declared) {
        if (modelClass.getTypeParameters().length == 0) return declared;
        if (declared.getArguments().isEmpty()) {
            for (TypeVariable<?> variable : modelClass.getTypeParameters()) {
                if (variable.getName().equals(declared.getName())) return resolveArgument(variable);
            }
            return declared;
        }
        return TypeDescriptor.of(declared.getName(), declared.getArguments().stream()
                .map(this::bindPropertyType).toArray(TypeDescriptor[]::new));
    }

    // A type variable has no loadable class name. Retain the actual argument's loader
    // when bound, and use the Java erasure for an open parameter.
    Class<?> propertyArgumentClass(String name) {
        for (TypeVariable<?> variable : modelClass.getTypeParameters()) {
            if (!variable.getName().equals(name)) continue;
            java.lang.reflect.Type argument = boundArgument(variable);
            while (argument instanceof TypeVariable<?>) {
                argument = ((TypeVariable<?>) argument).getBounds()[0];
            }
            return argument instanceof ParameterizedType
                    ? (Class<?>) ((ParameterizedType) argument).getRawType() : (Class<?>) argument;
        }
        return null;
    }

    private TypeDescriptor resolveArgument(java.lang.reflect.Type argument) {
        if (argument instanceof Class<?>) return TypeDescriptor.of(((Class<?>) argument).getName());
        if (argument instanceof ParameterizedType) {
            ParameterizedType application = (ParameterizedType) argument;
            TypeDescriptor[] arguments = java.util.Arrays.stream(application.getActualTypeArguments())
                    .map(this::resolveArgument).toArray(TypeDescriptor[]::new);
            return TypeDescriptor.of(((Class<?>) application.getRawType()).getName(), arguments);
        }
        if (argument instanceof TypeVariable<?>) {
            TypeVariable<?> variable = (TypeVariable<?>) argument;
            int index = java.util.Arrays.asList(modelClass.getTypeParameters()).indexOf(variable);
            if (index >= 0 && index < descriptor.getArguments().size()) return descriptor.getArguments().get(index);
            return TypeDescriptor.parameter(((Class<?>) variable.getGenericDeclaration()).getName(), variable.getName());
        }
        throw new IllegalStateException("Unsupported model supertype argument " + argument);
    }

    private java.lang.reflect.Type declaredApplication(Class<?> raw) {
        for (java.lang.reflect.Type parent : modelClass.getGenericInterfaces()) {
            if (parent instanceof ParameterizedType && ((ParameterizedType) parent).getRawType() == raw) return parent;
        }
        return raw;
    }

    private java.lang.reflect.Type boundArgument(java.lang.reflect.Type argument) {
        if (argument instanceof TypeVariable<?>) {
            int index = java.util.Arrays.asList(modelClass.getTypeParameters()).indexOf(argument);
            if (index >= 0 && index < boundArguments.size()) return boundArguments.get(index);
        }
        return argument;
    }

    private Type parentType(Class<?> raw, TypeDescriptor descriptor, java.lang.reflect.Type application) {
        List<java.lang.reflect.Type> arguments = application instanceof ParameterizedType
                ? java.util.Arrays.stream(((ParameterizedType) application).getActualTypeArguments())
                        .map(this::boundArgument).collect(java.util.stream.Collectors.toUnmodifiableList())
                : List.of();
        boolean interfaceOnly = isInterfaceDeclaration(raw);
        return new Type(true, false, interfaceOnly, descriptor.getName(), raw, descriptor, arguments);
    }
}
