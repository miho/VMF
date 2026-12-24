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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Identifier conversion, escaping, quoting, and C3 MRO helpers for the Python backend. */
final class PythonNames {
    private static final Pattern PORTABLE_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern RESERVED_PATH_COMPONENT = Pattern.compile(
            "(?i:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])");
    private static final Set<String> PYTHON_KEYWORDS = Set.of(
            "False", "None", "True", "and", "as", "assert", "async", "await", "break", "class",
            "continue", "def", "del", "elif", "else", "except", "finally", "for", "from", "global",
            "if", "import", "in", "is", "lambda", "nonlocal", "not", "or", "pass", "raise",
            "return", "try", "while", "with", "yield");

    static final Set<String> RESERVED_MEMBERS = Set.of(
            "self", "cls", "vmf", "validate", "require_valid", "content_equals", "content_hash_code", "deep_copy",
            "vmf_changes", "as_read_only", "vmf_type", "replace_behavior");

    static final Set<String> RESERVED_TOP_LEVEL = Set.of(
            "ModelSnapshot", "ModelBindings", "install_model_bindings", "vmf");

    private PythonNames() {
    }

    /** Converts a camelCase or PascalCase logical model identifier to PEP 8 {@code snake_case}. */
    static String toSnakeCase(String name) {
        if (name.isEmpty()) {
            return name;
        }
        StringBuilder out = new StringBuilder(name.length() + 4);
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isUpperCase(c)) {
                boolean prevLowerOrDigit = i > 0
                        && (Character.isLowerCase(name.charAt(i - 1)) || Character.isDigit(name.charAt(i - 1)));
                boolean prevUpperAndNextLower = i > 0 && Character.isUpperCase(name.charAt(i - 1))
                        && i + 1 < name.length() && Character.isLowerCase(name.charAt(i + 1));
                if ((prevLowerOrDigit || prevUpperAndNextLower) && out.length() > 0
                        && out.charAt(out.length() - 1) != '_') {
                    out.append('_');
                }
                out.append(Character.toLowerCase(c));
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /** Converts a logical property, method, or parameter name into a safe PEP 8 Python identifier. */
    static String memberName(String modelName, String declaration) {
        String raw = checkedIdentifier(modelName, declaration);
        if (raw.startsWith("_vmf") || raw.startsWith("__")) {
            throw invalidName(declaration, raw, "uses a reserved Python/VMF prefix");
        }
        String snake = toSnakeCase(raw);
        return PYTHON_KEYWORDS.contains(snake) ? snake + "_" : snake;
    }

    /** Converts a parameter name into a safe PEP 8 Python identifier, avoiding {@code self} and {@code caller}. */
    static String parameterName(String modelName, String declaration) {
        String name = memberName(modelName, declaration);
        if (name.equals("self") || name.equals("caller") || name.equals("args")) {
            return name + "_";
        }
        return name;
    }

    /** Keyed containment lookup name: {@code find_<property>_by_<key>}. */
    static String lookupName(String propertyModelName, String keyModelName, String declaration) {
        String prop = toSnakeCase(checkedIdentifier(propertyModelName, declaration));
        String key = toSnakeCase(checkedIdentifier(keyModelName, declaration + " key"));
        return "find_" + prop + "_by_" + key;
    }

    /** PascalCase Python class identifier. */
    static String typeIdentifier(String name, String declaration) {
        String identifier = checkedIdentifier(name, declaration);
        String pascal = Character.toUpperCase(identifier.charAt(0)) + identifier.substring(1);
        if (PYTHON_KEYWORDS.contains(pascal) || pascal.startsWith("_vmf") || pascal.startsWith("__")) {
            throw invalidName(declaration, pascal, "is not a valid Python class name");
        }
        return pascal;
    }

    /** Validates one package/namespace path segment as a valid Python namespace package directory. */
    static String namespacePart(String name, String namespace) {
        String declaration = "namespace " + namespace;
        String part = checkedIdentifier(name, declaration);
        if (PYTHON_KEYWORDS.contains(part) || RESERVED_PATH_COMPONENT.matcher(part).matches()) {
            throw invalidName(declaration, part, "is not a portable Python package directory name");
        }
        return part;
    }

    static String checkedIdentifier(String name, String declaration) {
        if (!PORTABLE_IDENTIFIER.matcher(name).matches()) {
            throw invalidName(declaration, name, "must be a valid Python identifier");
        }
        return name;
    }

    static IllegalArgumentException invalidName(String declaration, String name, String reason) {
        return new IllegalArgumentException("Cannot generate Python for " + declaration
                + ": name '" + name + "' " + reason);
    }

    /** Encodes a Java string as a Python double-quoted string literal. */
    static String quoted(String text) {
        StringBuilder escaped = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char value = text.charAt(i);
            if (value == '"' || value == '\\') {
                escaped.append('\\').append(value);
            } else if (value == '\n') {
                escaped.append("\\n");
            } else if (value == '\r') {
                escaped.append("\\r");
            } else if (value == '\t') {
                escaped.append("\\t");
            } else if (value < 0x20 || Character.isSurrogate(value) || value == '\u2028' || value == '\u2029') {
                escaped.append(String.format(Locale.ROOT, "\\u%04x", (int) value));
            } else {
                escaped.append(value);
            }
        }
        return escaped.append('"').toString();
    }

    /** Formats a Python tuple literal (adding the trailing comma for 1-element tuples). */
    static String tupleLiteral(List<String> elements) {
        if (elements.isEmpty()) {
            return "()";
        }
        if (elements.size() == 1) {
            return "(" + elements.get(0) + ",)";
        }
        return "(" + String.join(", ", elements) + ")";
    }

    /**
     * Computes Python's C3 MRO linearization for {@code cls} with direct bases {@code bases},
     * given previously computed MROs of all base classes. Returns empty if C3 linearization fails.
     */
    static Optional<List<String>> c3Linearize(String cls, List<String> bases, Map<String, List<String>> mros) {
        List<List<String>> seqs = new ArrayList<>();
        for (String base : bases) {
            List<String> parentMro = mros.get(base);
            if (parentMro == null) {
                return Optional.empty();
            }
            seqs.add(new ArrayList<>(parentMro));
        }
        if (!bases.isEmpty()) {
            seqs.add(new ArrayList<>(bases));
        }
        List<String> result = new ArrayList<>();
        result.add(cls);
        while (true) {
            seqs.removeIf(List::isEmpty);
            if (seqs.isEmpty()) {
                return Optional.of(List.copyOf(result));
            }
            String candidate = null;
            for (List<String> seq : seqs) {
                String head = seq.get(0);
                boolean inTail = false;
                for (List<String> other : seqs) {
                    for (int i = 1; i < other.size(); i++) {
                        if (other.get(i).equals(head)) {
                            inTail = true;
                            break;
                        }
                    }
                    if (inTail) {
                        break;
                    }
                }
                if (!inTail) {
                    candidate = head;
                    break;
                }
            }
            if (candidate == null) {
                return Optional.empty();
            }
            result.add(candidate);
            String chosen = candidate;
            for (List<String> seq : seqs) {
                if (!seq.isEmpty() && seq.get(0).equals(chosen)) {
                    seq.remove(0);
                }
            }
        }
    }
}
