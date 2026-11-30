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

import eu.mihosoft.vmf.core.PropertyConstraint;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.Property;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.Type;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.ValueType;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.LongFunction;

/**
 * Prepares the {@code _vmf_validate_into} method of a Python class in Java VMF's order: the checks of every
 * effective property in property order (multiplicity first, then the declared value constraints), then the
 * contained children, pushed onto the pending stack last first so that they are validated first to last.
 */
final class PythonValidationRenderModel {
    private PythonValidationRenderModel() {
    }

    /**
     * Adds the validation of a mutable or immutable class to its render data.
     */
    static void prepare(Type type, Type base, Map<String, Object> result) {
        List<String> checks = new ArrayList<>();
        List<String> children = new ArrayList<>();
        statements(type, checks, children);
        List<String> statements = new ArrayList<>(checks);
        statements.addAll(children);
        result.put("emitValidation", base == null || !statements(base).equals(statements));
        result.put("validation", List.copyOf(statements));
    }

    private static List<String> statements(Type type) {
        List<String> statements = new ArrayList<>();
        List<String> children = new ArrayList<>();
        statements(type, statements, children);
        statements.addAll(children);
        return statements;
    }

    private static void statements(Type type, List<String> checks, List<String> children) {
        for (Property property : type.getEffectiveProperties()) {
            String member = PythonRenderModel.propertyName(type, property);
            String modelName = property.getName();
            String arguments = "issues, path, model_path, " + PythonNames.quoted(member) + ", "
                    + PythonNames.quoted(modelName) + ", ";
            addMultiplicity(property, member, arguments, checks);
            ValueType.Kind kind = property.getValueType().getKind();
            if (kind != ValueType.Kind.PARAMETER) {
                for (PropertyConstraint constraint : property.getConstraints()) {
                    checks.add(constraint(kind, constraint, arguments + "self." + member));
                }
            }
            if (property.getKind() == Property.Kind.CONTAINMENT) {
                children.add(0, child(property, member, children.size()));
            }
        }
    }

    /** Like Java VMF, checks the lower bound of every property and the upper bound of collections. */
    private static void addMultiplicity(Property property, String member, String arguments, List<String> checks) {
        boolean collection = property.isCollection();
        if (!collection && property.getValueType().isPrimitive()) {
            return;
        }
        int lower = property.getLowerBound();
        int upper = property.getUpperBound();
        boolean checkUpper = upper == 0 || collection && upper >= 0;
        if (lower == 0 && !checkUpper) {
            return;
        }
        String count = collection ? "self." + member + ".count" : "(0 if self." + member + " is None else 1)";
        checks.add("vmf.check_multiplicity(" + arguments + count + ", " + lower + ", "
                + (checkUpper ? upper : -1) + ")");
    }

    private static String constraint(ValueType.Kind kind, PropertyConstraint constraint, String arguments) {
        switch (constraint.getKind()) {
            case RANGE: {
                String bounds = decimal(constraint.getMin()) + ", " + pyBool(constraint.isMinInclusive()) + ", "
                        + decimal(constraint.getMax()) + ", " + pyBool(constraint.isMaxInclusive());
                if (kind == ValueType.Kind.FLOAT32 || kind == ValueType.Kind.FLOAT64) {
                    return "vmf.check_float_range(" + arguments + ", " + pyBool(kind == ValueType.Kind.FLOAT32) + ", "
                            + limit(kind, constraint.getMin(), constraint.isMinInclusive(), true) + ", "
                            + limit(kind, constraint.getMax(), constraint.isMaxInclusive(), false) + ", " + bounds + ")";
                }
                return "vmf.check_range(" + arguments + ", " + bounds + ")";
            }
            case LENGTH:
                return "vmf.check_length(" + arguments + ", " + constraint.getMinLength() + ", "
                        + constraint.getMaxLength() + ")";
            case PATTERN:
                if (constraint.isPortable()) {
                    return "vmf.check_pattern(" + arguments + ", " + PythonNames.quoted(constraint.getSchemaPattern())
                            + ", " + PythonNames.quoted(constraint.getPattern()) + ")";
                }
                return "vmf.check_bound_pattern(" + arguments + ", "
                        + PythonNames.quoted(constraint.getPatternBindings("python").get(0)) + ", "
                        + PythonNames.quoted(constraint.getPattern()) + ")";
            default:
                throw new IllegalStateException("Unsupported Python validation constraint " + constraint.getKind());
        }
    }

    private static String decimal(String bound) {
        return bound == null ? "None" : PythonNames.quoted(bound);
    }

    private static String pyBool(boolean value) {
        return value ? "True" : "False";
    }

    /**
     * The pending children of one containment property. The member path continues with the Python member name,
     * the model path with the model property name as a JSON pointer segment.
     */
    private static String child(Property property, String member, int number) {
        String pointer = "/" + property.getName().replace("~", "~0").replace("/", "~1");
        String access = "self." + member;
        if (property.isCollection() && !property.isOrdered()) {
            String children = "_vmf_children_" + number;
            return children + " = " + access + ".to_list()\n"
                    + "        for _vmf_idx in range(len(" + children + ") - 1, -1, -1):\n"
                    + "            pending.append((" + children + "[_vmf_idx], f\"{path}" + member
                    + "[{_vmf_idx}].\", f\"{model_path}" + pointer + "/{_vmf_idx}\"))";
        }
        if (property.isCollection()) {
            return "for _vmf_idx in range(" + access + ".count - 1, -1, -1):\n"
                    + "            pending.append((" + access + ".at(_vmf_idx), f\"{path}" + member
                    + "[{_vmf_idx}].\", f\"{model_path}" + pointer + "/{_vmf_idx}\"))";
        }
        String child = "_vmf_child_" + number;
        return child + " = " + access + "\n"
                + "        if " + child + " is not None:\n"
                + "            pending.append((" + child + ", path + " + PythonNames.quoted(member + ".")
                + ", model_path + " + PythonNames.quoted(pointer) + "))";
    }

    /**
     * The lowest (or highest) float or double that satisfies a decimal bound, as a Python float literal.
     */
    private static String limit(ValueType.Kind kind, String bound, boolean inclusive, boolean lower) {
        if (bound == null) {
            return lower ? "float(\"-inf\")" : "float(\"inf\")";
        }
        boolean single = kind == ValueType.Kind.FLOAT32;
        long maxRank = single ? Float.floatToRawIntBits(Float.MAX_VALUE) : Double.doubleToRawLongBits(Double.MAX_VALUE);
        LongFunction<String> decimal = single
                ? rank -> Float.toString(Float.intBitsToFloat(singleBits(rank)))
                : rank -> Double.toString(Double.longBitsToDouble(doubleBits(rank)));
        BigDecimal limit = new BigDecimal(bound);
        long low = -maxRank;
        long high = maxRank;
        while (low <= high) {
            long middle = low + ((high - low) >>> 1);
            int comparison = new BigDecimal(decimal.apply(middle)).compareTo(limit);
            if (comparison < 0 || (comparison == 0 && inclusive != lower)) {
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        long rank = lower ? low : high;
        double value = single ? Float.intBitsToFloat(singleBits(rank)) : Double.longBitsToDouble(doubleBits(rank));
        if (Double.isInfinite(value)) {
            return value > 0 ? "float(\"inf\")" : "float(\"-inf\")";
        }
        return Double.toString(value);
    }

    private static int singleBits(long rank) {
        return rank < 0 ? Integer.MIN_VALUE - (int) rank : (int) rank;
    }

    private static long doubleBits(long rank) {
        return rank < 0 ? Long.MIN_VALUE - rank : rank;
    }
}
