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
package eu.mihosoft.vmf.core;

import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import eu.mihosoft.vmf.core.VMFEquals.EqualsType;

/**
 * Created by miho on 06.01.2017.
 * 
 * @author Michael Hoffer <info@michaelhoffer.de>
 */
@Deprecated
public class ModelType {

    private final String packageName;
    private final String typeName;

    private final List<Prop> properties = new ArrayList<>();
    private final List<Prop> propertiesWithoutCollectionsBasedContainment = new ArrayList<>();
    private boolean customPropertyOrderPresent;

    private final List<String> imports = new ArrayList<>();

    private final Model model;
    private Interface iface;
    private ReadOnlyInterface readOnlyInterface;
    private ReadOnlyImplementation readOnlyImplementation;
    private Implementation implementation;

    private final String ext3ndsString;
    private final String implementzString;
    private final String behaviorExtendsString;
    // internal interface inside impl class that allows to access raw properties without reflection
    private final String vmfTypeIfaceImplementzString;
    private final List<String> implementsList = new ArrayList<>();
    private final String writableImplementzString;
    private final String readOnlyImplementzString;
    private final String immutableImplementzString;

    private final List<ModelType> implementz = new ArrayList<>();
    private final List<ModelType> allInheritedTypes = new ArrayList<>();

    private final boolean immutable;
    private final boolean interfaceOnly;

    private EqualsType equalsAndHashCode;
    private boolean explicitEqualsDeclared;

    private boolean interfaceWithGettersOnly;

    private String customDocumentation="";

    private final int typeId;
    private final GenericModelTypes genericTypes;
    private final List<String> parameterizedSuperTypes;

    public String appliedNameOf(ModelType supertype) {
        return supertype.getTypeName() + genericTypes.argumentsOf(supertype.genericTypes);
    }

    public String getWildcardArguments() { return genericTypes.wildcards(); }

    public String getTypeParameters() { return genericTypes.parameters(false); }
    public String getTypeArguments() { return genericTypes.typeArguments(); }
    public String getReadOnlyTypeParameters() { return genericTypes.parameters(true); }
    public String getProjectedTypeArguments() { return genericTypes.projectedArguments(); }
    public boolean hasModelParameters() { return genericTypes.hasModelParameters(); }
    public List<String> getParameterizedSuperTypes() { return parameterizedSuperTypes; }
    public boolean hasParameterizedSuperTypes() { return !parameterizedSuperTypes.equals(implementsList); }
    GenericModelTypes genericTypes() { return genericTypes; }

    private final List<DelegationInfo> delegations = new ArrayList<>();
    private final List<DelegationInfo> methodDelegations = new ArrayList<>();
    private final List<DelegationInfo> constructorDelegations = new ArrayList<>();

    private final List<AnnotationInfo> annotations = new ArrayList<>();
    private Map<String, String> wireTypeNames = Map.of();
    private Map<String, String> declaredWireTypeNames = Map.of();

    public Collection<AnnotationInfo> getAnnotations() {
        return annotations;
    }

    /** Effective type-level wire names keyed by format ({@code ""} for default, else e.g. {@code "xml"}). */
    public Map<String, String> getWireTypeNames() {
        return wireTypeNames;
    }

    /** Type-level wire names declared via {@link WireName} (excluding legacy {@code @Annotation(key = "vmf:wire:type")}). */
    public Map<String, String> getDeclaredWireTypeNames() {
        return declaredWireTypeNames;
    }

    /** Default type-level wire name, if declared via {@link WireName} or {@code vmf:wire:type}. */
    public Optional<String> getWireTypeName() {
        return Optional.ofNullable(wireTypeNames.get(WireName.ALL));
    }

