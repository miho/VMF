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
package eu.mihosoft.vmf.runtime.core.internal;

import eu.mihosoft.vmf.runtime.core.Change;
import eu.mihosoft.vmf.runtime.core.OrderedRefSet;
import eu.mihosoft.vmf.runtime.core.Property;
import eu.mihosoft.vmf.runtime.core.VObject;

import java.util.*;

/** Checks a native step in replay order, without calling setters or copying the graph. */
@SuppressWarnings({"deprecation", "unchecked"})
final class ReplayPlan {
    private final Map<Object, Map<String, Object>> slots = new IdentityHashMap<>();
    private final Map<Object, Object> parents = new IdentityHashMap<>();

    static boolean accepts(List<Change> changes, boolean undo) {
        if (independent(changes, undo)) return true;
        var plan = new ReplayPlan();
        for (int i = 0; i < changes.size(); i++) {
            var change = changes.get(undo ? changes.size() - i - 1 : i);
            if (!plan.accept(change, undo)) return false;
        }
        return true;
    }

    // Each write must still be checked against the live model after earlier callbacks.
    // A single change needs neither a singleton list nor a search for overlapping slots.
    static boolean accepts(NativeChange change, boolean undo) {
        VObject root = change.object();
        if (isRoot(root)) {
            if (change instanceof PropChangeImpl && matchesScalar((PropChangeImpl) change, undo)) return true;
            if (change.getClass() == ListChangeImpl.class
                    && replacementIndex((ListChangeImpl) change, undo) >= 0) return true;
        }
        return new ReplayPlan().accept(change, undo);
    }

    private static boolean isRoot(VObject object) {
        return object instanceof VObjectInternalModifiable && ((VObjectInternal) object)._vmf_getContainer() == null;
    }

    // Distinct slots on one root can be checked in place. A replacement in an
    // unkeyed containment list can only detach a member or attach it to the
    // same list. No slot shift, key change or transfer between owners is possible.
    // Bound the pairwise check and use the projected state for everything else.
    private static boolean independent(List<Change> changes, boolean undo) {
        if (changes.isEmpty() || changes.size() > 8 || !(changes.get(0) instanceof NativeChange)) return false;
        var root = changes.get(0).object();
        if (!isRoot(root)) return false;
        List<?> list = null;
        for (int i = 0; i < changes.size(); i++) {
            var change = changes.get(i);
            if (!(change instanceof NativeChange) || change.object() != root) return false;
            if (change instanceof PropChangeImpl) {
                String name = change.propertyName();
                for (int j = 0; j < i; j++) if (name.equals(changes.get(j).propertyName())) return false;
                if (!matchesScalar((PropChangeImpl) change, undo)) return false;
            } else if (change.getClass() == ListChangeImpl.class) {
                var delta = (ListChangeImpl) change;
                if (list != null && list != delta.list) return false;
                int at = replacementIndex(delta, undo);
                if (at < 0) return false;
                list = delta.list;
                for (int j = 0; j < i; j++) {
                    var earlier = changes.get(j);
                    if (earlier instanceof ListChangeImpl && ((ListChangeImpl) earlier).evt.added().indices()[0] == at)
                        return false;
                }
            } else return false;
        }
        return true;
    }

    private static boolean matchesScalar(PropChangeImpl scalar, boolean undo) {
        if (scalar.oldValue() instanceof VObject || scalar.newValue() instanceof VObject) return false;
        var source = (VObjectInternal) scalar.object();
        int id = source._vmf_getPropertyIdByName(scalar.propertyName());
        return id >= 0 && same(source._vmf_getPropertyValueById(id), undo ? scalar.newValue() : scalar.oldValue());
    }

    // Return the checked slot, or -1 if replay must project the list and its ownership.
    private static int replacementIndex(ListChangeImpl delta, boolean undo) {
        if (!(delta.list instanceof ContainmentList)) return -1;
        var list = (ContainmentList<?>) delta.list;
        var root = delta.object();
        if (list.containingModel() != root || list.keys != null || !delta.evt.wasSet()
                || delta.evt instanceof ContainmentList.RangeChange) return -1;
        var from = undo ? delta.evt.added() : delta.evt.removed();
        var to = undo ? delta.evt.removed() : delta.evt.added();
        if (from.indices().length != 1 || to.indices().length != 1
                || from.elements().size() != 1 || to.elements().size() != 1) return -1;
        int at = from.indices()[0];
        if (at != to.indices()[0] || at < 0 || at >= list.size()) return -1;
        Object current = list.get(at), next = to.elements().get(0);
        if (current != from.elements().get(0) || !(current instanceof VObjectInternalModifiable)
                || ((VObjectInternal) current)._vmf_getContainer() != root
                || !(next instanceof VObjectInternalModifiable) || next == root) return -1;
        var owner = ((VObjectInternal) next)._vmf_getContainer();
        if (owner != null && (owner != root || !list.containsIdentity(next))) return -1;
        return at;
    }

    private static boolean same(Object a, Object b) {
        return a instanceof VObject || b instanceof VObject ? a == b : Objects.equals(a, b);
    }

