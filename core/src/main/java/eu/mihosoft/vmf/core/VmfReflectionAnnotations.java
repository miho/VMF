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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Single source of truth for the effective runtime reflection annotations emitted for VMF types
 * and properties across Java, C#, TypeScript, Python, and future code generation targets.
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

    public static final String WIRE_TYPE = "vmf:wire:type";
    public static final String WIRE_TAG = "vmf:wire:tag";
    public static final String PROTOBUF = "vmf:wire:protobuf";
    public static final String WIRE_TYPE_PREFIX = "vmf:wire:type:";
    public static final String WIRE_NAME = "vmf:wire:name";
    public static final String WIRE_NAME_PREFIX = "vmf:wire:name:";
    public static final String LEGACY_WIRE_RENAME = "vmf:jackson:rename";

    public static final Set<String> RESERVED_WIRE_FIELDS = Set.of("@vmf-type", "@vmf-id");
    public static final Set<String> RESERVED_XML_WIRE_FIELDS = Set.of("vmf-type", "vmf-id");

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
        for (Map.Entry<String, String> entry : type.getDeclaredWireTypeNames().entrySet()) {
            result.add(new AnnotationInfo(wireTypeKey(entry.getKey()), entry.getValue()));
        }
        var wire = type.getModel().getWirePlan();
        if (wire != null) {
            String name = type.getTypeName();
            if (!type.isInterfaceOnly()) result.add(new AnnotationInfo(WIRE_TAG, Integer.toString(wire.typeId(name))));
            String layout = wire.variants().containsKey(name) ? "variant" : "direct";
            result.add(new AnnotationInfo(PROTOBUF, layout + (wire.synthetic(name) ? "/synthetic" : "")));
        }
        return List.copyOf(result);
    }

    /** Effective reflection annotations for a VMF property. */
    public static List<AnnotationInfo> forProperty(Prop prop) {
        return forProperty(prop, false);
    }

    /** Effective reflection annotations for a VMF property, accounting for shadowed scalar containment traits. */
    public static List<AnnotationInfo> forProperty(Prop prop, boolean shadowedScalarContainment) {
        return forProperty(prop.getParent(), prop, shadowedScalarContainment);
    }

    public static List<AnnotationInfo> forProperty(ModelType owner, Prop prop, boolean shadowedScalarContainment) {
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
        for (Map.Entry<String, String> entry : prop.getDeclaredWireNames().entrySet()) {
            result.add(new AnnotationInfo(wireNameKey(entry.getKey()), entry.getValue()));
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
        var wire = owner.getModel().getWirePlan();
        if (wire != null) {
            for (var field : wire.fields(owner.getTypeName())) {
                if (!field.property.getName().equals(prop.getName())) continue;
                result.add(new AnnotationInfo(WIRE_TAG, Integer.toString(wire.tag(owner.getTypeName(), field))));
                result.add(new AnnotationInfo(PROTOBUF, wire.metadata(field)));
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

    /** Returns the generic reflection annotation key for a type-level {@link WireName}. */
    public static String wireTypeKey(String format) {
        return format == null || format.isEmpty() ? WIRE_TYPE : WIRE_TYPE_PREFIX + format;
    }

    /** Returns the generic reflection annotation key for a property-level {@link WireName}. */
    public static String wireNameKey(String format) {
        return format == null || format.isEmpty() ? WIRE_NAME : WIRE_NAME_PREFIX + format;
    }

    /** Validates the {@link WireName#format()} identifier (empty = all formats, else {@code [a-z][a-z0-9_-]*}). */
    public static void validateWireFormat(String format, String ownerDescription) {
        if (format == null) {
            throw new IllegalArgumentException("Null @WireName format on " + ownerDescription + ".");
        }
        if (format.isEmpty()) {
            return;
        }
        if (!isValidWireFormat(format)) {
            throw new IllegalArgumentException("Invalid @WireName format '" + format + "' on "
                    + ownerDescription + ": format must be empty or match [a-z][a-z0-9_-]*.");
        }
    }

    /** Validates a {@link WireName#value()} (non-null, non-blank, and XML NCName when {@code format == "xml"}). */
    public static void validateWireNameValue(String value, String format, boolean property, String ownerDescription) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Blank wire name on " + ownerDescription
                    + (format == null || format.isEmpty() ? "." : " (format '" + format + "')."));
        }
        if (property && RESERVED_WIRE_FIELDS.contains(value)) {
            throw new IllegalArgumentException("Reserved wire field name '" + value + "' on " + ownerDescription + ".");
        }
        if (WireName.XML.equals(format)) {
            if (property && RESERVED_XML_WIRE_FIELDS.contains(value)) {
                throw new IllegalArgumentException("Reserved XML wire field name '" + value + "' on "
                        + ownerDescription + ".");
            }
            if (!isXmlNCName(value)) {
                throw new IllegalArgumentException("Invalid XML wire name '" + value + "' on "
                        + ownerDescription + ": XML wire names must be valid XML NCNames.");
            }
        }
    }

    /** Returns an ordered copy with default format ({@code ""}) first followed by named formats in lexical order. */
    public static Map<String, String> orderWireNames(Map<String, String> source) {
        if (source.isEmpty()) {
            return Map.of();
        }
        Map<String, String> ordered = new LinkedHashMap<>();
        if (source.containsKey(WireName.ALL)) {
            ordered.put(WireName.ALL, source.get(WireName.ALL));
        }
        TreeMap<String, String> sortedFormats = new TreeMap<>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            if (!entry.getKey().isEmpty()) {
                sortedFormats.put(entry.getKey(), entry.getValue());
            }
        }
        ordered.putAll(sortedFormats);
        return java.util.Collections.unmodifiableMap(ordered);
    }

    private static boolean isValidWireFormat(String format) {
        char first = format.charAt(0);
        if (first < 'a' || first > 'z') {
            return false;
        }
        for (int i = 1; i < format.length(); i++) {
            char c = format.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** Checks XML 1.0 (5th ed.) NCName syntax (Name without ':'). */
    public static boolean isXmlNCName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        int cp = name.codePointAt(0);
        if (!isXmlNCNameStartChar(cp)) {
            return false;
        }
        for (int i = Character.charCount(cp); i < name.length(); ) {
            cp = name.codePointAt(i);
            if (!isXmlNCNameChar(cp)) {
                return false;
            }
            i += Character.charCount(cp);
        }
        return true;
    }

    private static boolean isXmlNCNameStartChar(int c) {
        return (c >= 'A' && c <= 'Z')
                || c == '_'
                || (c >= 'a' && c <= 'z')
                || (c >= 0xC0 && c <= 0xD6)
                || (c >= 0xD8 && c <= 0xF6)
                || (c >= 0xF8 && c <= 0x2FF)
                || (c >= 0x370 && c <= 0x37D)
                || (c >= 0x37F && c <= 0x1FFF)
                || (c >= 0x200C && c <= 0x200D)
                || (c >= 0x2070 && c <= 0x218F)
                || (c >= 0x2C00 && c <= 0x2FEF)
                || (c >= 0x3001 && c <= 0xD7FF)
                || (c >= 0xF900 && c <= 0xFDCF)
                || (c >= 0xFDF0 && c <= 0xFFFD)
                || (c >= 0x10000 && c <= 0xEFFFF);
    }

    private static boolean isXmlNCNameChar(int c) {
        return isXmlNCNameStartChar(c)
                || c == '-'
                || c == '.'
                || (c >= '0' && c <= '9')
                || c == 0xB7
                || (c >= 0x0300 && c <= 0x036F)
                || (c >= 0x203F && c <= 0x2040);
    }
}
