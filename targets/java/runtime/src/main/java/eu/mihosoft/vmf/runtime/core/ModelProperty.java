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
package eu.mihosoft.vmf.runtime.core;

import eu.mihosoft.vcollections.VMap;
import eu.mihosoft.vmf.runtime.core.internal.VObjectInternal;
import vjavax.observer.Subscription;

import java.lang.invoke.MethodType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * An unbound, typed property from a generated model's {@code Properties} class.
 * The generated getter and setter references never capture a model instance.
 * The declaration id uses the declaring model type and logical property name.
 * The owner restricts access to the effective declaration, including inherited
 * specializations and read-only views. Constructors are for generated code.
 *
 * @param <O> the model type or read-only projection exposing the property
 * @param <V> the type returned by its getter
 */
public class ModelProperty<O extends VObject, V> {
    private final Class<? extends VObject> owner;
    private final String declarationId;
    private final String name;
    private final Function<O, V> getter;
    private final List<Class<?>> arguments;
    private final ClassValue<Boolean> applications;

    public ModelProperty(Class<? extends VObject> owner, String declarationId, Function<O, V> getter,
                         Class<?>... arguments) {
        this.owner = owner;
        this.declarationId = declarationId;
        this.name = declarationId.substring(declarationId.lastIndexOf('.') + 1);
        this.getter = getter;
        // int.class and Integer.class both have type Class<Integer> in Java.
        this.arguments = arguments.length == 0 ? List.of() : Arrays.stream(arguments)
                .map(type -> type.isPrimitive() ? MethodType.methodType(type).wrap().returnType() : type)
                .collect(Collectors.toUnmodifiableList());
        applications = arguments.length == 0 ? null : new ClassValue<>() {
            @Override protected Boolean computeValue(Class<?> actual) {
                return matchesApplication(actual, Map.of());
            }
        };
    }

    /** The stable logical identity shared with other target languages. */
    public final String declarationId() { return declarationId; }
    public final String name() { return name; }
    public final Class<? extends VObject> ownerType() { return owner; }
    public final List<Class<?>> typeArguments() { return arguments; }

    public final V get(O instance) { return getter.apply(instance); }

    /** Returns the ordinary dynamic reflection API bound to this instance. */
    public final Property property(O instance) {
        return instance.vmf().reflect().propertyByName(name).orElseThrow();
    }

    /** Returns the detached declaration metadata resolved on this instance. */
    public final PropertyMetadata metadata(O instance) { return new PropertyMetadata(property(instance)); }

    /** Selects this property's events in a live stream or completed edit. */
    public final boolean matches(Change change) {
        return name.equals(change.propertyName()) && matchesOwner(change.object());
    }

    /** Selects occurrences of this property from a reference scan or index, on either view. */
    public final boolean matches(VMFReferences.Usage usage) {
        return name.equals(usage.propertyName()) && matchesOwner(usage.getOwner());
    }

    private boolean matchesOwner(VObject source) {
        // Only inspect the owner type. The event or usage retains its original projection.
        return accepts(ReadOnly.class.isAssignableFrom(owner)
                ? source.asReadOnly() : underlyingOwner(source));
    }

    @SuppressWarnings("deprecation")
    private static VObject underlyingOwner(VObject owner) {
        return owner instanceof ReadOnly && owner instanceof VObjectInternal
                ? ((VObjectInternal) owner)._vmf_getMutableObject() : owner;
    }

    private boolean accepts(VObject source) {
        return owner.isInstance(source) && (applications == null || applications.get(source.getClass()));
    }

