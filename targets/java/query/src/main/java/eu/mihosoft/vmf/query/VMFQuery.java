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
package eu.mihosoft.vmf.query;

import eu.mihosoft.vmf.runtime.core.Change;
import eu.mihosoft.vmf.runtime.core.Immutable;
import eu.mihosoft.vmf.runtime.core.ModelProperty;
import eu.mihosoft.vmf.runtime.core.ReadOnly;
import eu.mihosoft.vmf.runtime.core.VObject;
import eu.mihosoft.vmf.runtime.core.ValidationIssue;
import vjavax.observer.Subscription;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * An immutable declaration of a live containment query. A filter controls
 * membership. An optional warning is evaluated independently on every candidate.
 * Predicates must be pure functions of the declared value. Use full model
 * validation for rules that depend on additional properties or graph state.
 *
 * @param <T> model type selected from the root and its descendants
 */
public final class VMFQuery<T extends VObject> {
    private final VObject root;
    private final Class<T> type;
    private final Condition<T> filter;
    private final Condition<T> warning;
    private final String code;
    private final String message;

    private VMFQuery(VObject root, Class<T> type, Condition<T> filter, Condition<T> warning,
                     String code, String message) {
        this.root = root;
        this.type = type;
        this.filter = filter;
        this.warning = warning;
        this.code = code;
        this.message = message;
    }

    /**
     * Select objects of this type, including subtypes, in containment order.
     * @param <T> candidate model type
     * @param root original model at the root of the search
     * @param type type of objects to select
     * @return an unfiltered query
     */
    public static <T extends VObject> VMFQuery<T> from(VObject root, Class<T> type) {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(type, "type");
        if (root instanceof ReadOnly || ReadOnly.class.isAssignableFrom(type)) {
            throw new IllegalArgumentException("Observe the original model and its declared type, not a read-only view");
        }
        return new VMFQuery<>(root, type, null, null, null, null);
    }

    /**
     * Declare the one property whose value decides membership.
     * @param <V> property value type
     * @param property dependency on the selected objects
     * @param predicate inclusion test
     * @return a filtered query
     */
    public <V> VMFQuery<T> where(ModelProperty<? super T, V> property, Predicate<? super V> predicate) {
        if (filter != null) throw new IllegalStateException("A filter is already declared");
        return new VMFQuery<>(root, type, new Condition<>(property, predicate), warning, code, message);
    }

    /**
     * Report a property diagnostic wherever the declared value satisfies the predicate.
     * @param <V> property value type
     * @param property dependency and diagnostic location
     * @param predicate test that triggers the warning
     * @param code stable validation rule identifier
     * @param message diagnostic text
     * @return a query with this warning
     */
    public <V> VMFQuery<T> warnWhen(ModelProperty<? super T, V> property, Predicate<? super V> predicate,
                                   String code, String message) {
        if (warning != null) throw new IllegalStateException("A warning is already declared");
        if (Objects.requireNonNull(code, "code").isBlank()) throw new IllegalArgumentException("Blank issue code");
        Objects.requireNonNull(message, "message");
        return new VMFQuery<>(root, type, filter, new Condition<>(property, predicate), code, message);
    }

    /**
     * Evaluate the initial result and subscribe on the model's writer thread.
     * Ordinary changes are synchronous. Explicit edits on this root update once
     * at completion, including edits that leave partial changes after a failure.
     * A throwing predicate closes the observation and propagates the failure.
     * An immutable root produces a fixed result without a subscription.
     * @return the observation to close when no longer needed
     */
    public Live<T> observe() {
        return new Live<>(this);
    }

    private static final class Condition<T extends VObject> {
        final ModelProperty<? super T, ?> property;
        final Predicate<T> predicate;

        <V> Condition(ModelProperty<? super T, V> property, Predicate<? super V> predicate) {
            Objects.requireNonNull(predicate, "predicate");
            this.property = Objects.requireNonNull(property, "property");
            this.predicate = item -> predicate.test(property.get(item));
        }
    }

    /** Net identity changes in containment order. Model objects retain their live identity. */
    public static final class Delta<T extends VObject> {
        private final List<T> added;
        private final List<T> removed;
        private final boolean issuesChanged;

