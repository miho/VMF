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

import vjavax.observer.Subscription;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** Preparation, VMF relays and direct listeners for a generated membership property.
 * Only relays run while reconstructing the commit. Callbacks see the settled model. */
final class MembershipListeners<T> {
    private final List<Consumer<T>> preparation = new ArrayList<>();
    private final List<Slot<T>> listeners = new ArrayList<>();

    Subscription prepare(Consumer<T> action) {
        preparation.add(action);
        return () -> preparation.remove(action);
    }

    Subscription add(Object key, Consumer<T> action) {
        var slot = new Slot<>(key, action);
        listeners.add(slot);
        return () -> listeners.remove(slot);
    }

    boolean remove(Object key) {
        for (int i = 0; i < listeners.size(); ++i) {
            if (Objects.equals(key, listeners.get(i).key)) {
                listeners.remove(i);
                return true;
            }
        }
        return false;
    }

    void publish(T event, MembershipListeners<T> view, T projected) {
        // VSet snapshots both lanes before preparation and accumulates all
        // failures on the first one, including failures from the read-only view.
        var pre = new ArrayList<>(preparation);
        var entries = new ArrayList<>(listeners);
        var viewPre = view == null ? null : new ArrayList<>(view.preparation);
        var viewEntries = view == null ? null : new ArrayList<>(view.listeners);
        Throwable failure = prepare(pre, event, null);
        if (viewPre != null) failure = prepare(viewPre, projected, failure);
        failure = notify(entries, event, failure);
        if (viewEntries != null) failure = notify(viewEntries, projected, failure);
        ObserverFailures.rethrow(failure);
    }

    private Throwable prepare(List<Consumer<T>> callbacks, T event, Throwable failure) {
        for (var callback : callbacks) {
            try { callback.accept(event); }
            catch (RuntimeException | Error ex) { failure = ObserverFailures.add(failure, ex); }
        }
        return failure;
    }

    private Throwable notify(List<Slot<T>> entries, T event, Throwable failure) {
        for (var slot : entries) {
            if (slot.key != null && AtomicEdit.active()
                    && AtomicEdit.deferObserver(() -> slot.action.accept(event))) continue;
            try { slot.action.accept(event); }
            catch (RuntimeException | Error ex) { failure = ObserverFailures.add(failure, ex); }
        }
        return failure;
    }

    private static final class Slot<E> {
        final Object key;
        final Consumer<E> action;

        Slot(Object key, Consumer<E> action) {
            this.key = key;
            this.action = action;
        }
    }
}
