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

import java.util.ArrayList;
import java.util.List;

/**
 * Single source of truth for the effective runtime reflection annotations emitted for VMF types
 * and properties across Java, C#, TypeScript, and future code generation targets.
 *
 * <p>User {@link Annotation} entries come first in their declared/sorted order, followed by
 * reserved {@code vmf:*} annotations reflecting built-in VMF semantics so every target can inspect
 * model declarations uniformly via {@code annotations()} / {@code annotationByKey("vmf:...")}.</p>
 */
public final class VmfReflectionAnnotations {
    public static final String TYPE_IMMUTABLE = "vmf:type:immutable";
    public static final String TYPE_INTERFACE_ONLY = "vmf:type:interface-only";
    public static final String TYPE_ID_PROPERTY = "vmf:type:id-property";
    public static final String TYPE_EQUALITY = "vmf:type:equality";
    public static final String TYPE_DOC = "vmf:type:doc";
    public static final String TYPE_DELEGATE = "vmf:type:delegate";

    public static final String PROPERTY_ID = "vmf:property:id";
    public static final String PROPERTY_REFERENCE_OPPOSITE = "vmf:property:reference-opposite";
    public static final String PROPERTY_REFERENCE_DEFAULT = "vmf:property:reference-default";
    public static final String PROPERTY_CONTAINMENT_INFO = "vmf:property:containment-info";
    public static final String PROPERTY_DEFAULT = "vmf:property:default";
    public static final String PROPERTY_GETTER_ONLY = "vmf:property:getter-only";
    public static final String PROPERTY_IGNORE_EQUALS = "vmf:property:ignore-equals";
    public static final String PROPERTY_IGNORE_TO_STRING = "vmf:property:ignore-to-string";
    public static final String PROPERTY_DOC = "vmf:property:doc";
    public static final String PROPERTY_SYNC_WITH = "vmf:property:sync-with";
    public static final String PROPERTY_ORDER = "vmf:property:order";

    public static final String COLLECTION_KEY = "vmf:collection:key";

    public static final String CONSTRAINT_REQUIRED = "vmf:constraint:required";
    public static final String CONSTRAINT_MULTIPLICITY = "vmf:constraint:multiplicity";
    public static final String CONSTRAINT_RANGE = "vmf:constraint:range";
    public static final String CONSTRAINT_LENGTH = "vmf:constraint:length";
    public static final String CONSTRAINT_PATTERN = "vmf:constraint:pattern";

    private VmfReflectionAnnotations() {
    }

    /** Effective reflection annotations for a VMF type. */
    public static List<AnnotationInfo> forType(ModelType type) {
        List<AnnotationInfo> result = new ArrayList<>(type.getImplementation().getAnnotations());
        if (type.isImmutable()) {
            result.add(new AnnotationInfo(TYPE_IMMUTABLE, ""));
        }
        if (type.isInterfaceOnly()) {
            result.add(new AnnotationInfo(TYPE_INTERFACE_ONLY, ""));
        }
        type.getIdProperty().ifPresent(idProp -> result.add(new AnnotationInfo(TYPE_ID_PROPERTY, idProp.getName())));
        if (type.hasExplicitEquality()) {
            result.add(new AnnotationInfo(TYPE_EQUALITY, type.getEqualsType().name()));
        }
        if (type.isDocumented()) {
            result.add(new AnnotationInfo(TYPE_DOC, type.getCustomDocumentation()));
        }
        var hooks = type.getImplementation().getConstructorDelegations();
        if (!hooks.isEmpty() && !hooks.get(0).getFullTypeName().isEmpty()) {
            result.add(new AnnotationInfo(TYPE_DELEGATE, hooks.get(0).getFullTypeName()));
        }
        return List.copyOf(result);
    }

    /** Effective reflection annotations for a VMF property. */
    public static List<AnnotationInfo> forProperty(Prop prop) {
        return forProperty(prop, false);
    }

