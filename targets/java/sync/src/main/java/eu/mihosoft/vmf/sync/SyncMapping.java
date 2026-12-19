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
package eu.mihosoft.vmf.sync;

import eu.mihosoft.vmf.runtime.core.Change;
import eu.mihosoft.vmf.runtime.core.ModelProperty;
import eu.mihosoft.vmf.runtime.core.VObject;
import eu.mihosoft.vmf.runtime.core.internal.VObjectInternal;
import vjavax.observer.Subscription;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static eu.mihosoft.vmf.sync.Direction.LEFT_TO_RIGHT;
import static eu.mihosoft.vmf.sync.Direction.RIGHT_TO_LEFT;

/**
 * Keyed correspondence between two local containment lists on a single writer.
 * Rules operate on item identity and stable string keys, independently of list order.
 * Conversions and link readers must be pure. A factory supplies a fresh, disconnected
 * item with the requested key. A link writer installs exactly the requested target,
 * or clears the outgoing connection when given null.
 *
 * <p>Planning detects conflicts before any application code writes to either model.
 * If a setter or listener fails, already applied writes remain. Check the models,
 * reconcile explicitly and open a new session.</p>
 *
 * @param <L> left item type
 * @param <R> right item type
 */
public final class SyncMapping<L extends VObject, R extends VObject> {
    // Match Unicode White_Space across targets, including nonbreaking spaces and next line.
    private static final Pattern BLANK = Pattern.compile("\\p{IsWhite_Space}*");
    private final Side<L> left;
    private final Side<R> right;
    private final List<String> keyNames;
    private final Set<String> names = new HashSet<>(Set.of("items"));
    private final List<Field<?, ?>> fields = new ArrayList<>();
    private final List<Connections> links = new ArrayList<>();

    /**
     * Bind two models without changing or observing them.
     * @param leftRoot root of the left graph
     * @param leftItems live owned list of left items
     * @param leftKey stable left key
     * @param createLeft factory for new left items
     * @param rightRoot root of the right graph
     * @param rightItems live owned list of right items
     * @param rightKey stable right key
     * @param createRight factory for new right items
     */
    public SyncMapping(VObject leftRoot, List<L> leftItems, ModelProperty<L, String> leftKey,
                       Function<String, L> createLeft,
                       VObject rightRoot, List<R> rightItems, ModelProperty<R, String> rightKey,
                       Function<String, R> createRight) {
        left = new Side<>(leftRoot, leftItems, leftKey, createLeft);
        right = new Side<>(rightRoot, rightItems, rightKey, createRight);
        if (leftRoot == rightRoot || leftItems == (Object) rightItems) {
            throw new IllegalArgumentException("The mapping requires independent models");
        }
        keyNames = List.of(leftKey.name(), rightKey.name());
    }

    private SyncMapping(SyncMapping<L, R> source) {
        left = source.left;
        right = source.right;
        keyNames = source.keyNames;
        fields.addAll(source.fields);
        links.addAll(source.links);
    }

    /**
     * Map equal scalar values in either direction.
     * @param <V> shared scalar type
     * @param name unique rule identifier
     * @param a left property
     * @param b right property
     * @return this mapping
     */
    public <V> SyncMapping<L, R> field(String name, ModelProperty.Writable<L, V> a, ModelProperty.Writable<R, V> b) {
        return field(name, a, b, Function.identity(), Function.identity());
    }

    /**
     * Map scalar values using explicit conversions. Reverse edits must round-trip.
     * @param <X> left value type
     * @param <Y> right value type
     * @param name unique rule identifier
     * @param a left property
     * @param b right property
     * @param forward left-to-right conversion
     * @param reverse right-to-left conversion
     * @return this mapping
     */
    public <X, Y> SyncMapping<L, R> field(String name, ModelProperty.Writable<L, X> a, ModelProperty.Writable<R, Y> b,
                                          Function<X, Y> forward, Function<Y, X> reverse) {
        return add(new Field<>(name, a, b, forward, Objects.requireNonNull(reverse, "reverse")));
    }

    /**
     * Map a value in the forward direction without inferring an inverse.
     * @param <X> left value type
     * @param <Y> right value type
     * @param name unique rule identifier
     * @param a left property
     * @param b right property
     * @param forward left-to-right conversion
     * @return this mapping
     */
    public <X, Y> SyncMapping<L, R> forward(String name, ModelProperty.Writable<L, X> a, ModelProperty.Writable<R, Y> b,
                                            Function<X, Y> forward) {
        return add(new Field<>(name, a, b, forward, null));
    }

