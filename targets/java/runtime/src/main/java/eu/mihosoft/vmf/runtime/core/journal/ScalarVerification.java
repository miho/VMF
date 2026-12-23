/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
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

import eu.mihosoft.vmf.runtime.core.Property;
import eu.mihosoft.vmf.runtime.core.VObject;
import eu.mihosoft.vmf.runtime.core.internal.ReflectImpl;
import eu.mihosoft.vmf.runtime.core.internal.VObjectInternalModifiable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Reuse the last verified ID and edge correspondence. Read both graphs directly:
 * private writes, inverse maintenance and observer edits need not occur in the
 * operation stream. Any lost premise sends the caller back to the full verifier.
 */
final class ScalarVerification {
    private final List<Node> nodes = new ArrayList<>();
    private final List<Field> fields = new ArrayList<>();

    static ScalarVerification fromVerified(Map<String, VObject> live, Map<String, VObject> shadow,
                                           JournalBinding binding) {
        if (!(binding instanceof ModelJournalBinding)) return null;
        var result = new ScalarVerification();
        for (var entry : live.entrySet()) {
            var a = entry.getValue();
            var b = shadow.get(entry.getKey());
            if (!(a instanceof VObjectInternalModifiable) || b == null || a.getClass() != b.getClass()) return null;
            result.nodes.add(new Node((VObjectInternalModifiable) a, (VObjectInternalModifiable) b));
            String idName = ((ModelJournalBinding) binding).idPropertyName(a);
            boolean foundId = false;
            int index = 0;
            for (var p : ReflectImpl.readProperties(a.vmf().reflect())) {
                var q = ReflectImpl.propertyAtOrNamed(b.vmf().reflect(), index++, p.getName());
                var type = p.getType();
                if (type.isMapType() || type.isReferenceSetType() || type.isSetType()) return null;
                boolean id = p.getName().equals(idName);
                if (id) {
                    if (!entry.getKey().equals(p.get()) || !entry.getKey().equals(q.get())) return null;
                    foundId = true;
                }
                if (!type.isModelType() && (type.isListType() || !plain(type.getName()))) return null;
                result.fields.add(new Field(p, q, type.isListType(), type.isModelType() || id));
            }
            if (!foundId) return null;
        }
        return result;
    }

    private static boolean plain(String type) {
        switch (type) {
            case "java.lang.String": case "boolean": case "byte": case "short": case "int":
            case "long": case "float": case "double": case "char": case "java.lang.Boolean":
            case "java.lang.Byte": case "java.lang.Short": case "java.lang.Integer": case "java.lang.Long":
            case "java.lang.Float": case "java.lang.Double": case "java.lang.Character": return true;
            default: return false;
        }
    }

    boolean matches() {
        for (var node : nodes) if (!node.unchanged()) return false;
        for (var field : fields) if (!field.matches()) return false;
        return true;
    }

    private static final class Node {
        final VObjectInternalModifiable live, shadow;
        final Object parent, copyParent;
        final int[] children;

        Node(VObjectInternalModifiable live, VObjectInternalModifiable shadow) {
            this.live = live;
            this.shadow = shadow;
            parent = live._vmf_getContainer();
            copyParent = shadow._vmf_getContainer();
            children = live._vmf_getChildrenIndices().clone();
        }

        boolean unchanged() {
            return parent == live._vmf_getContainer() && copyParent == shadow._vmf_getContainer()
                    && Arrays.equals(children, live._vmf_getChildrenIndices())
                    && Arrays.equals(children, shadow._vmf_getChildrenIndices());
        }
    }

    private static final class Field {
        final Property live, shadow;
        final boolean list, fixed;
        Object left, right;

        Field(Property live, Property shadow, boolean list, boolean fixed) {
            this.live = live;
            this.shadow = shadow;
            this.list = list;
            this.fixed = fixed;
            left = list ? ((List<?>) live.get()).toArray() : live.get();
            right = list ? ((List<?>) shadow.get()).toArray() : shadow.get();
        }

        boolean matches() {
            Object a = live.get(), b = shadow.get();
            if (list) return members(a, left) && members(b, right);
            if (a == left && b == right) return true;
            if (fixed) return false;
            // Boxed comparison preserves the full verifier's NaN and signed-zero rules.
            if (Objects.equals(a, left) && Objects.equals(b, right)) return true;
            if (!Objects.equals(a, b)) return false;
            if (a instanceof String) JournalSupport.requireUnicode((String) a);
            left = a;
            right = b;
            return true;
        }

        private static boolean members(Object value, Object previous) {
            List<?> items = (List<?>) value;
            Object[] sequence = (Object[]) previous;
            if (items.size() != sequence.length) return false;
            for (int i = 0; i < sequence.length; i++) if (items.get(i) != sequence[i]) return false;
            return true;
        }
    }
}
