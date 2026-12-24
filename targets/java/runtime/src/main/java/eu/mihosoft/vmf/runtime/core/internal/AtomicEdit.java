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

import eu.mihosoft.vmf.runtime.core.VObject;
import java.util.ArrayList;
import java.util.List;

/**
 * One synchronous writer. The body exercises the normal generated setters and
 * inverse maintenance exactly once. Only backing stores and native events enter
 * the log. On failure no recursive subscriptions or recording state have moved.
 *
 * On success the internal relays must see each write at its original position.
 * In particular, adding a new child and then editing it must capture its initial
 * value for the journal and subscribe before the second write. Walk the raw
 * stores in order without calling setters, validators or the body again. Queue
 * application callbacks until all stores and all internal relays are complete.
 */
@SuppressWarnings("deprecation")
public final class AtomicEdit {
    private static final ThreadLocal<AtomicEdit> CURRENT = new ThreadLocal<>();
    // Ordinary setters need no thread-local lookup when nobody is editing atomically.
    // The count is only a negative shortcut. The actual scope is always thread-local.
    private static final java.util.concurrent.atomic.AtomicInteger OPEN = new java.util.concurrent.atomic.AtomicInteger();
    private final VObject root;
    private java.util.IdentityHashMap<Object, Boolean> touched;
    private final List<Runnable> restore = new ArrayList<>();
    private final List<Runnable> commit = new ArrayList<>();
    private final List<Runnable> observers = new ArrayList<>();
    private boolean committed;
    private boolean delivering;

    private AtomicEdit(VObject root) { this.root = root; }

    private static AtomicEdit current() { return OPEN.get() == 0 ? null : CURRENT.get(); }

    public static boolean active() { return current() != null; }

    public static boolean recording() {
        var scope = current();
        return scope != null && !scope.committed;
    }

    public static void requireIdle() {
        if (active()) throw new IllegalStateException("Cannot change a recording session during an atomic edit");
    }

    public static void checkWrite(VObjectInternalModifiable owner) {
        var scope = CURRENT.get();
        if (scope == null) return;
        if (scope.committed) throw new IllegalStateException("Cannot write during atomic delivery");
        if (!owner._vmf_supportsAtomicEdit())
            throw new UnsupportedOperationException("Unsupported model declaration in atomic edit");
    }

    /** Every end of a reciprocal assignment, including the displaced pair, must
     * be visible to the same history. Plain one-way references may point outside. */
    public static void requireEndpoints(VObject... endpoints) {
        var scope = CURRENT.get();
        if (scope == null) return;
        for (VObject endpoint : endpoints) {
            if (endpoint == null) continue;
            checkWrite((VObjectInternalModifiable) endpoint);
            VObject node = endpoint;
            while (node != null && node != scope.root) node = ((VObjectInternalModifiable) node)._vmf_getContainer();
            if (node == null) throw new IllegalArgumentException("Reciprocal endpoints must belong to the atomic root");
        }
    }

    /** Membership stores keep one before-image per touched collection. During
     * commit their frozen deltas run in the same order as scalar/list stores. */
    static void snapshot(VObjectInternalModifiable owner, Object collection,
                         java.util.function.Supplier<Runnable> restore) {
        checkWrite(owner);
        var scope = CURRENT.get();
        if (scope.touched == null) scope.touched = new java.util.IdentityHashMap<>();
        if (scope.touched.put(collection, Boolean.TRUE) == null) scope.restore.add(restore.get());
    }

    /** Register a direct, non-notifying store, including the inverse link of a move. */
    public static void store(VObjectInternalModifiable owner, Runnable restore, Runnable install) {
        checkWrite(owner);
        var scope = CURRENT.get();
        scope.restore.add(restore);
        scope.commit.add(install);
    }

    /** Capture the event even for a newly attached object that has no relay yet. */
    public static void signal(Runnable event) {
        CURRENT.get().commit.add(event);
    }

    static boolean deferObserver(Runnable listener) {
        var scope = CURRENT.get();
        if (scope == null || scope.delivering) return false;
        scope.observers.add(listener);
        return true;
    }

    static void run(VObject root, Runnable action) {
        var scope = CURRENT.get();
        if (scope != null) {
            if (scope.root != root || scope.committed)
                throw new IllegalStateException("Cannot start a different atomic edit during an atomic edit");
            action.run();
            return;
        }
        if (!(root instanceof VObjectInternalModifiable)
                || !((VObjectInternalModifiable) root)._vmf_supportsAtomicEdit())
            throw new UnsupportedOperationException("Regenerate the model or use a supported atomic root");
        scope = new AtomicEdit(root);
        CURRENT.set(scope);
        OPEN.incrementAndGet();
        try {
            try {
                action.run();
            } finally {
                for (int n = scope.restore.size() - 1; n >= 0; --n) scope.restore.get(n).run();
            }
            scope.committed = true;
            Throwable failure = dispatch(scope.commit, null);
            scope.delivering = true;
            ObserverFailures.rethrow(dispatch(scope.observers, failure));
        } finally {
            CURRENT.remove();
            OPEN.decrementAndGet();
        }
    }

    private static Throwable dispatch(List<Runnable> actions, Throwable failure) {
        for (var action : actions) {
            try { action.run(); }
            catch (RuntimeException | Error ex) { failure = ObserverFailures.add(failure, ex); }
        }
        return failure;
    }
}