    private SyncMapping<L, R> add(Field<?, ?> field) {
        if (field.a.name().equals(left.key.name()) || field.b.name().equals(right.key.name())
                || fields.stream().anyMatch(f -> f.a.name().equals(field.a.name()) || f.b.name().equals(field.b.name()))) {
            throw new IllegalArgumentException("Keys and scalar properties must each have one mapping");
        }
        left.requireScalar(field.a);
        right.requireScalar(field.b);
        register(field.name);
        fields.add(field);
        return this;
    }

    /**
     * Map at most one directed outgoing connection per item on each side.
     * @param name unique rule identifier
     * @param readLeft all left connections
     * @param writeLeft set or clear the connection at the given left source
     * @param readRight all right connections
     * @param writeRight set or clear the connection at the given right source
     * @return this mapping
     */
    public SyncMapping<L, R> links(String name,
                                   Supplier<? extends Iterable<Link<L>>> readLeft, BiConsumer<L, L> writeLeft,
                                   Supplier<? extends Iterable<Link<R>>> readRight, BiConsumer<R, R> writeRight) {
        var rule = new Connections(name, new Ends<>(readLeft, writeLeft), new Ends<>(readRight, writeRight));
        register(name);
        links.add(rule);
        return this;
    }

    private void register(String name) {
        if (BLANK.matcher(Objects.requireNonNull(name, "name")).matches() || !names.add(name)) {
            throw new IllegalArgumentException("Missing or duplicate rule name: " + name);
        }
    }

    /**
     * Populate an empty destination, resolving all item identities before connecting them.
     * @param direction direction of creation
     * @return applied operations or unresolved issues
     */
    public SyncResult transform(Direction direction) {
        Objects.requireNonNull(direction, "direction");
        var destination = direction == LEFT_TO_RIGHT ? right : left;
        if (!destination.items.isEmpty()) {
            var issue = new SyncIssue("nonempty-target", "items", null, keyNames, destination.root);
            return new SyncResult(List.of(issue), 0, 0);
        }
        return reconcile(direction, Deletion.REJECT);
    }

    /** @return current differences without invoking any factory or writer */
    public SyncResult check() {
        return new Plan(null, Deletion.REJECT, null, null).result(0);
    }

    /**
     * Restore agreement in place with one side authoritative.
     * @param direction authoritative side
     * @param deletion policy for removal of existing target items and connections
     * @return applied operations or unresolved issues
     */
    public SyncResult reconcile(Direction direction, Deletion deletion) {
        return new Plan(Objects.requireNonNull(direction, "direction"), Objects.requireNonNull(deletion, "deletion"),
                null, null).apply();
    }

    /**
     * Start observing an already consistent pair. The session snapshots the current rules.
     * No propagation occurs until flush.
     * @param propagation direction of subsequent edits
     * @param deletion policy for propagated removals
     * @return a session to close when editing is finished
     */
    public SyncSession open(Propagation propagation, Deletion deletion) {
        Objects.requireNonNull(propagation, "propagation");
        Objects.requireNonNull(deletion, "deletion");
        return new SyncMapping<>(this).start(propagation, deletion);
    }

    private SyncSession start(Propagation propagation, Deletion deletion) {
        var initial = new Plan(null, deletion, null, null);
        if (!initial.issues.isEmpty()) throw new IllegalStateException("Reconcile before opening: " + initial.issues);
        var observer = new Observer(propagation, deletion, initial.next);
        return new SyncSession(observer::flush, observer::release);
    }

    private static final class Side<T extends VObject> {
        final VObject root;
        final List<T> items;
        final ModelProperty<T, String> key;
        final Function<String, T> factory;

        Side(VObject root, List<T> items, ModelProperty<T, String> key, Function<String, T> factory) {
            this.root = Objects.requireNonNull(root, "root");
            this.items = Objects.requireNonNull(items, "items");
            this.key = Objects.requireNonNull(key, "key");
            this.factory = Objects.requireNonNull(factory, "factory");
        }