        private Delta(List<Row<T>> added, List<Row<T>> removed, boolean issuesChanged) {
            this.added = ordered(added);
            this.removed = ordered(removed);
            this.issuesChanged = issuesChanged;
        }

        private static <T extends VObject> List<T> ordered(List<Row<T>> rows) {
            rows.sort(Comparator.comparingInt(row -> row.index));
            var result = new ArrayList<T>(rows.size());
            for (var row : rows) result.add(row.item);
            return List.copyOf(result);
        }

        /** @return new members in current traversal order */
        public List<T> added() { return added; }
        /** @return former members in previous traversal order */
        public List<T> removed() { return removed; }
        /** @return whether diagnostics changed, including moves without a membership change */
        public boolean issuesChanged() { return issuesChanged; }
    }

    /** Single-writer observation. Close to release subscriptions, callbacks and model references. */
    public static final class Live<T extends VObject> implements AutoCloseable {
        private static final int FILTER = 1;
        private static final int WARNING = 2;

        private VMFQuery<T> query;
        private Subscription live;
        private Subscription completion;
        private final Map<Class<?>, List<String>> children = new HashMap<>();
        private IdentityHashMap<VObject, Row<T>> rows = new IdentityHashMap<>();
        private List<Row<T>> order = new ArrayList<>();
        private int count;
        private List<T> members;
        private List<ValidationIssue> findings;
        private final List<Registration<T>> listeners = new ArrayList<>();
        private final ArrayDeque<Notification<T>> pending = new ArrayDeque<>();
        private boolean delivering;