    /** Format-specific type-level wire overrides (excludes default {@code ""}). */
    public Map<String, String> getFormatWireTypeNames() {
        if (wireTypeNames.isEmpty()) {
            return Map.of();
        }
        Map<String, String> formats = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : wireTypeNames.entrySet()) {
            if (!entry.getKey().isEmpty()) {
                formats.put(entry.getKey(), entry.getValue());
            }
        }
        return Collections.unmodifiableMap(formats);
    }

    /** Effective wire type name for the given format, falling back to default alias and then qualified name. */
    public String getWireTypeNameForFormat(String format) {
        if (format != null && !format.isEmpty()) {
            String override = wireTypeNames.get(format);
            if (override != null) {
                return override;
            }
        }
        return wireTypeNames.getOrDefault(WireName.ALL, getFullTypeName());
    }

    /**
     * @return the equalsAndHashCode
     */
    public boolean isEqualsAndHashCode() {

        if(this.equalsAndHashCode==null) {
            this.equalsAndHashCode = getModel().getModelConfig().
            getEqualsDefaultImpl();
        }

        return this.equalsAndHashCode!=EqualsType.INSTANCE;
    }

    public boolean isEqualsAndHashCodeALL() {
        if(this.equalsAndHashCode==null) {
            this.equalsAndHashCode = getModel().getModelConfig().
            getEqualsDefaultImpl();
        }

        return this.equalsAndHashCode==EqualsType.ALL; 
    }

    public EqualsType getEqualsType() {
        if (this.equalsAndHashCode == null) {
            this.equalsAndHashCode = getModel().getModelConfig().getEqualsDefaultImpl();
        }
        return this.equalsAndHashCode;
    }

    public boolean hasExplicitEquality() {
        return explicitEqualsDeclared || getEqualsType() != EqualsType.INSTANCE;
    }

    public Optional<Prop> getIdProperty() {
        return getImplementation().getProperties().stream().filter(Prop::isIdProperty).findFirst();
    }

    public List<AnnotationInfo> getReflectionAnnotations() {
        return VmfReflectionAnnotations.forType(this);
    }

    public List<AnnotationInfo> propertyAnnotations(Prop property) {
        return VmfReflectionAnnotations.forProperty(this, property, false);
    }

    public boolean isEqualsAndHashCodeCONTAINMENT_AND_EXTERNAL() {

        if(this.equalsAndHashCode==null) {
            this.equalsAndHashCode = getModel().getModelConfig().
            getEqualsDefaultImpl();
        }

        return this.equalsAndHashCode==EqualsType.CONTAINMENT_AND_EXTERNAL; 
    }

    private ModelType(Model model, Class<?> clazz, int typeId) {
        this.model = model;
        this.genericTypes = new GenericModelTypes(model, clazz);
        this.parameterizedSuperTypes = Arrays.stream(clazz.getInterfaces())
                .map(c -> model.convertModelTypeToDestination(c) + genericTypes.metadataArguments(c))
                .collect(Collectors.toUnmodifiableList());

        this.packageName = model.getPackageName();

        this.typeName = clazz.getSimpleName();
        this.typeId = typeId;

        this.immutable = clazz.getAnnotation(Immutable.class) != null;
        this.interfaceOnly = clazz.getAnnotation(InterfaceOnly.class) != null;

        VMFEquals equalsAnn = clazz.getAnnotation(VMFEquals.class);
        if(equalsAnn != null) {
            this.equalsAndHashCode = equalsAnn.value();
            this.explicitEqualsDeclared = true;
        }

        intitCustomDocumentation(clazz);

        initDelegations(clazz);

        initProperties(clazz);

        initAnnotations(clazz);

        // initImports(imports);

        this.ext3ndsString = generateExtendsString(getModel(), clazz);
        this.implementzString = generateImplementsString(getModel(), clazz);
        this.behaviorExtendsString = generateBehaviorExtendsString(getModel(), clazz);
        this.vmfTypeIfaceImplementzString = generateVmfTypeIfaceImplementsString(getModel(), clazz);
        this.writableImplementzString = generateWritableImplementsString(getModel(), clazz);
        this.readOnlyImplementzString = generateReadOnlyImplementsString(getModel(), clazz);
        this.immutableImplementzString = generateImmutableImplementsString(getModel(), clazz);

        this.implementsList.addAll(generateImplementsList(model, clazz));
    }

    public static ModelType newInstance(Model model, Class<?> clazz, int typeId) {
        return new ModelType(model, clazz, typeId);
    }

    private void initProperties(Class<?> clazz) {

        if (!properties.isEmpty()) {
            throw new RuntimeException("Already initialized.");
        }

        List<Method> list = new ArrayList<Method>();
        for (Method m : clazz.getDeclaredMethods()) {
            if(!m.isBridge()) {
                if (m.getName().startsWith("get")
                    || (m.getName().startsWith("is")
                    && Objects.equals(m.getReturnType(), boolean.class))) {
                    checkGetterName(m);
                    list.add(m);
                }
            }
        }

        boolean hasPropertyWithoutCustomOrder = false;
        for (Method m : list) {
            Prop p = Prop.newInstance(this, m);
            properties.add(p);

            if(p.getCustomOrderIndex()!=null) {
                customPropertyOrderPresent = true;
            } else {
                hasPropertyWithoutCustomOrder = true;
            }
        }

        if(customPropertyOrderPresent && hasPropertyWithoutCustomOrder) {
            throw new RuntimeException("Model type '" + getTypeName() + "' has incomplete property order info " +
                    "(either annotate all or none of the properties)");
        }

        if(customPropertyOrderPresent) {

            // predicate for filtering props distinct by name
            Predicate<Prop> distinctByName = new Predicate<Prop>() {
                Map<String, Boolean> seen = new ConcurrentHashMap<>();

				@Override
				public boolean test(Prop p) {
					return seen.putIfAbsent(p.getName(), Boolean.TRUE) == null; 
                } 
            };
            
            // find potential duplicate order indices
            long numDuplicates = properties.stream().filter(distinctByName).
                    collect(Collectors.groupingBy(p -> p.getCustomOrderIndex(),
                            Collectors.counting())).values().stream().filter(frequency -> frequency > 1).count();

            if (numDuplicates > 0) {
                throw new RuntimeException("Model type '" + getTypeName() + "' has invalid property order info " +
                        "(indices must be unique)");
            }
        }

        sortProperties(properties, customPropertyOrderPresent);
    }

    private void intitCustomDocumentation(Class<?> clazz) {
        Doc doc = clazz.getDeclaredAnnotation(Doc.class);

        if(doc!=null) {
            setCustomDocumentation(doc.value());
        }
    }

    /**
     * @param customDocumentation the customDocumentation to set
     */
    void setCustomDocumentation(String customDocumentation) {
        this.customDocumentation = customDocumentation;
    }

    /**
     * @return the customDocumentation
     */
    public String getCustomDocumentation() {
        return customDocumentation;
    }

    public boolean isDocumented() {
        return getCustomDocumentation()!=null && !getCustomDocumentation().isEmpty();
    }

    private void initAnnotations(Class<?> clazz) {
        Annotation[] annotationObjects = clazz.getDeclaredAnnotationsByType(Annotation.class);
        Map<String, String> effectiveWireTypes = new LinkedHashMap<>();
        Map<String, String> declaredWireTypes = new LinkedHashMap<>();

        for(Annotation a : annotationObjects) {
            if (VmfReflectionAnnotations.TYPE_ID_PROPERTY.equals(a.key())) {
                throw new IllegalArgumentException(
                        "Invalid annotation '" + VmfReflectionAnnotations.TYPE_ID_PROPERTY + "' on "
                                + getFullTypeName() + ": use @Id on a property to declare the stable identifier.");
            }
            if (VmfReflectionAnnotations.WIRE_NAME.equals(a.key())
                    || a.key().startsWith(VmfReflectionAnnotations.WIRE_NAME_PREFIX)
                    || a.key().startsWith(VmfReflectionAnnotations.WIRE_TYPE_PREFIX)) {
                throw new IllegalArgumentException(
                        "Invalid annotation '" + a.key() + "' on "
                                + getFullTypeName() + ": use @WireName(...) to declare wire names.");
            }
            if (VmfReflectionAnnotations.WIRE_TYPE.equals(a.key())) {
                VmfReflectionAnnotations.validateWireNameValue(a.value(), WireName.ALL, false, getFullTypeName());
                if (effectiveWireTypes.containsKey(WireName.ALL)) {
                    throw new IllegalArgumentException(
                            "Duplicate 'vmf:wire:type' annotation on " + getFullTypeName() + ".");
                }
                effectiveWireTypes.put(WireName.ALL, a.value());
            }
            annotations.add(new AnnotationInfo(a.key(),a.value()));
        }

        WireName[] wireNameObjects = clazz.getDeclaredAnnotationsByType(WireName.class);
        for (WireName wn : wireNameObjects) {
            String format = wn.format();
            VmfReflectionAnnotations.validateWireFormat(format, getFullTypeName());
            VmfReflectionAnnotations.validateWireNameValue(wn.value(), format, false, getFullTypeName());
            if (declaredWireTypes.containsKey(format)) {
                throw new IllegalArgumentException("Duplicate @WireName"
                        + (format.isEmpty() ? "" : " for format '" + format + "'")
                        + " on " + getFullTypeName() + ".");
            }
            if (format.isEmpty() && effectiveWireTypes.containsKey(WireName.ALL)) {
                throw new IllegalArgumentException("Conflicting @WireName and @Annotation(key = \""
                        + VmfReflectionAnnotations.WIRE_TYPE + "\") on " + getFullTypeName()
                        + ": use @WireName alone.");
            }
            declaredWireTypes.put(format, wn.value());
            effectiveWireTypes.put(format, wn.value());
        }

        this.declaredWireTypeNames = VmfReflectionAnnotations.orderWireNames(declaredWireTypes);
        this.wireTypeNames = VmfReflectionAnnotations.orderWireNames(effectiveWireTypes);

        // we require alphabetic order (by key)
        Collections.sort(annotations, Comparator.comparing(AnnotationInfo::getKey));
    }

    /**
     * Indicates whether a custom property order is present.
     * @return {@code true} if a custom property order is present; {@code false} otherwise
     */
    public boolean isCustomPropertyOrderPresent() {
        return customPropertyOrderPresent;
    }

    /**
     * Sorts properties based on custom order or alphabetically if no such order has been specified.
     * @param properties properties to sort
     * @param customPropertyOrder defines whether custom order is present
     */
    static void sortProperties(List<Prop> properties, boolean customPropertyOrder) {

        if(customPropertyOrder) {
            Collections.sort(properties, (p1, p2) -> p1.getCustomOrderIndex().compareTo(p2.getCustomOrderIndex()));
        } else {
            Collections.sort(properties, (p1, p2) -> p1.getName().compareTo(p2.getName()));
        }
    }

    // Older declarations such as getchildren() already generate getChildren(). Keep them usable.
    private static void checkGetterName(Method method) {
        String name = method.getName();
        int prefix = name.startsWith("is") ? 2 : 3;
        if (name.length() == prefix) {
            throw new IllegalArgumentException("Missing property name in " + method);
        }
        if (Character.isLowerCase(name.codePointAt(prefix))) {
            String expected = name.substring(0, prefix) + name.substring(prefix, prefix + 1).toUpperCase(Locale.ROOT)
                    + name.substring(prefix + 1);
            java.util.logging.Logger.getLogger(ModelType.class.getName()).warning(
                    "Property getter " + method.getDeclaringClass().getName() + "." + name
                            + "() should be named " + expected + "()");
        }
    }

    private void initDelegations(Class<?> clazz) {

        if (!delegations.isEmpty()) {
            throw new RuntimeException("Already initialized.");
        }

        List<Method> list = new ArrayList<Method>();
        for (Method m : clazz.getDeclaredMethods()) {
            // A covariant override can have an extra compiler bridge with the same arguments.
            if (m.isBridge() || m.isSynthetic()) continue;
            if (!m.getName().startsWith("get")
                    && !m.getName().startsWith("is")
                    &&  !m.getName().startsWith("vmf")) {
                list.add(m);
            } else if (m.isAnnotationPresent(DelegateTo.class) && m.getAnnotation(DelegateTo.class).query()) {
                throw new IllegalArgumentException("Only a delegated method can declare a query: " + m);
            }
        }

        Collections.sort(list, (m1, m2) -> m1.getName().compareTo(m2.getName()));

        // constructor delegations
        DelegationInfo cD = DelegationInfo.newInstance(model, clazz);
        if(cD!=null) {
            delegations.add(cD);
            constructorDelegations.add(cD);
        }

        for(Method m : list) {
            if (GenericModelTypes.containsParameter(m.getGenericReturnType())
                    || Arrays.stream(m.getGenericParameterTypes()).anyMatch(GenericModelTypes::containsParameter)) {
                throw new IllegalArgumentException("Type parameters in delegated method signatures are unsupported: " + m);
            }
            DelegationInfo d = DelegationInfo.newInstance(model, m, cD);

            if((d.isExclusivelyForInterfaceOnlyTypes() && isInterfaceOnly())||!d.getFullTypeName().isEmpty()) {
                delegations.add(d);
                methodDelegations.add(d);
            } else {
                throw new RuntimeException(
                        "Custom method '"
                            + m.getDeclaringClass().getName() + "." + m.getName()
                            + "(...)' does not define a delegation class.");
            }
        }

    }

    void initSyncInfos() {
        // resolve containment relations
        for (Prop p : properties) {
            p.initSyncInfo();
        }
    }

    void initCrossRefInfos() {
        // resolve containment relations
        for (Prop p : properties) {
            p.initCrossRefInfo();
        }
    }

    void initContainments() {
        // resolve containment relations
        for (Prop p : properties) {
            p.initContainment();
        }

        propertiesWithoutCollectionsBasedContainment.addAll(
                propertiesWithoutCollectionsBasedContainment(this, properties));

        this.iface = Interface.newInstance(this);
        this.readOnlyInterface = ReadOnlyInterface.newInstance(this);
        this.readOnlyImplementation = ReadOnlyImplementation.newInstance(this);
    }

    void initImplements() {
        // init implements
        for (String implClsName : implementsList) {

            Optional<ModelType> type = model.resolveType(implClsName);

            if (!type.isPresent()) {
                throw new RuntimeException("Model types can only extend other model types."
                        + " Extending external type '" + implClsName + "' is not supported.");
            }

            implementz.add(type.get());
        }

        this.implementation = Implementation.newInstance(this);
    }

    void initAllInheritedTypes() {
        allInheritedTypes.addAll(computeInheritedTypes(this));
    }

    private List<ModelType> computeInheritedTypes(ModelType type) {
        List<ModelType> result = new ArrayList<>();

        result.addAll(type.getImplementz());

        for(ModelType t : type.getImplementz()) {
            result.addAll(computeInheritedTypes(t));
        }

        result = result.stream().distinct().collect(Collectors.toList());

        return result;
    }