        void requireScalar(ModelProperty.Writable<T, ?> property) {
            for (T item : items) {
                if (item == null) continue;
                var metadata = property.metadata(item);
                if (!metadata.isModelType() && !metadata.isListType() && !metadata.isMapType()
                        && !metadata.isSetType() && !metadata.isReferenceSetType()) return;
                throw new IllegalArgumentException("Expected a scalar property: " + property.name());
            }
            // An empty destination has no bound metadata. Inspect the generated
            // setter without constructing a model prototype or invoking a factory.
            String name = property.name();
            String setter = "set" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
            for (var method : property.ownerType().getMethods()) {
                if (method.getName().equals(setter) && method.getParameterCount() == 1
                        && VObject.class.isAssignableFrom(method.getParameterTypes()[0])) {
                    throw new IllegalArgumentException("Expected a scalar property: " + name);
                }
            }
        }

        @SuppressWarnings("deprecation")
        T create(String id) {
            T item = factory.apply(id);
            // Unnamed containers have no public parent property. Never let a
            // factory silently reparent a live object out of another document.
            if (item == null || !id.equals(key.get(item)) || item instanceof VObjectInternal
                    && ((VObjectInternal) item)._vmf_getContainer() != null) {
                throw new IllegalStateException("Expected a new unattached item with key " + id);
            }
            items.add(item);
            return item;
        }

        int remove(Set<VObject> obsolete) {
            int count = 0;
            for (int i = items.size() - 1; i >= 0; i--) {
                if (obsolete.contains(items.get(i))) {
                    items.remove(i);
                    count++;
                }
            }
            return count;
        }
    }

    private static final class Ends<T extends VObject> {
        final Supplier<? extends Iterable<Link<T>>> read;
        final BiConsumer<T, T> write;

        Ends(Supplier<? extends Iterable<Link<T>>> read, BiConsumer<T, T> write) {
            this.read = Objects.requireNonNull(read, "read");
            this.write = Objects.requireNonNull(write, "write");
        }
    }

    private final class Connections {
        final String name;
        final Ends<L> a;
        final Ends<R> b;

        Connections(String name, Ends<L> a, Ends<R> b) {
            this.name = name;
            this.a = a;
            this.b = b;
        }
    }

    private static final class Values {
        final Object left;
        final Object right;

        Values(Object left, Object right) {
            this.left = left;
            this.right = right;
        }
    }

    // Only the two live identities, previous scalar values and agreed target keys
    // are retained per key. Plans and connection evidence are short-lived.
    private final class Item {
        final String key;
        L a;
        R b;
        final Map<String, Values> values = new HashMap<>();
        final Map<String, String> targets = new HashMap<>();

        Item(String key, L a, R b) {
            this.key = key;
            this.a = a;
            this.b = b;
        }
    }

    private final class Field<X, Y> {
        final String name;
        final ModelProperty.Writable<L, X> a;
        final ModelProperty.Writable<R, Y> b;
        final Function<X, Y> forward;
        final Function<Y, X> reverse;
        final List<String> properties;

        Field(String name, ModelProperty.Writable<L, X> a, ModelProperty.Writable<R, Y> b,
              Function<X, Y> forward, Function<Y, X> reverse) {
            this.name = name;
            this.a = Objects.requireNonNull(a, "left property");
            this.b = Objects.requireNonNull(b, "right property");
            this.forward = Objects.requireNonNull(forward, "forward");
            this.reverse = reverse;
            properties = List.of(a.name(), b.name());
        }

        boolean changed(Item item, Item previous) {
            var agreed = previous.values.get(name);
            return item.a != null && !Objects.equals(a.get(item.a), agreed.left)
                    || item.b != null && !Objects.equals(b.get(item.b), agreed.right);
        }

        void plan(Plan plan, Item item, Item previous) {
            X x = item.a == null ? null : a.get(item.a);
            Y y = item.b == null ? null : b.get(item.b);
            Y converted = item.a == null ? null : forward.apply(x);
            if (item.a != null && item.b != null && Objects.equals(converted, y)) {
                item.values.put(name, new Values(x, y));
                return;
            }
            var old = previous == null ? null : previous.values.get(name);
            var direction = plan.resolve(item, old == null || !Objects.equals(old.left, x),
                    old == null || !Objects.equals(old.right, y));
            if (direction == null) {
                plan.issue(plan.checking() ? "field-difference" : "conflict", name, item, properties);
            } else if (direction == LEFT_TO_RIGHT) {
                item.values.put(name, new Values(x, converted));
                plan.scalars.add(() -> setIfDifferent(b, item.b, converted));
            } else if (reverse == null) {
                plan.issue("one-way", name, item, properties);
            } else {
                X restored = reverse.apply(y);
                if (!Objects.equals(forward.apply(restored), y)) {
                    plan.issue("invalid-reverse", name, item, properties);
                    return;
                }
                item.values.put(name, new Values(restored, y));
                plan.scalars.add(() -> setIfDifferent(a, item.a, restored));
            }
        }
    }