        private Live(VMFQuery<T> query) {
            this.query = query;
            var changes = query.root instanceof Immutable ? null : query.root.vmf().changes();
            if (changes != null && changes.isEditing()) throw new IllegalStateException("Observe outside an edit");
            var initial = new Updates<T>();
            reindex(initial);
            count = initial.added.size();
            if (changes == null) return;
            // Observation may itself start in an insertion callback. Only a
            // deferred invocation sees live != null and needs a second pass.
            changes.whenObservationReady(() -> {
                if (live == null) return;
                var refreshed = new Updates<T>();
                refreshed.structural = true;
                refreshed.attachments.add(query.root);
                apply(refreshed);
            });
            live = changes.addRecursiveListener(change -> {
                if (this.query == null || changes.isEditing()) return;
                if (structural(change)) {
                    // Insertion callbacks can still initialize the subtree before
                    // recursive change observation covers its descendants.
                    changes.whenObservationReady(() -> update(List.of(change)));
                } else if (dependencies(change) != 0) {
                    update(List.of(change));
                }
            });
            try {
                completion = changes.afterEdit(batch -> update(batch.changes()));
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        /** @return current membership count without scanning or materializing items */
        public int count() { return count; }

        /** @return a read-only snapshot of current members in containment order */
        public List<T> items() {
            if (members != null) return members;
            var result = new ArrayList<T>(count);
            for (var row : order) if (row.member) result.add(row.item);
            members = List.copyOf(result);
            return members;
        }

        /** @return a read-only snapshot of the declared warning's current diagnostics */
        public List<ValidationIssue> issues() {
            if (findings != null) return findings;
            var result = new ArrayList<ValidationIssue>();
            for (var row : order) if (row.issue != null) result.add(row.issue);
            findings = List.copyOf(result);
            return findings;
        }

        /**
         * Subscribe to subsequent membership or diagnostic changes.
         * @param listener callback invoked synchronously on the writer thread
         * @return a subscription that removes the callback
         */
        public Subscription onChanged(Consumer<? super Delta<T>> listener) {
            if (query == null) throw new IllegalStateException("Observation is closed");
            var registration = new Registration<T>(listeners, Objects.requireNonNull(listener, "listener"));
            listeners.add(registration);
            return registration;
        }

        private boolean structural(Change change) {
            return children.getOrDefault(change.object().getClass(), List.of()).contains(change.propertyName());
        }

        private int dependencies(Change change) {
            if (!rows.containsKey(change.object())) return 0;
            int flags = 0;
            if (query.filter != null && query.filter.property.matches(change)) flags |= FILTER;
            if (query.warning != null && query.warning.property.matches(change)) flags |= WARNING;
            return flags;
        }

        private void update(List<Change> changes) {
            if (query == null) return;
            var updates = new Updates<T>();
            for (var change : changes) {
                if (structural(change)) {
                    updates.structural = true;
                    updates.attached(change);
                }
                int flags = dependencies(change);
                if (flags != 0) updates.dirty.merge(change.object(), flags, (a, b) -> a | b);
            }
            apply(updates);
        }

        private void apply(Updates<T> updates) {
            try {
                if (updates.structural) {
                    reindex(updates);
                } else {
                    // Scalar edits touch only the rows keyed by affected identities.
                    for (var entry : updates.dirty.entrySet()) {
                        var old = rows.get(entry.getKey());
                        var row = evaluate(old.item, old.path, old.index, old, entry.getValue());
                        updates.compare(old, row);
                        rows.put(row.item, row);
                        order.set(row.index, row);
                    }
                }
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
            count += updates.added.size() - updates.removed.size();
            boolean membershipChanged = !updates.added.isEmpty() || !updates.removed.isEmpty();
            if (updates.structural || membershipChanged) members = null;
            if (updates.structural || updates.issuesChanged) findings = null;
            if (!listeners.isEmpty() && (updates.issuesChanged || membershipChanged)) {
                publish(new Delta<>(updates.added, updates.removed, updates.issuesChanged));
            }
        }

        private Row<T> evaluate(T item, String path, int index, Row<T> old, int flags) {
            boolean member = query.filter == null || ((flags & FILTER) != 0
                    ? query.filter.predicate.test(item) : old.member);
            boolean warning = query.warning != null && ((flags & WARNING) != 0
                    ? query.warning.predicate.test(item) : old.issue != null);
            ValidationIssue issue = null;
            if (warning) {
                issue = old != null && old.issue != null && path.equals(old.path) ? old.issue
                        : ValidationIssue.atProperty(item, path, query.warning.property.name(),
                                ValidationIssue.Severity.WARNING, query.code, query.message);
            }
            return new Row<>(item, path, index, member, issue);
        }

        // Rebuild paths only for containment edits. Reuse unchanged predicate results.
        private void reindex(Updates<T> updates) {
            var next = new IdentityHashMap<VObject, Row<T>>();
            var traversal = new ArrayList<Row<T>>();
            var seen = Collections.newSetFromMap(new IdentityHashMap<VObject, Boolean>());
            var stack = new ArrayDeque<Location>();
            stack.push(new Location(query.root, "", false));
            while (!stack.isEmpty()) {
                var location = stack.pop();
                var item = location.item;
                if (!seen.add(item)) continue;
                boolean attached = location.attached || updates.attachments.contains(item);
                if (query.type.isInstance(item)) {
                    var old = rows.get(item);
                    int flags = attached || old == null ? FILTER | WARNING : updates.dirty.getOrDefault(item, 0);
                    var row = evaluate(query.type.cast(item), location.path, traversal.size(), old, flags);
                    updates.compare(old, row);
                    traversal.add(row);
                    next.put(item, row);
                }
                var names = children.computeIfAbsent(item.getClass(), ignored -> childProperties(item));
                if (names.isEmpty()) continue;
                var descendants = new ArrayList<Location>();
                for (String name : names) {
                    Object value = item.vmf().reflect().propertyByName(name).orElseThrow().get();
                    String path = location.path + "/" + name.replace("~", "~0").replace("/", "~1");
                    if (value instanceof VObject) {
                        descendants.add(new Location((VObject) value, path, attached));
                    } else if (value instanceof Iterable<?>) {
                        int index = 0;
                        for (Object child : (Iterable<?>) value) {
                            if (child instanceof VObject) descendants.add(new Location((VObject) child, path + "/" + index, attached));
                            index++;
                        }
                    }
                }
                for (int i = descendants.size() - 1; i >= 0; i--) stack.push(descendants.get(i));
            }
            for (var row : order) if (!next.containsKey(row.item)) updates.compare(row, null);
            rows = next;
            order = traversal;
        }

        private static List<String> childProperties(VObject item) {
            var names = new ArrayList<String>();
            for (var property : item.vmf().reflect().properties()) {
                var containment = property.annotationByKey("vmf:property:containment-info");
                if (containment.isPresent() && containment.get().getValue().startsWith("contained")) {
                    names.add(property.getName());
                }
            }
            return names;
        }

        // A callback may edit the model synchronously. Keep the cache current but
        // finish the earlier delivery before publishing the nested delta.
        private void publish(Delta<T> delta) {
            pending.addLast(new Notification<>(delta, listeners));
            if (delivering) return;
            delivering = true;
            Throwable failure = null;
            try {
                while (!pending.isEmpty()) {
                    var current = pending.removeFirst();
                    for (var registration : current.listeners) {
                        if (registration.listener == null) continue;
                        try {
                            registration.listener.accept(current.delta);
                        } catch (RuntimeException | Error ex) {
                            if (failure == null) failure = ex;
                            else if (failure != ex) failure.addSuppressed(ex);
                        }
                    }
                }
            } finally {
                delivering = false;
            }
            if (failure instanceof RuntimeException) throw (RuntimeException) failure;
            if (failure instanceof Error) throw (Error) failure;
        }

        /** Safe to call repeatedly, including from a callback. Results are empty after close. */
        @Override public void close() {
            if (query == null) return;
            query = null;
            pending.clear();
            for (var registration : listeners) registration.listener = null;
            listeners.clear();
            rows = new IdentityHashMap<>();
            order = List.of();
            members = List.of();
            findings = List.of();
            children.clear();
            count = 0;
            if (live != null) live.unsubscribe();
            if (completion != null) completion.unsubscribe();
            live = completion = null;
        }
    }

    private static final class Notification<T extends VObject> {
        final Delta<T> delta;
        final List<Registration<T>> listeners;

        Notification(Delta<T> delta, List<Registration<T>> listeners) {
            this.delta = delta;
            this.listeners = List.copyOf(listeners);
        }
    }

    private static final class Registration<T extends VObject> implements Subscription {
        final List<Registration<T>> listeners;
        Consumer<? super Delta<T>> listener;

        Registration(List<Registration<T>> listeners, Consumer<? super Delta<T>> listener) {
            this.listeners = listeners;
            this.listener = listener;
        }

        @Override public void unsubscribe() {
            listener = null;
            listeners.remove(this);
        }
    }

    private static final class Location {
        final VObject item;
        final String path;
        final boolean attached;

        Location(VObject item, String path, boolean attached) {
            this.item = item;
            this.path = path;
            this.attached = attached;
        }
    }

    private static final class Row<T extends VObject> {
        final T item;
        final String path;
        final int index;
        final boolean member;
        final ValidationIssue issue;

        Row(T item, String path, int index, boolean member, ValidationIssue issue) {
            this.item = item;
            this.path = path;
            this.index = index;
            this.member = member;
            this.issue = issue;
        }
    }

    private static final class Updates<T extends VObject> {
        final Map<VObject, Integer> dirty = new IdentityHashMap<>(1);
        final Set<VObject> attachments = Collections.newSetFromMap(new IdentityHashMap<>(1));
        final List<Row<T>> added = new ArrayList<>();
        final List<Row<T>> removed = new ArrayList<>();
        boolean structural;
        boolean issuesChanged;

        void compare(Row<T> old, Row<T> row) {
            boolean was = old != null && old.member;
            boolean now = row != null && row.member;
            if (now && !was) added.add(row);
            if (was && !now) removed.add(old);
            if ((old == null ? null : old.issue) != (row == null ? null : row.issue)) issuesChanged = true;
        }

        // A subtree can change outside the observed root between two writes of
        // one edit. Refresh it on reattachment, excluding in-place permutations.
        void attached(Change change) {
            change.propertyChange().ifPresent(delta -> {
                if (delta.newValue() instanceof VObject && delta.newValue() != delta.oldValue()) {
                    attachments.add((VObject) delta.newValue());
                }
            });
            change.listChange().ifPresent(delta -> addedRoots(delta.added().elements(), delta.removed().elements()));
            change.referenceSetChange().ifPresent(delta -> addedRoots(delta.added(), delta.removed()));
        }

        private void addedRoots(Iterable<?> added, Iterable<?> removed) {
            var retained = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
            for (Object item : removed) retained.add(item);
            for (Object item : added) {
                if (item instanceof VObject && !retained.contains(item)) attachments.add((VObject) item);
            }
        }
    }
}