    // Java erases T in an open interface. Follow only paths to the requested interface and
    // substitute each forwarded argument before accepting a recursive event. The cache stores
    // a Boolean per implementation class, never an owner, bound Property or model prototype.
    private boolean matchesApplication(Class<?> type, Map<TypeVariable<?>, java.lang.reflect.Type> bindings) {
        if (type == owner) {
            TypeVariable<?>[] parameters = owner.getTypeParameters();
            if (arguments.size() != parameters.length) return false;
            for (int i = 0; i < parameters.length; i++) {
                if (arguments.get(i) != bindings.get(parameters[i])) return false;
            }
            return true;
        }
        for (var parent : type.getGenericInterfaces()) {
            var applied = parent instanceof ParameterizedType ? (ParameterizedType) parent : null;
            var raw = (Class<?>) (applied == null ? parent : applied.getRawType());
            if (!owner.isAssignableFrom(raw)) continue;
            Map<TypeVariable<?>, java.lang.reflect.Type> resolved = new HashMap<>();
            if (applied != null) {
                var parameters = raw.getTypeParameters();
                var values = applied.getActualTypeArguments();
                for (int i = 0; i < parameters.length; i++) {
                    resolved.put(parameters[i], bindings.getOrDefault(values[i], values[i]));
                }
            }
            if (matchesApplication(raw, resolved)) return true;
        }
        return false;
    }

    /** A property that participates in live change observation. */
    public abstract static class Observable<O extends VObject, V, D extends Event<O>> extends ModelProperty<O, V> {
        Observable(Class<? extends VObject> owner, String declarationId, Function<O, V> getter, Class<?>[] arguments) {
            super(owner, declarationId, getter, arguments);
        }

        public final Subscription observe(O instance, Consumer<? super D> listener) {
            Objects.requireNonNull(listener, "listener");
            return instance.vmf().changes().addPropertyListener(name(), change ->
                    listener.accept(event(instance, change, instance instanceof ReadOnly)));
        }

        /** Follows containment and filters unrelated declarations with the same property name. */
        @SuppressWarnings("unchecked")
        public final Subscription observeRecursive(VObject root, Consumer<? super D> listener) {
            Objects.requireNonNull(listener, "listener");
            if (root instanceof ReadOnly && !ReadOnly.class.isAssignableFrom(ownerType())) {
                throw new IllegalArgumentException("Use the descriptor from ReadOnly"
                        + ownerType().getSimpleName() + " for a read-only root");
            }
            // A generated view observes only its own properties. Follow the underlying tree
            // and project both source and payload before anything reaches the callback.
            boolean project = root instanceof ReadOnly || ReadOnly.class.isAssignableFrom(ownerType());
            VObject tree = underlyingOwner(root);
            return tree.vmf().changes().addPropertyListener(name(), change -> {
                VObject source = project ? change.object().asReadOnly() : change.object();
                if (super.accepts(source)) listener.accept(event((O) source, change, project));
            }, Changes.Scope.RECURSIVE);
        }

        abstract D event(O source, Change change, boolean project);
    }

    /** A single-valued property with a getter. */
    public static class Value<O extends VObject, V> extends Observable<O, V, ValueChange<O, V>> {
        public Value(Class<? extends VObject> owner, String declarationId, Function<O, V> getter,
                     Class<?>... arguments) {
            super(owner, declarationId, getter, arguments);
        }

        @Override ValueChange<O, V> event(O source, Change change, boolean project) {
            return new ValueChange<>(source, change, project);
        }
    }

    /** A scalar or reference with a generated setter. */
    public static final class Writable<O extends VObject, V> extends Value<O, V> {
        private final BiConsumer<O, V> setter;

        public Writable(Class<? extends VObject> owner, String declarationId, Function<O, V> getter,
                        BiConsumer<O, V> setter, Class<?>... arguments) {
            super(owner, declarationId, getter, arguments);
            this.setter = setter;
        }

        public void set(O instance, V value) { setter.accept(instance, value); }
    }

    /** An owned list or set. Use the getter's native collection operations to edit it. */
    public static final class Elements<O extends VObject, E, C extends Iterable<E>>
            extends Observable<O, C, ElementChange<O, E>> {
        public Elements(Class<? extends VObject> owner, String declarationId, Function<O, C> getter,
                        Class<?>... arguments) {
            super(owner, declarationId, getter, arguments);
        }

        @Override ElementChange<O, E> event(O source, Change change, boolean project) {
            return new ElementChange<>(source, change, project);
        }
    }

