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

import eu.mihosoft.vmf.runtime.core.internal.AtomicEdit;
import eu.mihosoft.vmf.runtime.core.internal.ChangesImpl;
import eu.mihosoft.vmf.runtime.core.internal.VObjectInternal;
import vjavax.observer.Subscription;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.TreeMap;

/**
 * Incoming non-containment references in a single document. Uses object identity
 * across mutable and read-only views. The supplied root determines the result view.
 */
@SuppressWarnings("deprecation")
public final class VMFReferences {
    private VMFReferences() {}

    /** One occurrence at lookup time. The owner and its bound property remain live. */
    public static final class Usage {
        private final VObject owner;
        private final String propertyName;
        private final int position;

        private Usage(VObject owner, String propertyName, int position) {
            this.owner = owner;
            this.propertyName = propertyName;
            this.position = position;
        }

        // A descriptor can filter occurrences without binding a reflective property for every slot.
        String propertyName() { return propertyName; }
        public VObject getOwner() { return owner; }
        public Property getProperty() { return owner.vmf().reflect().propertyByName(propertyName).orElseThrow(); }

        /** Zero-based slot for a list or ordered set. Empty for scalars and unordered sets. */
        public OptionalInt getPosition() { return position < 0 ? OptionalInt.empty() : OptionalInt.of(position); }
    }

    /**
     * Scans owners in containment order without subscribing. Each occurrence of
     * the target is returned, even if the target is outside the root.
     */
    public static List<Usage> findUsages(VObject root, VObject target) {
        Objects.requireNonNull(root, "root");
        Object key = identity(Objects.requireNonNull(target, "target"));
        var result = new ArrayList<Usage>();
        var seen = new IdentityHashMap<Object, Boolean>();
        var owners = VIterator.of(root, VIterator.IterationStrategy.CONTAINMENT_TREE);
        owners.forEachRemaining(owner -> {
            if (seen.put(identity(owner), true) != null) return;
            references(owner, (value, name, position) -> {
                if (value == key) result.add(new Usage(owner, name, position));
            });
        });
        return List.copyOf(result);
    }

    /** Opens an index for repeated lookups. Close it when the application no longer needs it. */
    public static Index index(VObject root) {
        return new Index(Objects.requireNonNull(root, "root"));
    }

    private static Object identity(VObject object) {
        return VMFIterator.unwrapIfReadOnlyInstanceForIdentityCheck(object);
    }

    private interface Visitor {
        void visit(Object identity, String propertyName, int position);
    }

    private static void references(VObject owner, Visitor visit) {
        var model = (VObjectInternal) owner;
        for (int id : model._vmf_getIndicesOfPropertiesWithModelTypeOrElementTypes()) {
            if (includes(model._vmf_getChildrenIndices(), id) || includes(model._vmf_getParentIndices(), id)) continue;
            String name = model._vmf_getPropertyNames()[id];
            Object value = model._vmf_getPublicPropertyValueById(id);
            if (value instanceof VObject) {
                visit.visit(identity((VObject) value), name, -1);
            } else if (value instanceof Iterable<?>) {
                boolean ordered = !(value instanceof RefSet<?>) || value instanceof OrderedRefSet<?>;
                int index = 0;
                for (Object member : (Iterable<?>) value) {
                    if (member instanceof VObject) visit.visit(identity((VObject) member), name, ordered ? index : -1);
                    index++;
                }
            }
        }
    }

    private static boolean includes(int[] ids, int id) {
        for (int candidate : ids) if (candidate == id) return true;
        return false;
    }

    /**
     * Single-writer index. Query after the mutator returns or at edit completion.
     * Live listeners may run before the index has received the change.
     */
    public static final class Index implements AutoCloseable {
        private VObject root;
        private Subscription subscription;
        private Table table;

        private Index(VObject root) {
            this.root = root;
            var initial = new Table(root);
            // A read-only change stream observes only the wrapped object. Use
            // the underlying stream for invalidation and read through root.
            if (!(root instanceof Immutable)) {
                var changes = ((VObject) identity(root)).vmf().changes();
                subscription = changes.addRecursiveListener(this::changed);
                if (initial.coveredBy(changes)) table = initial;
            } else {
                table = initial;
            }
        }