    private static <T extends VObject, V> boolean setIfDifferent(ModelProperty.Writable<T, V> property, T owner, V value) {
        if (Objects.equals(property.get(owner), value)) return false;
        property.set(owner, value);
        return true;
    }

    private final class Index<T extends VObject> {
        final Map<String, T> items = new LinkedHashMap<>();
        final IdentityHashMap<VObject, String> keys = new IdentityHashMap<>();
        final Map<String, Map<String, Link<T>>> outgoing = new HashMap<>();

        Index(Side<T> side, List<SyncIssue> issues) {
            for (T item : side.items) {
                String id = item == null ? null : side.key.get(item);
                if (id == null || BLANK.matcher(id).matches()) {
                    issues.add(new SyncIssue("invalid-key", "items", null, keyNames, item == null ? side.root : item));
                    continue;
                }
                var existing = items.putIfAbsent(id, item);
                if (existing != null) {
                    issues.add(new SyncIssue("duplicate-key", "items", id, keyNames, existing, item));
                }
                keys.put(item, id);
            }
        }

        void read(String rule, Ends<T> ends, Side<T> side, Index<?> other, List<SyncIssue> issues) {
            var edges = new LinkedHashMap<String, Link<T>>();
            var branches = new LinkedHashMap<String, List<Object>>();
            outgoing.put(rule, edges);
            for (var link : ends.read.get()) {
                T source = link == null ? null : link.source();
                T target = link == null ? null : link.target();
                String key = keys.get(source);
                if (key == null || !keys.containsKey(target)) {
                    if (source != null && key == null) key = side.key.get(source);
                    issues.add(new SyncIssue("dangling-link", rule, key, List.of(rule),
                            source, target, link == null ? null : link.connection()));
                    continue;
                }
                var existing = edges.putIfAbsent(key, link);
                if (existing != null) {
                    var evidence = branches.computeIfAbsent(key, ignored -> new ArrayList<>());
                    if (evidence.isEmpty()) {
                        evidence.add(source);
                        evidence.add(other.items.get(key));
                        evidence.add(existing.connection());
                    }
                    evidence.add(link.connection());
                }
            }
            branches.forEach((key, evidence) -> issues.add(new SyncIssue("ambiguous-link", rule, key,
                    List.of(rule), evidence.toArray())));
        }

        String target(String rule, String key) {
            var link = outgoing.get(rule).get(key);
            return link == null ? null : keys.get(link.target());
        }

        Object connection(String rule, String key) {
            var link = outgoing.get(rule).get(key);
            return link == null ? null : link.connection();
        }
    }

    /** A full graph plan or a sparse plan restricted to changed scalar owners. */
    private final class Plan {
        final Direction authority;
        final Deletion deletion;
        final Map<String, Item> previous;
        final Map<String, Item> next = new LinkedHashMap<>();
        final List<SyncIssue> issues = new ArrayList<>();
        final List<Runnable> creations = new ArrayList<>();
        final List<BooleanSupplier> scalars = new ArrayList<>();
        final List<Runnable> connections = new ArrayList<>();
        final Set<VObject> removals = Collections.newSetFromMap(new IdentityHashMap<>());
        Index<L> a;
        Index<R> b;
        int examined;

        Plan(Direction authority, Deletion deletion, Map<String, Item> previous,
             Map<String, Set<Field<?, ?>>> selected) {
            this.authority = authority;
            this.deletion = deletion;
            this.previous = previous;
            if (selected == null) {
                full();
            } else {
                examined = selected.size();
                for (var entry : selected.entrySet()) {
                    String key = entry.getKey();
                    var old = previous.get(key);
                    var item = new Item(key, old.a, old.b);
                    item.values.putAll(old.values);
                    item.targets.putAll(old.targets);
                    next.put(key, item);
                    for (var field : entry.getValue()) field.plan(this, item, old);
                }
            }
        }

        boolean checking() { return authority == null && previous == null; }