    /** A managed map with typed entry deltas. */
    public static final class Entries<O extends VObject, K, V>
            extends Observable<O, VMap<K, V>, EntryChange<O, K, V>> {
        public Entries(Class<? extends VObject> owner, String declarationId, Function<O, VMap<K, V>> getter,
                       Class<?>... arguments) {
            super(owner, declarationId, getter, arguments);
        }

        @Override EntryChange<O, K, V> event(O source, Change change, boolean project) {
            return new EntryChange<>(source, change);
        }
    }

    /** A projected event contains no handle to mutable recording or replay operations. */
    public abstract static class Event<O extends VObject> {
        private final O source;
        private final String propertyName;
        private final long timestamp;

        Event(O source, Change change) {
            this.source = source;
            this.propertyName = change.propertyName();
            this.timestamp = change.getTimestamp();
        }

        public final O source() { return source; }
        public final String propertyName() { return propertyName; }
        public final long getTimestamp() { return timestamp; }
    }

    @SuppressWarnings("unchecked")
    private static <T> T value(Object raw, boolean project) {
        return (T) (project && raw instanceof VObject ? ((VObject) raw).asReadOnly() : raw);
    }

    public static final class ValueChange<O extends VObject, V> extends Event<O> {
        private final V before;
        private final V after;

        ValueChange(O source, Change change, boolean project) {
            super(source, change);
            var delta = change.propertyChange().orElseThrow();
            before = value(delta.oldValue(), project);
            after = value(delta.newValue(), project);
        }

        public V oldValue() { return before; }
        public V newValue() { return after; }
    }

    public static final class ElementChange<O extends VObject, E> extends Event<O> {
        private final List<E> added;
        private final List<E> removed;
        private final List<Integer> addedIndices;
        private final List<Integer> removedIndices;

        ElementChange(O source, Change change, boolean project) {
            super(source, change);
            if (change.getType() == Change.ChangeType.REFERENCE_SET) {
                var delta = change.referenceSetChange().orElseThrow();
                added = members(delta.added(), project);
                removed = members(delta.removed(), project);
                addedIndices = added.isEmpty() ? List.of() : delta.indices();
                removedIndices = removed.isEmpty() ? List.of() : delta.indices();
            } else if (change.getType() == Change.ChangeType.SET) {
                var delta = change.setChange().orElseThrow();
                added = members(delta.added(), project);
                removed = members(delta.removed(), project);
                addedIndices = removedIndices = List.of();
            } else {
                var delta = change.listChange().orElseThrow();
                added = members(delta.added().elements(), project);
                removed = members(delta.removed().elements(), project);
                addedIndices = Arrays.stream(delta.added().indices()).boxed().collect(Collectors.toUnmodifiableList());
                removedIndices = Arrays.stream(delta.removed().indices()).boxed().collect(Collectors.toUnmodifiableList());
            }
        }

        private static <E> List<E> members(Collection<?> raw, boolean project) {
            if (raw.isEmpty()) return List.of();
            var copy = new ArrayList<E>(raw.size());
            for (Object member : raw) copy.add(value(member, project));
            return Collections.unmodifiableList(copy);
        }

        public List<E> added() { return added; }
        public List<E> removed() { return removed; }
        public List<Integer> addedIndices() { return addedIndices; }
        public List<Integer> removedIndices() { return removedIndices; }
    }

    public static final class EntryChange<O extends VObject, K, V> extends Event<O> {
        private final Map<K, V> added;
        private final Map<K, V> removed;

        @SuppressWarnings("unchecked")
        EntryChange(O source, Change change) {
            super(source, change);
            var delta = change.mapChange().orElseThrow();
            // Managed map keys and values are scalar. Retain null values in the native snapshots.
            added = (Map<K, V>) delta.added().entries();
            removed = (Map<K, V>) delta.removed().entries();
        }

        public Map<K, V> added() { return added; }
        public Map<K, V> removed() { return removed; }
    }
}