    /** Effective reflection annotations for a VMF property, accounting for shadowed scalar containment traits. */
    public static List<AnnotationInfo> forProperty(Prop prop, boolean shadowedScalarContainment) {
        List<AnnotationInfo> result = new ArrayList<>(prop.getAnnotations());
        boolean containment = prop.isContainmentProperty() && !shadowedScalarContainment;
        if (!containment && (prop.getType() != null || prop.getReferenceInfo() != null)) {
            String opposite = prop.getReferenceInfo() != null && prop.getReferenceInfo().getOpposite() != null
                    ? prop.getReferenceInfo().getOpposite().getName() : "";
            result.add(new AnnotationInfo(PROPERTY_REFERENCE_OPPOSITE, opposite));
        }
        if (prop.hasReferenceDefault()) {
            result.add(new AnnotationInfo(PROPERTY_REFERENCE_DEFAULT, "true"));
        }
        result.add(new AnnotationInfo(PROPERTY_CONTAINMENT_INFO, containmentInfoValue(prop, shadowedScalarContainment)));
        if (prop.isIdProperty()) {
            result.add(new AnnotationInfo(PROPERTY_ID, "true"));
        }
        if (prop.hasDeclaredDefaultValue()) {
            result.add(new AnnotationInfo(PROPERTY_DEFAULT, prop.getDefaultValueAsString()));
        }
        if (prop.isGetterOnly()) {
            result.add(new AnnotationInfo(PROPERTY_GETTER_ONLY, "true"));
        }
        if (prop.isIgnoredForEquals()) {
            result.add(new AnnotationInfo(PROPERTY_IGNORE_EQUALS, "true"));
        }
        if (prop.isIgnoredForToString()) {
            result.add(new AnnotationInfo(PROPERTY_IGNORE_TO_STRING, "true"));
        }
        if (prop.isDocumented()) {
            result.add(new AnnotationInfo(PROPERTY_DOC, prop.getCustomDocumentation()));
        }
        if (prop.getSyncInfo() != null && prop.getSyncInfo().getOpposite() != null) {
            result.add(new AnnotationInfo(PROPERTY_SYNC_WITH, prop.getSyncInfo().getOpposite().getName()));
        }
        if (prop.getDeclaredOrderIndex() != null) {
            result.add(new AnnotationInfo(PROPERTY_ORDER, Integer.toString(prop.getDeclaredOrderIndex())));
        }
        if (prop.isRequired()) {
            result.add(new AnnotationInfo(CONSTRAINT_REQUIRED, "true"));
        }
        if (prop.hasExplicitMultiplicity()) {
            result.add(new AnnotationInfo(CONSTRAINT_MULTIPLICITY, formatMultiplicity(prop)));
        }
        for (PropertyConstraint constraint : prop.getConstraints()) {
            switch (constraint.getKind()) {
                case RANGE:
                    result.add(new AnnotationInfo(CONSTRAINT_RANGE, formatRange(constraint)));
                    break;
                case LENGTH:
                    result.add(new AnnotationInfo(CONSTRAINT_LENGTH, formatLength(constraint)));
                    break;
                case PATTERN:
                    result.add(new AnnotationInfo(CONSTRAINT_PATTERN, constraint.getPattern()));
                    break;
            }
        }
        return List.copyOf(result);
    }

    private static String containmentInfoValue(Prop prop, boolean shadowedScalarContainment) {
        if (shadowedScalarContainment || prop.getContainmentInfo() == null) {
            return "none";
        }
        ContainmentInfo info = prop.getContainmentInfo();
        String opposite = info.getOpposite() != null ? info.getOpposite().getName() : "";
        if (info.getContainmentType() == ContainmentType.CONTAINER) {
            return opposite.isEmpty() ? "container" : "container:" + opposite;
        }
        if (info.getContainmentType() == ContainmentType.CONTAINED) {
            return opposite.isEmpty() ? "contained" : "contained:" + opposite;
        }
        return "none";
    }

    private static String formatMultiplicity(Prop prop) {
        return "lower=" + prop.getLowerBound()
                + ",upper=" + prop.getUpperBound()
                + ",ordered=" + prop.isOrdered()
                + ",unique=" + prop.isUnique();
    }

    private static String formatRange(PropertyConstraint constraint) {
        List<String> parts = new ArrayList<>(4);
        if (constraint.getMin() != null) {
            parts.add("min=" + constraint.getMin());
            parts.add("minInclusive=" + constraint.isMinInclusive());
        }
        if (constraint.getMax() != null) {
            parts.add("max=" + constraint.getMax());
            parts.add("maxInclusive=" + constraint.isMaxInclusive());
        }
        return String.join(",", parts);
    }

    private static String formatLength(PropertyConstraint constraint) {
        if (constraint.getMaxLength() >= 0) {
            return "min=" + constraint.getMinLength() + ",max=" + constraint.getMaxLength();
        }
        return "min=" + constraint.getMinLength();
    }
}