    private Object parent(Object child) {
        if (parents.containsKey(child)) return parents.get(child);
        return child instanceof VObjectInternalModifiable ? ((VObjectInternal) child)._vmf_getContainer() : null;
    }

    private static boolean hasIdentity(List<?> list, Object child) {
        for (Object current : list) if (current == child) return true;
        return false;
    }

    private boolean transfer(Object source, List<?> removed, List<?> added, List<?> retained) {
        // Ordinary owning lists can contain the same identity in multiple positions.
        var seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Object child : removed) {
            if (!(child instanceof VObjectInternalModifiable) || !seen.add(child) || hasIdentity(retained, child)) continue;
            if (parent(child) != source) return false;
            parents.put(child, null);
        }
        seen.clear();
        for (Object child : added) {
            if (!(child instanceof VObjectInternalModifiable) || !seen.add(child)) continue;
            Object old = parent(child);
            if (old != null && (old != source || !hasIdentity(retained, child))) return false;
            for (Object ancestor = source; ancestor != null; ancestor = parent(ancestor)) {
                if (ancestor == child) return false;
            }
            parents.put(child, source);
        }
        return true;
    }

    private boolean keys(List<?> values, String name) {
        var models = Collections.newSetFromMap(new IdentityHashMap<>());
        var scalars = new HashSet<>();
        for (Object obj : values) {
            if (!(obj instanceof VObjectInternal)) return false;
            var entry = (VObjectInternal) obj;
            var state = slots.get(entry);
            var key = state != null && state.containsKey(name) ? state.get(name)
                    : entry._vmf_getPropertyValueById(entry._vmf_getPropertyIdByName(name));
            if (key == null || !(key instanceof VObject ? models : scalars).add(ReferenceCollections.identity(key))) return false;
        }
        return true;
    }

    private boolean keyChange(Object child, String name) {
        Object owner = parent(child);
        if (!(owner instanceof VObjectInternal)) return true;
        var model = (VObjectInternal) owner;
        for (int id : model._vmf_getChildrenIndices()) {
            Object value = model._vmf_getPropertyValueById(id);
            var list = ReferenceCollections.containment(value);
            if (list == null || list.keys == null || !list.keys.property().equals(name)) continue;
            var properties = slots.get(owner);
            String member = model._vmf_getPropertyNames()[id];
            List<?> entries = properties != null && properties.containsKey(member) ? (List<?>) properties.get(member) : list;
            if (hasIdentity(entries, child) && !keys(entries, name)) return false;
        }
        return true;
    }

    private boolean accept(Change change, boolean undo) {
        if (change instanceof MaintainedChange) {
            var parts = ((MaintainedChange) change).parts;
            for (int n = 0; n < parts.size(); n++)
                if (!accept(parts.get(undo ? parts.size() - 1 - n : n), undo)) return false;
            return true;
        }
        if (!(change instanceof NativeChange)) return undo ? change.isUndoable() : change.isRedoable();
        if (!(change.object() instanceof VObjectInternalModifiable)) return false;
        var source = (VObjectInternal) change.object();
        String name = change.propertyName();
        int id = source._vmf_getPropertyIdByName(name);
        if (id < 0) return false;
        var state = slots.computeIfAbsent(source, ignored -> new HashMap<>());
        boolean owns = false;
        for (int child : source._vmf_getChildrenIndices()) if (child == id) owns = true;
        if (change instanceof PropChangeImpl) {
            var scalar = (PropChangeImpl) change;
            Object expected = undo ? scalar.newValue() : scalar.oldValue();
            Object next = undo ? scalar.oldValue() : scalar.newValue();
            Object current = state.containsKey(name) ? state.get(name) : source._vmf_getPropertyValueById(id);
            if (!same(current, expected)) {
                // A primary list removal can clear its scalar opposite before the following assignment.
                var prior = scalar.precedingRemoval;
                if (undo || prior == null || prior.object() != current || !slots.containsKey(current)) return false;
                var projected = slots.get(current).get(prior.propertyName());
                if (!(projected instanceof List) || hasIdentity((List<?>) projected, source)) return false;
            }
            if (owns && !transfer(source, Collections.singletonList(expected), Collections.singletonList(next), List.of())) return false;
            if (!owns && (current instanceof VObject || next instanceof VObject)
                    && !opposites(source, name, null, Collections.singletonList(current), Collections.singletonList(next))) return false;
            state.put(name, next);
            return keyChange(source, name);
        }
        Property property = change.object().vmf().reflect().propertyByName(name).orElseThrow();
        int upper = property.getMultiplicity().getUpper();
        if (change instanceof MapChangeImpl) {
            var event = change.mapChange().orElseThrow();
            var map = (Map<Object, Object>) state.computeIfAbsent(name, k -> new HashMap<>(event.source()));
            var removed = (undo ? event.added() : event.removed()).entries();
            var added = (undo ? event.removed() : event.added()).entries();
            for (var entry : removed.entrySet()) {
                if (!map.containsKey(entry.getKey()) || !same(map.remove(entry.getKey()), entry.getValue())) return false;
            }
            for (var entry : added.entrySet()) {
                if (map.containsKey(entry.getKey())) return false;
                map.put(entry.getKey(), entry.getValue());
            }
            return upper < 0 || map.size() <= upper;
        }
        if (change instanceof SetChangeImpl) {
            var event = change.setChange().orElseThrow();
            if (event.source().isReadOnly()) return false;
            var set = (Set<Object>) state.computeIfAbsent(name, k -> new HashSet<>(event.source()));
            for (Object v : undo ? event.added() : event.removed()) if (!set.remove(v)) return false;
            for (Object v : undo ? event.removed() : event.added()) if (!set.add(v)) return false;
            return upper < 0 || set.size() <= upper;
        }
        var delta = (ListChangeImpl) change;
        var items = (List<Object>) state.computeIfAbsent(name, k -> new ArrayList<>(delta.list));
        List<?> removed, added;
        int[] positions = null;
        if (delta instanceof RefSetChangeImpl && !(((RefSetChangeImpl) delta).source() instanceof OrderedRefSet)) {
            var refs = (RefSetChangeImpl) delta;
            if (refs.source().isReadOnly()) return false;
            removed = undo ? refs.added() : refs.removed();
            added = undo ? refs.removed() : refs.added();
            for (Object value : removed) if (!items.removeIf(item -> item == value)) return false;
        } else {
            var from = undo ? delta.evt.added() : delta.evt.removed();
            var to = undo ? delta.evt.removed() : delta.evt.added();
            removed = from.elements();
            added = to.elements();
            positions = to.indices();
            if (removed.isEmpty() && items.size() != delta.insertionSize) return false;
            if (from.indices().length != removed.size() || positions.length != added.size()) return false;
            for (int i = removed.size() - 1; i >= 0; --i) {
                int at = from.indices()[i];
                if (at < 0 || at >= items.size() || !same(items.remove(at), removed.get(i))) return false;
            }
        }
        if (owns && !transfer(source, removed, added, items)) return false;
        for (int i = 0; i < added.size(); i++) {
            int at = positions == null ? items.size() : positions[i];
            if (at < 0 || at > items.size()) return false;
            items.add(at, added.get(i));
        }
        if (delta instanceof RefSetChangeImpl || ReferenceCollections.isReferenceList(delta.list)) {
            var unique = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Object item : items) if (!unique.add(item)) return false;
        }
        if (ManagedValues.isOrderedSet(delta.list) && new HashSet<>(items).size() != items.size()) return false;
        if (!owns && upper >= 0 && items.size() > upper) return false;
        if (!owns && !opposites(source, name, items, removed, added)) return false;
        return property.getKeyPropertyName().map(key -> keys(items, key)).orElse(true);
    }

    // Replay invokes only the primary setters. Their inverse writes also affect
    // the preconditions of later changes in this same step. Project those slots
    // by identity without invoking a setter or accepting an occupied endpoint.
    @SuppressWarnings("unchecked")
    private boolean opposites(VObjectInternal owner, String name, List<?> items, List<?> removed, List<?> added) {
        String opposite = owner._vmf_getReferenceOpposite(name);
        if (opposite == null) return true;
        var deltas = new IdentityHashMap<Object, Integer>();
        for (Object target : removed) if (target != null) deltas.merge(target, -1, Integer::sum);
        for (Object target : added) if (target != null) deltas.merge(target, 1, Integer::sum);
        boolean unique = items == null || ReferenceCollections.isReferenceList(
                owner._vmf_getPropertyValueById(owner._vmf_getPropertyIdByName(name)));
        for (var entry : deltas.entrySet()) {
            int delta = entry.getValue();
            if (delta == 0) continue;
            var target = (VObjectInternal) entry.getKey();
            if (target == owner && name.equals(opposite)) continue;
            int id = target._vmf_getPropertyIdByName(opposite);
            if (id < 0) return false;
            var fields = slots.computeIfAbsent(target, ignored -> new HashMap<>());
            Object live = target._vmf_getPropertyValueById(id);
            if (live instanceof List) {
                var links = (List<Object>) fields.computeIfAbsent(opposite, ignored -> new ArrayList<>((List<?>) live));
                if (unique || ReferenceCollections.isReferenceList(live)) {
                    if (delta < 0 && items != null && hasIdentity(items, target)) continue;
                    if (delta < 0) {
                        if (!links.removeIf(value -> value == owner)) return false;
                    } else if (!hasIdentity(links, owner)) links.add(owner);
                } else {
                    for (; delta < 0; delta++) {
                        int index = 0;
                        while (index < links.size() && links.get(index) != owner) index++;
                        if (index == links.size()) return false;
                        links.remove(index);
                    }
                    for (; delta > 0; delta--) links.add(owner);
                }
            } else {
                Object current = fields.getOrDefault(opposite, live);
                if (delta < 0 && current != owner || delta > 0 && current != null && current != owner) return false;
                fields.put(opposite, delta > 0 || items != null && hasIdentity(items, target) ? owner : null);
            }
        }
        return true;
    }
}
