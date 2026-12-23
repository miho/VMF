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

import eu.mihosoft.vcollections.VMap;
import eu.mihosoft.vcollections.VMapChangeEvent;
import eu.mihosoft.vcollections.VMapChangeListener;
import vjavax.observer.Subscription;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Keeps the public map stable, including edits through entries, iterators and views. */
@SuppressWarnings({"deprecation", "unchecked"})
final class ModelMap<K, V> extends AbstractMap<K, V> implements VMap<K, V> {
    final MembershipListeners<VMapChangeEvent<K, V>> events = new MembershipListeners<>();
    private final VObjectInternalModifiable owner;
    private final Map<K, V> storage;
    private final VMap<K, V> map;
    private ModelMap<K, V> view;

    ModelMap(VObjectInternalModifiable owner, Map<K, V> storage) {
        this.owner = owner;
        this.storage = storage;
        this.map = VMap.newInstance(storage);
        map.addChangeListener(this::changed);
    }

    private ModelMap(ModelMap<K, V> source) {
        owner = source.owner;
        storage = Collections.unmodifiableMap(source.storage);
        map = VMap.newInstance(storage);
        view = this;
    }

    private void writing() {
        if (view == this) throw new UnsupportedOperationException();
        if (AtomicEdit.active()) AtomicEdit.snapshot(owner, this, () -> {
            var original = new LinkedHashMap<>(storage);
            return () -> { storage.clear(); storage.putAll(original); };
        });
    }

    private void changed(VMapChangeEvent<K, V> event) {
        if (AtomicEdit.recording()) {
            AtomicEdit.signal(() -> {
                var added = event.added().entries();
                for (K key : event.removed().entries().keySet()) if (!added.containsKey(key)) storage.remove(key);
                storage.putAll(added);
                publish(event);
            });
        } else publish(event);
    }

    private void publish(VMapChangeEvent<K, V> event) {
        var projected = VMapChangeEvent.getSetEvent(this, event.removed().entries(), event.added().entries(), event.eventInfo());
        events.publish(projected, null, null);
    }

    @Override public VMap<K, V> asUnmodifiable() {
        if (view == null) {
            view = new ModelMap<>(this);
            events.add(null, view::publish);
        }
        return view;
    }

    @Override public Subscription addChangeListener(VMapChangeListener<K, V> listener) {
        return events.add(Objects.requireNonNull(listener), listener::onChange);
    }
    @Override public boolean removeChangeListener(VMapChangeListener<K, V> listener) { return events.remove(listener); }
    @Override public String getEventInfo() { return map.getEventInfo(); }
    @Override public void setEventInfo(String value) { map.setEventInfo(value); }
    @Override public int size() { return storage.size(); }
    @Override public boolean containsKey(Object key) { return storage.containsKey(key); }
    @Override public V get(Object key) { return storage.get(key); }
    @Override public V put(K key, V value) { writing(); return map.put(key, value); }
    @Override public void putAll(Map<? extends K, ? extends V> entries) { writing(); map.putAll(entries); }
    @Override public V remove(Object key) { writing(); return map.remove(key); }
    @Override public boolean removeAll(K... keys) { writing(); return map.removeAll(keys); }
    @Override public void clear() { writing(); map.clear(); }

    @Override public Set<Entry<K, V>> entrySet() {
        if (view == this) return storage.entrySet();
        return new AbstractSet<>() {
            @Override public int size() { return storage.size(); }
            @Override public void clear() { ModelMap.this.clear(); }
            @Override public boolean contains(Object o) { return storage.entrySet().contains(o); }
            @Override public boolean remove(Object o) { writing(); return map.entrySet().remove(o); }
            @Override public Iterator<Entry<K, V>> iterator() {
                var it = map.entrySet().iterator();
                return new Iterator<>() {
                    @Override public boolean hasNext() { return it.hasNext(); }
                    @Override public void remove() { writing(); it.remove(); }
                    @Override public Entry<K, V> next() {
                        var entry = it.next();
                        return new Entry<>() {
                            @Override public K getKey() { return entry.getKey(); }
                            @Override public V getValue() { return entry.getValue(); }
                            @Override public V setValue(V value) { writing(); return entry.setValue(value); }
                            @Override public boolean equals(Object other) { return entry.equals(other); }
                            @Override public int hashCode() { return entry.hashCode(); }
                            @Override public String toString() { return entry.toString(); }
                        };
                    }
                };
            }
        };
    }
}