//    private void initImports(List<String> imports) {
//        if (!imports.isEmpty()) {
//            throw new RuntimeException("Already initialized.");
//        }
//
//        imports.addAll(properties.stream().map(p -> p.getPackageName()).
//                filter(pkg -> !pkg.isEmpty()).filter(pkg -> !"java.lang".equals(pkg)).
//                filter(pkg -> !getModel().getPackageName().equals(pkg)).map(imp -> imp + ".*").distinct().
//                collect(Collectors.toList()));
//    }

    public int getTypeId() {
        return typeId;
    }

    public Model getModel() {
        return model;
    }

    public String getTypeName() {
        return typeName;
    }

    public String getFullTypeName() {
        return packageName + "." + typeName;
    }

    public Optional<Prop> resolveProp(String prop) {
        for (Prop p : properties) {
            if (Objects.equals(p.getName(), prop)) {
                return Optional.of(p);
            }
        }

        return Optional.empty();
    }

    /**
     * Determines whether this type is the specified type or extends it,
     * directly or through intermediate super types.
     *
     * @param type type to check
     * @return {@code true} if this type is or extends the specified type; {@code false} otherwise
     */
    public boolean extendsType(ModelType type) {

        if(type.getFullTypeName().equals(this.getFullTypeName())) return true;

        return extendsTypeTransitively(this, type.getFullTypeName(), new HashSet<>());
    }

    /**
     * Determines whether this type is the specified type or extends it,
     * directly or through intermediate super types.
     *
     * @param fullTypeName full name of the type to check
     * @return {@code true} if this type is or extends the specified type; {@code false} otherwise
     */
    public boolean extendsType(String fullTypeName) {

        // we always extend our type
        if(fullTypeName.equals(this.getFullTypeName())) return true;

        // we always extend Object
        if("java.lang.Object".equals(fullTypeName)) return true;

        // we always extend VObject if we are a model type
        if("eu.mihosoft.vmf.runtime.core.VObject".equals(fullTypeName)) return true;

        return extendsTypeTransitively(this, fullTypeName, new HashSet<>());
    }

    private static boolean extendsTypeTransitively(ModelType type, String fullTypeName, Set<String> visited) {
        for (ModelType superType : type.getImplementz()) {
            if (!visited.add(superType.getFullTypeName())) {
                continue;
            }
            if (superType.getFullTypeName().equals(fullTypeName)) {
                return true;
            }
            if (extendsTypeTransitively(superType, fullTypeName, visited)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> generateImplementsList(Model model, Class<?> clazz) {
        List<String> implementz = new ArrayList<>();
        for (Class<?> ifs : clazz.getInterfaces()) {

            String ifsName = model.convertModelTypeToDestination(ifs);

            if (ifsName.startsWith(model.getPackageName())) {
                implementz.add(ifsName);
            } else {
                throw new RuntimeException("FIXME: in type '" + clazz.getName() + "' wrong pkg in impl: " + ifsName);
            }
        }

        return implementz;
    }

    private String generateImplementsString(Model model, Class<?> clazz) {
        List<String> ext3nds = new ArrayList<String>();
        for (Class<?> ifs : clazz.getInterfaces()) {

            String ifsName = model.convertModelTypeToDestination(ifs);

            if (ifsName.startsWith(model.getPackageName())) {
                ext3nds.add(ifsName + genericTypes.arguments(ifs));
            }
        }

        return String.join(",", ext3nds);
    }

    private static String generateBehaviorExtendsString(Model model, Class<?> clazz) {
        List<String> ext3nds = new ArrayList<String>();
        for (Class<?> ifs : clazz.getInterfaces()) {

            String ifsName = model.convertModelTypeToDestination(ifs);

            if (ifsName.startsWith(model.getPackageName())) {
                ext3nds.add(ifsName+".Behavior");
            }
        }

        return String.join(",", ext3nds);
    }


    private String generateVmfTypeIfaceImplementsString(Model model, Class<?> clazz) {
        List<String> ext3nds = new ArrayList<String>();
        for (Class<?> ifs : clazz.getInterfaces()) {

            String ifsName = model.convertModelTypeToDestination(ifs);

            boolean ifsIsImmutable = ifs.getAnnotation(Immutable.class) != null;
            boolean ifsIsInterfaceOnly = ifs.getAnnotation(InterfaceOnly.class) != null;

            if (!ifsIsImmutable && ifsName.startsWith(model.getPackageName())) {
                ext3nds.add("__VMF_TYPE_" + ifs.getSimpleName() + "Impl" + genericTypes.arguments(ifs));
            }

//            if (!ifsIsImmutable && !ifsIsInterfaceOnly && ifsName.startsWith(model.getPackageName())) {
//                ext3nds.add("__VMF_TYPE_" + ifs.getSimpleName() + "Impl" + genericTypes.arguments(ifs));
//            }
        }

        return String.join(",", ext3nds);
    }

    private static String generateWritableImplementsString(Model model, Class<?> clazz) {
        List<String> ext3nds = new ArrayList<String>();
        for (Class<?> ifs : clazz.getInterfaces()) {

            String ifsName = model.convertModelTypeToDestination(ifs);

            if (ifsName.startsWith(model.getPackageName())) {
                ext3nds.add("Writable" + ifs.getSimpleName());
            }
        }

        return String.join(",", ext3nds);
    }

    private String generateReadOnlyImplementsString(Model model, Class<?> clazz) {
        List<String> ext3nds = new ArrayList<String>();
        for (Class<?> ifs : clazz.getInterfaces()) {

            String ifsName = model.convertModelTypeToDestination(ifs);

            if (ifsName.startsWith(model.getPackageName())) {
                ext3nds.add("ReadOnly" + ifs.getSimpleName() + genericTypes.readOnlyArguments(ifs));
            }
        }

        return String.join(",", ext3nds);
    }


    private String generateImmutableImplementsString(Model model, Class<?> clazz) {
        List<String> ext3nds = new ArrayList<String>();
        for (Class<?> ifs : clazz.getInterfaces()) {

            String ifsName = model.convertModelTypeToDestination(ifs);

            if (ifsName.startsWith(model.getPackageName())) {
                if (ifs.getAnnotation(Immutable.class) != null) {
                    ext3nds.add(ifs.getSimpleName() + genericTypes.arguments(ifs));
                } else {
                    ext3nds.add("ReadOnly" + ifs.getSimpleName() + genericTypes.readOnlyArguments(ifs));
                }
            }
        }

        return String.join(",", ext3nds);
    }

    private static String generateExtendsString(Model model, Class<?> clazz) {
        List<String> ext3nds = new ArrayList<String>();
        for (Class<?> ifs : clazz.getInterfaces()) {

            String implClsName = model.convertModelPackageToDestination(ifs.getSimpleName(),
                    TypeUtil.getPackageName(ifs)) + "."
                    + VMFEngineProperties.VMF_IMPL_PKG_EXT + "." + ifs.getSimpleName()
                    + VMFEngineProperties.VMF_IMPL_CLASS_EXT;

            ext3nds.add(implClsName);
        }

        return String.join(",", ext3nds);
    }

    public String getExtendsString() {
        if (ext3ndsString.isEmpty()) {
            return "";
        } else {
            return "extends " + ext3ndsString;
        }
    }

    public String getImplementsString() {

        if (implementzString.isEmpty()) {
            return "";
        } else {
            return ", " + implementzString;
        }
    }

    public String getBehaviorExtendsString() {

        if (behaviorExtendsString.isEmpty()) {
            return "";
        } else {
            return ", " + behaviorExtendsString;
        }
    }

    public String getVmfTypeIfaceImplementzString() {
        if (vmfTypeIfaceImplementzString.isEmpty()) {
            return "";
        } else {
            return ", " + vmfTypeIfaceImplementzString;
        }
    }

    public String getWritableImplementsString() {

        if (writableImplementzString.isEmpty()) {
            return "";
        } else {
            return ", " + writableImplementzString;
        }
    }

    public String getReadOnlyImplementsString() {

        if (readOnlyImplementzString.isEmpty()) {
            return "";
        } else {
            return ", " + readOnlyImplementzString;
        }
    }

    public String getImmutableImplementsString() {

        if (immutableImplementzString.isEmpty()) {
            return "";
        } else {
            return ", " + immutableImplementzString;
        }
    }

    public String getPackageName() {
        return packageName;
    }

    public List<Prop> getProperties() {
        return properties;
    }

    public List<String> getImports() {
        return imports;
    }

    public List<DelegationInfo> getDelegations() {
        return delegations;
    }

    public List<DelegationInfo> getMethodDelegations() {
        return methodDelegations;
    }

    public List<DelegationInfo> getConstructorDelegations() {
        return constructorDelegations;
    }

    /**
     * Indicates whether the {@link java.lang.Object#equals(Object)} is delegated to a custom
     * implementation.
     * @return {@code true} if the {@link java.lang.Object#equals(Object)} is delegated; {@code false}
     * otherwise
     */
    public boolean isEqualsMethodDelegated() {
        return getImplementation().getDelegations().stream().
                filter(d->"equals".equals(d.getMethodName())).
                filter(d->d.getParamTypes().size()==1).
                filter(d->"java.lang.Object".equals(d.getParamTypes().get(0))).
                filter(d->"boolean".equals(d.getReturnType())).count() > 0;
    }

    /**
     * Indicates whether the {@link Object#hashCode()} is delegated to a custom
     * implementation.
     * @return {@code true} if the {@link Object#hashCode()} is delegated; {@code false}
     * otherwise
     */
    public boolean isHashCodeMethodDelegated() {
        return getImplementation().getDelegations().stream().
                filter(d->"hashCode".equals(d.getMethodName())).
                filter(d->d.getParamTypes().isEmpty()).
                filter(d->"int".equals(d.getReturnType())).count() > 0;
    }

    /**
     * Indicates whether the {@link Object#toString()} is delegated to a custom
     * implementation.
     * @return {@code true} if the {@link Object#toString()} is delegated; {@code false}
     * otherwise
     */
    public boolean isToStringMethodDelegated() {
        return getImplementation().getDelegations().stream().
                filter(d->"toString".equals(d.getMethodName())).
                filter(d->d.getParamTypes().isEmpty()).
                filter(d->"java.lang.String".equals(d.getReturnType())).count() > 0;
    }

    /**
     * Indicates whether the {@link java.lang.Object#clone()} is delegated to a custom
     * implementation.
     * @return {@code true} if the {@link java.lang.Object#clone()} is delegated; {@code false}
     * otherwise
     */
    public boolean isCloneMethodDelegated() {
        return getImplementation().getDelegations().stream().
                filter(d->"clone".equals(d.getMethodName())).
                filter(d->d.getParamTypes().isEmpty()).count() > 0;
    }

    public List<ModelType> getImplementz() {
        return implementz;
    }

    public List<ModelType> getAllInheritedTypes() {
        return allInheritedTypes;
    }

    public Implementation getImplementation() {
        return implementation;
    }

    public boolean isImmutable() {
        return immutable;
    }

    public boolean isInterfaceOnly() {
        return interfaceOnly;
    }

    public boolean allInheritedTypesAreInterfaceOnlyWithGettersOnly() {
        return !getAllInheritedTypes().stream().
            filter(t->!t.isInterfaceOnlyWithGettersOnly()).findAny().isPresent();
    }

    public boolean allPropertyTypesAreInterfaceOnlyWithGettersOnlyOrImmutable() {

        // TODO 10.02.2019 with t==null we currently assume immutable (future vmf versions might add 
        // more detailed options for non-model types)
        //
        // only guarantied to be effectively immutable if no delegations
        // are defined
        long numConformingProperties = getImplementation().getProperties().stream().map(p->p.getType()).
        filter(t-> t==null || t.isInterfaceOnlyWithGettersOnly() || t.isImmutable()).count();

        return numConformingProperties == getImplementation().getProperties().size() && getDelegations().isEmpty();

    }


    /** All mutable storage reachable via containment must have a pre-write guard.
     * Check the declarations once at generation, never by walking the live tree. */
    public boolean isAtomicEditSupported() {
        return !isInterfaceOnly() && supportsAtomicEdit(new HashSet<>());
    }

    /** Relationship names that the runtime needs to simulate inverse writes during replay checks. */
    public List<Prop> getReciprocalProperties() {
        return getImplementation().getProperties().stream()
                .filter(p -> p.isCrossRefProperty() && !p.isContained() && !p.isContainer())
                .collect(java.util.stream.Collectors.toList());
    }

    /** Local maintenance consumes scalar assignments and ordinary positional
     * list deltas. Relationship inverses are generated separately. */
    public List<String> getMaintenanceSources() {
        return getImplementation().getProperties().stream()
                .filter(prop -> !prop.isReadOnly() && !prop.isContainer() && !prop.isCrossRefProperty()
                        && !prop.isManagedValues() && !prop.isMapType() && !prop.isReferenceSet()
                        && (prop.isCollectionType() ? prop.isOrdered() && !prop.isUnique() && prop.getUpperBound() == -1
                            : !prop.isContainmentProperty() && prop.getType() == null))
                .map(Prop::getName).collect(java.util.stream.Collectors.toList());
    }

    public boolean hasQueryMethods() {
        return getImplementation().getMethodDelegations().stream().anyMatch(DelegationInfo::isQuery);
    }

    private boolean supportsAtomicEdit(Set<ModelType> visited) {
        if (!visited.add(this)) return true;
        if (isImmutable() || !getTypeParameters().isEmpty()
                || !getImplementation().getConstructorDelegations().isEmpty()
                || !getImplementation().getMethodDelegations().stream().allMatch(DelegationInfo::isQuery)) return false;
        for (var property : getImplementation().getProperties()) {
            if (!property.supportsAtomicEdits()) return false;
            if (!property.isContained()) continue;
            var target = property.getRelationshipTarget();
            if (target == null) return false;
            for (var candidate : getModel().getTypes()) {
                if (!candidate.isInterfaceOnly() && candidate.extendsType(target)
                        && !candidate.supportsAtomicEdit(visited)) return false;
            }
        }
        return true;
    }

    public boolean isInterfaceOnlyWithGettersOnly() {

        boolean iFaceOnlyWithGettersOnly = isInterfaceOnly() 
            && !getImplementation().getProperties().stream().
                filter(p->!p.isGetterOnly()).findAny().isPresent()
            ;

        return iFaceOnlyWithGettersOnly;        
    }

    private static final Map<String, String> primitiveToBoxedTypeNames = Map.of(
            "int", "Integer", "long", "Long", "float", "Float", "double", "Double",
            "boolean", "Boolean", "char", "Character", "byte", "Byte", "short", "Short", "void", "Void");

    public static boolean isPrimitiveType(String typeName) {
        return primitiveToBoxedTypeNames.containsKey(typeName);
    }

    public static String primitiveToBoxedType(String typeName) {
        return primitiveToBoxedTypeNames.getOrDefault(typeName, typeName);
    }

    public Interface getInterface() {
        return iface;
    }

    public ReadOnlyInterface getReadOnlyInterface() {
        return readOnlyInterface;
    }

    public ReadOnlyImplementation getReadOnlyImplementation() {
        return readOnlyImplementation;
    }

    public List<Prop> getPropertiesWithoutCollectionsBasedContainment() {
        return propertiesWithoutCollectionsBasedContainment;
    }

    public static List<Prop> propertiesWithoutCollectionsBasedContainment(ModelType type, List<Prop> properties) {
        Predicate<Prop> isContainmentProp = p -> p.isContainmentProperty();
        Predicate<Prop> isCollectionType = p -> p.getPropType() == PropType.COLLECTION;
        Predicate<Prop> oppositeIsCollectionType = p -> p.isContainmentProperty()
                && p.getContainmentInfo().getOpposite().getPropType() == PropType.COLLECTION;

        return properties.stream().
                filter(p -> isContainmentProp.and(isCollectionType).negate().test(p)).
                //filter(oppositeIsCollectionType.negate()).
                        collect(Collectors.toList());
    }

    public boolean hasReferenceDefaults() {
        return getImplementation().getProperties().stream().anyMatch(Prop::hasReferenceDefault);
    }

    public boolean hasReferenceSets() {
        return getImplementation().getProperties().stream().anyMatch(Prop::isReferenceSet);
    }

    public void initPropIds() {
        int i = 0;
        // System.out.println("!!!Type: " + getTypeName());
        for(Prop p : getImplementation().getProperties()) {
            // System.out.println("  -> !!!p: " + p.getName() + ", id: " + i);
            p.setPropId(i);
            i++;
        }
    }


   /**
     * Determines whether the specified type is contained via {@code @Contains} without opposite.
     * @return {@code true} if the specified type is contained without opposite; {@code false} otherwise
     */
    public boolean isContainedWithoutOpposite() {
        return !getModel().isContainedWithoutOpposite(this);
    }

    /**
     * Determines whether the specified type is contained via {@code @Contains} (with or without opposite).
     * @return {@code true} if the specified type is contained; {@code false} otherwise
     */
    public boolean isContained() {
        return getModel().isContained(this);
    }

    /**
     * Determines whether the specified type is contained via {@code @Contains} with opposite.
     * @return {@code true} if the specified type is contained with opposite; {@code false} otherwise
     */
    public boolean isContainedWithOpposite() {
        return getModel().isContainedWithOpposite(this);
    }

    /**
     * Returns all properties of the model this type belongs to (searches in all properties of all model types) that
     * contain instance of this type (without opposite). This includes types that extend this type.
     * @return properties that match the aforementioned criterions
     */
    public List<Prop> findAllPropsThatContainTypeWithoutOpposite() {
        return getModel().findAllPropsThatContainTypeWithoutOpposite(this);
    }

    /**
     * Returns all properties of the model this type belongs to (searches in all properties of all model types) that
     * contain instance of this type (with opposite). This includes types that extend this type.
     * @return properties that match the aforementioned criterions
     */
    public List<Prop> findAllPropsThatContainTypeWithOpposite() {
        return getModel().findAllPropsThatContainType(this, true);
    }

    /**
     * Returns all properties of the model this type belongs to (searches in all properties of all model types) that
     * contain instance of this type. This includes types that extend this type.
     * @return properties that match the aforementioned criterions
     */
    public List<Prop> findAllPropsThatContainType() {
        List<Prop> result = new ArrayList<>();

        result.addAll(findAllPropsThatContainTypeWithoutOpposite());
        result.addAll(findAllPropsThatContainTypeWithOpposite());

        return result;
    }

    /**
     * Returns all types of the model this type belongs to (searches in all properties of all model types) that
     * contain instance of this type. This includes types that extend this type.
     * @return types that match the aforementioned criterions
     */
    public List<ModelType> findAllTypesThatContainType() {
        return findAllPropsThatContainType().stream().map(p->p.getParent()).distinct().collect(Collectors.toList());
    }

    /**
     * Returns all types of the model this type belongs to (searches in all properties of all model types) that
     * contain instance of this type. This includes types that extend this type.
     * @return types that match the aforementioned criterions
     */
    public List<ModelType> findAllTypesThatContainTypeWithoutOpposite() {
        return findAllPropsThatContainTypeWithoutOpposite().stream().map(p->p.getParent()).distinct().collect(Collectors.toList());
    }

    /**
     * Returns all types of the model this type belongs to (searches in all properties of all model types) that
     * contain instance of this type. This includes types that extend this type.
     * @return types that match the aforementioned criterions
     */
    public List<ModelType> findAllTypesThatContainTypeWithOpposite() {
        return findAllPropsThatContainTypeWithOpposite().stream().map(p->p.getParent()).distinct().collect(Collectors.toList());
    }    

}