        void full() {
            a = new Index<>(left, issues);
            b = new Index<>(right, issues);
            var keys = new LinkedHashSet<>(a.items.keySet());
            keys.addAll(b.items.keySet());
            examined = keys.size();
            if (!issues.isEmpty()) return;
            for (var rule : links) {
                a.read(rule.name, rule.a, left, b, issues);
                b.read(rule.name, rule.b, right, a, issues);
            }
            if (!issues.isEmpty()) return;
            for (String key : keys) {
                var item = new Item(key, a.items.get(key), b.items.get(key));
                var old = previous == null ? null : previous.get(key);
                if ((item.a == null || item.b == null) && !keep(item, old)) continue;
                next.put(key, item);
                for (var field : fields) field.plan(this, item, old);
            }
            // All planned correspondences are known before resolving a cycle or shared target.
            for (var item : next.values()) {
                var old = previous == null ? null : previous.get(item.key);
                for (var rule : links) wire(rule, item, old);
            }
        }

        boolean keep(Item item, Item old) {
            if (checking()) {
                issue("missing-item", "items", item, keyNames);
                return false;
            }
            boolean create = authority == null ? old == null : authority == LEFT_TO_RIGHT ? item.a != null : item.b != null;
            if (create) {
                if (item.a == null) creations.add(() -> item.a = left.create(item.key));
                else creations.add(() -> item.b = right.create(item.key));
                return true;
            }
            if (authority == null) {
                // A delete on one side must not silently erase an edit on the other.
                var survivor = item.a == null ? b : a;
                if (fields.stream().anyMatch(field -> field.changed(item, old))
                        || links.stream().anyMatch(rule -> !Objects.equals(survivor.target(rule.name, item.key),
                                old.targets.get(rule.name)))) {
                    issues.add(new SyncIssue("conflict", "items", item.key, keyNames, old.a, old.b, item.a, item.b));
                    return false;
                }
            }
            if (deletion == Deletion.REJECT) {
                issue("deletion-rejected", "items", item, keyNames);
                return false;
            }
            for (var rule : links) {
                if (a.target(rule.name, item.key) != null) connections.add(() -> rule.a.write.accept(item.a, null));
                if (b.target(rule.name, item.key) != null) connections.add(() -> rule.b.write.accept(item.b, null));
            }
            removals.add(item.a == null ? item.b : item.a);
            return false;
        }

        Direction resolve(Item item, boolean leftChanged, boolean rightChanged) {
            if (authority != null || checking()) return authority;
            if (item.a == null) return RIGHT_TO_LEFT;
            if (item.b == null) return LEFT_TO_RIGHT;
            if (leftChanged == rightChanged) return null;
            return leftChanged ? LEFT_TO_RIGHT : RIGHT_TO_LEFT;
        }

        void wire(Connections rule, Item item, Item old) {
            String x = a.target(rule.name, item.key);
            String y = b.target(rule.name, item.key);
            boolean same = Objects.equals(x, y);
            String agreed = old == null ? null : old.targets.get(rule.name);
            Direction direction = resolve(item, old == null || !Objects.equals(x, agreed),
                    old == null || !Objects.equals(y, agreed));
            if (!same && direction == null) {
                linkIssue(checking() ? "link-difference" : "conflict", rule, item);
                return;
            }
            String target = same || direction == LEFT_TO_RIGHT ? x : y;
            var destination = next.get(target);
            if (target != null && destination == null) {
                // Both inputs were valid, but the other editor deleted the new target.
                linkIssue("conflict", rule, item);
                return;
            }
            item.targets.put(rule.name, target);
            if (same) return;
            if (target == null && deletion == Deletion.REJECT) {
                linkIssue("deletion-rejected", rule, item);
            } else if (direction == LEFT_TO_RIGHT) {
                connections.add(() -> rule.b.write.accept(item.b, destination == null ? null : destination.b));
            } else {
                connections.add(() -> rule.a.write.accept(item.a, destination == null ? null : destination.a));
            }
        }

        void issue(String code, String rule, Item item, List<String> properties) {
            issues.add(new SyncIssue(code, rule, item.key, properties, item.a, item.b));
        }

        void linkIssue(String code, Connections rule, Item item) {
            issues.add(new SyncIssue(code, rule.name, item.key, List.of(rule.name), item.a, item.b,
                    a.connection(rule.name, item.key), b.connection(rule.name, item.key)));
        }

        SyncResult result(int writes) { return new SyncResult(issues, writes, examined); }

