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

import eu.mihosoft.vcollections.VSet;
import eu.mihosoft.vcollections.VSetChangeEvent;
import vjavax.observer.Subscription;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** A checked scalar set with one observable identity and a silent restore path. */
@SuppressWarnings("deprecation")
final class ModelSet<E> extends AbstractSet<E> implements VSet<E> {
    final MembershipListeners<VSetChangeEvent<E>> events = new MembershipListeners<>();
    private final VObjectInternalModifiable owner;
    private final VSet<E> values;
    private ModelSet<E> view;
    private boolean silent;

    ModelSet(VObjectInternalModifiable owner, VSet<E> values) {
        this.owner = owner;
        this.values = values;
        if (values.isReadOnly()) view = this;
        else values.addChangeListener(this::changed);
    }

    private void writing() {
        if (view == this) throw new UnsupportedOperationException();
        if (AtomicEdit.active()) AtomicEdit.snapshot(owner, this, () -> {
            var original = new ArrayList<>(values);
            return () -> {
                silent = true;
                try { values.clear(); values.addAll(original); }
                finally { silent = false; }
            };
        });
    }

    private void changed(VSetChangeEvent<E> event) {
        if (silent) return;
        if (AtomicEdit.recording()) {
            AtomicEdit.signal(() -> {
                silent = true;
                try { values.removeAll(event.removed()); values.addAll(event.added()); }
                finally { silent = false; }
                publish(event);
            });
        } else publish(event);
    }

    private void publish(VSetChangeEvent<E> event) {
        events.publish(event.withSource(this), view == null ? null : view.events,
                view == null ? null : event.withSource(view));
    }

    @Override public VSet<E> asUnmodifiable() {
        if (view == null) view = new ModelSet<>(owner, values.asUnmodifiable());
        return view;
    }
    @Override public boolean isReadOnly() { return view == this; }
    @Override public Subscription addChangeListener(Consumer<? super VSetChangeEvent<E>> listener) {
        return events.add(Objects.requireNonNull(listener), listener::accept);
    }
    @Override public boolean contains(Object o) { return values.contains(o); }
    @Override public int size() { return values.size(); }
    @Override public boolean add(E value) { writing(); return values.add(value); }
    @Override public boolean addAll(Collection<? extends E> entries) { writing(); return values.addAll(entries); }
    @Override public boolean replaceContents(Collection<? extends E> entries) { writing(); return values.replaceContents(entries); }
    @Override public boolean remove(Object value) { writing(); return values.remove(value); }
    @Override public boolean removeAll(Collection<?> entries) { writing(); return values.removeAll(entries); }
    @Override public boolean retainAll(Collection<?> entries) { writing(); return values.retainAll(entries); }
    @Override public boolean removeIf(Predicate<? super E> predicate) { writing(); return values.removeIf(predicate); }
    @Override public void clear() { writing(); values.clear(); }
    @Override public Iterator<E> iterator() {
        var it = values.iterator();
        return new Iterator<>() {
            @Override public boolean hasNext() { return it.hasNext(); }
            @Override public E next() { return it.next(); }
            @Override public void remove() { writing(); it.remove(); }
        };
    }
}
