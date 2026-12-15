/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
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
package eu.mihosoft.vmf.core.codegen;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import static eu.mihosoft.vmf.core.codegen.ProtobufWirePlan.snake;

/** Reject naming and representation conflicts before any schema or lock is written. */
public final class ProtobufCapabilities {
    private ProtobufCapabilities() {}

    public static void validate(ProtobufWirePlan plan) {
        Set<String> symbols = new HashSet<>();
        for (var entry : plan.enums().entrySet()) {
            String name = entry.getKey();
            claim(symbols, name, name);
            claim(symbols, enumValue(name, "UNSPECIFIED"), name);
            for (String constant : entry.getValue().keySet()) claim(symbols, enumValue(name, constant), name);
        }
        for (var type : plan.model().getTypes()) {
            String name = plan.name(type);
            if (!type.isInterfaceOnly()) claim(symbols, name, type.getName());
            var members = plan.variants().get(type.getName());
            if (members != null) {
                claim(symbols, name + "Variant", type.getName());
                Set<String> alternatives = new HashSet<>(Set.of("value"));
                for (var member : members) claim(alternatives, snake(plan.name(member)), member.getName());
            }
        }
        for (var type : plan.model().getTypes()) {
            Set<String> names = new HashSet<>();
            Set<String> normalized = new HashSet<>();
            for (var f : plan.fields(type.getName())) {
                String label = type.getName() + "." + f.property.getName();
                String key = f.name.replace("_", "").toLowerCase(Locale.ROOT);
                if (f.name.matches("_?vmf_.*") || key.equals("vmfid") || key.equals("vmfref") || key.equals("vmfcleared")
                        || !normalized.add(key)) throw invalid(label, f.name);
                claim(names, f.name, label);
                if (f.key != null || f.shape.equals("nullable")) {
                    String nested = nestedName(f);
                    if (symbols.contains(nested)) throw invalid(label, nested);
                    claim(names, nested, label);
                }
            }
        }
    }

    private static void claim(Set<String> names, String name, String label) {
        if (!name.matches("[a-zA-Z_][a-zA-Z0-9_]*") || !names.add(name)) throw invalid(label, name);
    }

    private static IllegalArgumentException invalid(String label, String name) {
        return new IllegalArgumentException(label + ": invalid, reserved or ambiguous Protobuf identifier '"
                + name + "'. Choose @WireName(format = WireName.PROTOBUF, value = ...)");
    }

    public static String nestedName(ProtobufWirePlan.Field f) {
        var result = new StringBuilder();
        for (String word : f.name.split("_")) {
            if (!word.isEmpty()) result.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return result + (f.key == null ? "Element" : "Entry");
    }

    public static String enumValue(String name, String constant) {
        return snake(name).toUpperCase(Locale.ROOT) + "_" + constant.toUpperCase(Locale.ROOT);
    }
}