        SyncResult apply() {
            if (!issues.isEmpty()) return result(0);
            creations.forEach(Runnable::run);
            int writes = creations.size();
            for (var scalar : scalars) if (scalar.getAsBoolean()) writes++;
            connections.forEach(Runnable::run);
            writes += connections.size();
            if (!removals.isEmpty()) writes += left.remove(removals) + right.remove(removals);
            if (writes != 0 && a != null) verify(next);
            return result(writes);
        }

        void verify(Map<String, Item> expected) {
            // Validate actual outcomes instead of accepting side effects as the next baseline.
            var actual = new Plan(null, Deletion.REJECT, null, null);
            if (!actual.issues.isEmpty() || !actual.next.keySet().equals(expected.keySet())) throw changedDuringWrite();
            for (var item : expected.values()) {
                var current = actual.next.get(item.key);
                if (current.a != item.a || current.b != item.b || !current.targets.equals(item.targets)) {
                    throw changedDuringWrite();
                }
                for (var field : fields) if (field.changed(item, item)) throw changedDuringWrite();
            }
        }
    }

    private static IllegalStateException changedDuringWrite() {
        return new IllegalStateException("Model changed during propagation. Check and reconcile before continuing.");
    }

    private final class Observer {
        final Direction authority;
        final Deletion deletion;
        final Subscription leftSubscription;
        final Subscription rightSubscription;
        final IdentityHashMap<VObject, String> identities = new IdentityHashMap<>();
        final Map<String, Set<Field<?, ?>>> dirty = new LinkedHashMap<>();
        Map<String, Item> baseline;
        boolean structural;

        Observer(Propagation propagation, Deletion deletion, Map<String, Item> initial) {
            authority = propagation == Propagation.BOTH ? null
                    : propagation == Propagation.LEFT_TO_RIGHT ? LEFT_TO_RIGHT : RIGHT_TO_LEFT;
            this.deletion = deletion;
            replace(initial);
            var leftChanges = left.root.vmf().changes();
            var rightChanges = right.root.vmf().changes();
            leftChanges.whenObservationReady(this::checkOpening);
            rightChanges.whenObservationReady(this::checkOpening);
            leftSubscription = leftChanges.addRecursiveListener(change -> observe(change, true));
            try {
                rightSubscription = rightChanges.addRecursiveListener(change -> observe(change, false));
            } catch (RuntimeException | Error failure) {
                leftSubscription.unsubscribe();
                throw failure;
            }
        }

        private void checkOpening() {
            // Only a deferred callback sees a completed subscription. In that case
            // later insertion listeners could still initialize an unobserved child.
            if (rightSubscription != null) structural = true;
        }

        void replace(Map<String, Item> agreement) {
            baseline = agreement;
            identities.clear();
            for (var item : baseline.values()) {
                identities.put(item.a, item.key);
                identities.put(item.b, item.key);
            }
        }

        void observe(Change change, boolean onLeft) {
            if (structural) return;
            String key = identities.get(change.object());
            if (key != null) {
                for (var field : fields) {
                    if ((onLeft ? field.a : field.b).matches(change)) {
                        dirty.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).add(field);
                        return;
                    }
                }
            }
            // Membership, keys, external connection objects and other unmapped
            // changes can affect a user-supplied link reader. Rescan at flush.
            structural = true;
        }

        SyncResult flush() {
            if (!structural && dirty.isEmpty()) return new SyncResult(List.of(), 0, 0);
            var plan = new Plan(authority, deletion, baseline, structural ? null : dirty);
            if (!plan.issues.isEmpty()) return plan.result(0);
            var result = plan.apply();
            if (plan.a != null) {
                replace(plan.next);
            } else {
                // Keep observing during application. A listener can touch an
                // additional owner or restructure the graph while we write.
                if (structural) {
                    var expected = new LinkedHashMap<>(baseline);
                    expected.putAll(plan.next);
                    plan.verify(expected);
                } else {
                    for (var entry : dirty.entrySet()) {
                        var expected = plan.next.getOrDefault(entry.getKey(), baseline.get(entry.getKey()));
                        for (var field : entry.getValue()) {
                            if (field.changed(expected, expected)) throw changedDuringWrite();
                        }
                    }
                }
                baseline.putAll(plan.next);
            }
            dirty.clear();
            structural = false;
            return result;
        }

        void release() {
            try {
                leftSubscription.unsubscribe();
            } finally {
                rightSubscription.unsubscribe();
            }
        }
    }
}