        private void changed(Change change) {
            if (table == null) return;
            var model = (VObjectInternal) change.object();
            int id = model._vmf_getPropertyIdByName(change.propertyName());
            if (includes(model._vmf_getChildrenIndices(), id)) {
                // Both membership and traversal order may change. Drop detached
                // owners now and coalesce all structural changes until lookup.
                table = null;
            } else if (includes(model._vmf_getIndicesOfPropertiesWithModelTypeOrElementTypes(), id)
                    && !includes(model._vmf_getParentIndices(), id)) {
                table.invalidate(identity(model));
            }
        }

        /** Returns a snapshot of occurrences in the same order as a fresh scan. */
        public List<Usage> findUsages(VObject target) {
            if (root == null) throw new IllegalStateException("Reference index is closed");
            // The cache describes committed values. A rollback sends no invalidation.
            if (AtomicEdit.active()) return VMFReferences.findUsages(root, target);
            Object key = identity(Objects.requireNonNull(target, "target"));
            var current = table;
            if (current == null) {
                current = new Table(root);
                // An insertion listener can read the index, then edit a new child before
                // recursive observation reaches it. Only cache a fully observed tree.
                var changes = ((VObject) identity(root)).vmf().changes();
                if (current.coveredBy(changes)) table = current;
            }
            try {
                current.refresh();
            } catch (RuntimeException | Error failure) {
                table = null;
                throw failure;
            }
            var matches = current.incoming.get(key);
            if (matches == null) return List.of();
            var result = new ArrayList<Usage>();
            matches.values().forEach(result::addAll);
            return List.copyOf(result);
        }

        /** Releases the subscription and all model identities. Safe to call twice. */
        @Override public void close() {
            if (subscription != null) AtomicEdit.requireIdle();
            root = null;
            table = null;
            if (subscription != null) {
                subscription.unsubscribe();
                subscription = null;
            }
        }
    }

    private static final class Owner {
        final VObject view;
        final int order;
        final List<Object> targets = new ArrayList<>();

        Owner(VObject view, int order) {
            this.view = view;
            this.order = order;
        }
    }

    private static final class Table {
        final IdentityHashMap<Object, Owner> owners = new IdentityHashMap<>();
        final IdentityHashMap<Object, TreeMap<Integer, List<Usage>>> incoming = new IdentityHashMap<>();
        final HashSet<Owner> pending = new HashSet<>();

        Table(VObject root) {
            VIterator.of(root, VIterator.IterationStrategy.CONTAINMENT_TREE).forEachRemaining(view -> {
                var owner = new Owner(view, owners.size());
                if (owners.putIfAbsent(identity(view), owner) == null) read(owner);
            });
        }

        boolean coveredBy(Changes changes) {
            if (!(changes instanceof ChangesImpl)) return false;
            for (Object identity : owners.keySet()) {
                if (!(identity instanceof Immutable) && !((ChangesImpl) changes).observesRecursively(identity)) return false;
            }
            return true;
        }

        void read(Owner owner) {
            references(owner.view, (key, name, position) -> {
                var uses = incoming.computeIfAbsent(key, ignored -> new TreeMap<>());
                uses.computeIfAbsent(owner.order, ignored -> {
                    owner.targets.add(key);
                    return new ArrayList<>();
                }).add(new Usage(owner.view, name, position));
            });
        }

        void invalidate(Object identity) {
            var owner = owners.get(identity);
            if (owner == null || !pending.add(owner)) return;
            for (Object key : owner.targets) {
                var uses = incoming.get(key);
                uses.remove(owner.order);
                if (uses.isEmpty()) incoming.remove(key);
            }
            owner.targets.clear();
        }

        void refresh() {
            // Read final values, independent of the delivery order of nested callbacks.
            if (pending.isEmpty()) return;
            pending.forEach(this::read);
            pending.clear();
        }
    }
}
