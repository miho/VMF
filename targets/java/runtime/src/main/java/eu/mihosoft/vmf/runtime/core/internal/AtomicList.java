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

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.RandomAccess;

/** Generated backing storage below the observable list. Iterators and range
 * views use the same primitives. Save only the slots touched by a write. */
@SuppressWarnings("deprecation")
public final class AtomicList<E> extends AbstractList<E> implements RandomAccess {
    private final VObjectInternalModifiable owner;
    private final ArrayList<E> items = new ArrayList<>();

    final java.util.function.Consumer<E> endpoint;
    public AtomicList(VObjectInternalModifiable owner) { this(owner, null); }
    public AtomicList(VObjectInternalModifiable owner, java.util.function.Consumer<E> endpoint) {
        this.owner = owner;
        this.endpoint = endpoint;
    }

    private void check(E item) {
        if (endpoint != null) endpoint.accept(item);
    }
    @Override public E get(int index) { return items.get(index); }
    @Override public int size() { return items.size(); }
    @Override public Object[] toArray() { return items.toArray(); }
    @Override public <T> T[] toArray(T[] target) { return items.toArray(target); }

    @Override public void sort(java.util.Comparator<? super E> comparator) {
        if (AtomicEdit.active()) {
            // Every changed slot must participate in rollback and endpoint checks.
            super.sort(comparator);
            return;
        }
        // Sort a copy, as List.sort does. A comparator failure must not partially
        // reorder the live list. No user code runs during the writeback.
        int version = modCount;
        var sorted = new ArrayList<>(items);
        sorted.sort(comparator);
        if (modCount != version) throw new java.util.ConcurrentModificationException();
        for (int n = 0; n < sorted.size(); n++) items.set(n, sorted.get(n));
    }

    @Override public E set(int index, E value) {
        if (AtomicEdit.active()) {
            E previous = items.get(index);
            check(previous);
            check(value);
            AtomicEdit.store(owner, () -> items.set(index, previous), () -> items.set(index, value));
        }
        return items.set(index, value);
    }

    @Override public void add(int index, E value) {
        if (AtomicEdit.active()) {
            AtomicEdit.checkWrite(owner);
            check(value);
            items.add(index, value);
            structural(() -> items.remove(index), () -> items.add(index, value));
        } else items.add(index, value);
        modCount++;
    }

    @Override public E remove(int index) {
        if (AtomicEdit.active()) {
            AtomicEdit.checkWrite(owner);
            check(items.get(index));
        }
        E previous = items.remove(index);
        if (AtomicEdit.active()) structural(() -> items.add(index, previous), () -> items.remove(index));
        modCount++;
        return previous;
    }

    @Override public boolean addAll(Collection<? extends E> values) { return addAll(size(), values); }

    @Override public boolean addAll(int index, Collection<? extends E> values) {
        if (AtomicEdit.active()) {
            AtomicEdit.checkWrite(owner);
            var copy = new ArrayList<E>(values);
            if (endpoint != null) copy.forEach(endpoint);
            if (!items.addAll(index, copy)) return false;
            structural(() -> items.subList(index, index + copy.size()).clear(), () -> items.addAll(index, copy));
        } else if (!items.addAll(index, values)) return false;
        modCount++;
        return true;
    }

    @Override public boolean removeAll(Collection<?> values) {
        if (endpoint != null && AtomicEdit.recording()) return removeIf(values::contains);
        return super.removeAll(values);
    }

    @Override public boolean retainAll(Collection<?> values) {
        if (endpoint != null && AtomicEdit.recording()) return removeIf(value -> !values.contains(value));
        return super.retainAll(values);
    }

    // A throwing predicate must leave the entire list untouched. AbstractList's
    // iterator default removes the first matches before testing the rest.
    @Override public boolean removeIf(java.util.function.Predicate<? super E> predicate) {
        if (!AtomicEdit.active()) {
            if (!items.removeIf(predicate)) return false;
            modCount++;
            return true;
        }
        AtomicEdit.checkWrite(owner);
        java.util.Objects.requireNonNull(predicate);
        var matches = new java.util.BitSet();
        int index = 0;
        for (E item : items) {
            if (predicate.test(item)) {
                check(item);
                matches.set(index);
            }
            index++;
        }
        for (int end = matches.length(); end > 0; ) {
            int from = matches.previousClearBit(end - 1) + 1;
            removeRange(from, end);
            end = matches.previousSetBit(from - 1) + 1;
        }
        return !matches.isEmpty();
    }

    @Override protected void removeRange(int from, int to) {
        if (from == to) return;
        List<E> range = items.subList(from, to);
        if (AtomicEdit.active()) {
            var previous = new ArrayList<>(range);
            if (endpoint != null) previous.forEach(endpoint);
            structural(() -> items.addAll(from, previous), () -> items.subList(from, to).clear());
        }
        range.clear();
        modCount++;
    }

    private void structural(Runnable undo, Runnable redo) {
        int version = modCount;
        AtomicEdit.store(owner, () -> { undo.run(); modCount = version; },
                () -> { redo.run(); modCount = version + 1; });
    }
}
