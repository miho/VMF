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
    private int queryDepth;
    private VObject ruleOwner;
    private java.util.IdentityHashMap<VObject, Boolean> created;
    private Throwable ruleFailure;
    private Object publishingGroup;

    private AtomicEdit(VObject root) { this.root = root; }

    private static AtomicEdit current() { return OPEN.get() == 0 ? null : CURRENT.get(); }

    public static boolean active() { return current() != null; }

    /** Reuse the pre-write guards even for a query outside an edit. No stores,
     * captures or delivery are allowed in the standalone scope. */
    public static <T> T query(java.util.function.Supplier<T> action) {
        var scope = current();
        boolean standalone = scope == null;
        if (standalone) {
            scope = new AtomicEdit(null);
            scope.committed = scope.delivering = true;
            CURRENT.set(scope);
            OPEN.incrementAndGet();
        }
        scope.queryDepth++;
        try {
            return action.get();
        } finally {
            scope.queryDepth--;
            if (standalone) {
                CURRENT.remove();
                OPEN.decrementAndGet();
            }
        }
    }

    public static boolean recording() {
        var scope = current();
        return scope != null && !scope.committed;
    }

    public static void requireIdle() {
        if (active()) throw new IllegalStateException("Cannot change a recording session during an atomic edit");
    }

    /** Allow a rule to initialize a new metadata child before attaching it. */
    public static void created(VObject child) {
        var scope = current();
        if (scope == null || scope.ruleOwner == null) return;
        if (scope.created == null) scope.created = new java.util.IdentityHashMap<>();
        scope.created.put(child, Boolean.TRUE);
    }

    public static void checkWrite(VObjectInternalModifiable owner) {
        checkWrite(owner, false);
    }

    private static void checkWrite(VObjectInternalModifiable owner, boolean link) {
        var scope = CURRENT.get();
        if (scope == null) return;
        if (scope.queryDepth != 0) throw new IllegalStateException("Cannot write from a delegated query");
        if (scope.committed) throw new IllegalStateException("Cannot write during atomic delivery");
        if (!link && scope.ruleOwner != null) {
            VObject node = owner;
            while (node != null && node != scope.ruleOwner)
                node = ((VObjectInternalModifiable) node)._vmf_getContainer();
            if (node == null && (scope.created == null || !scope.created.containsKey(owner)))
                throw new IllegalStateException("Maintenance may only write the local subtree");
        }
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

    /** The owning collection has already checked the write. A child can be
     * between parents when its generated back pointer and slot are updated. */
    public static void storeLink(VObjectInternalModifiable child, Runnable restore, Runnable install) {
        checkWrite(child, true);
        var scope = CURRENT.get();
        scope.restore.add(restore);
        scope.commit.add(install);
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

    static Object publishingGroup() {
        var scope = current();
        return scope == null ? null : scope.publishingGroup;
    }

    /** One recording item for the initiating write and all dependent stores.
     * Link changes run with the caller's write permissions. Only the rule
     * itself is confined to its owner. An ordinary failure retains writes. */
    private boolean grouping;

    public static void group(VObject owner, Runnable action) {
        var scope = current();
        if (scope != null) {
            scope.group(action);
            return;
        }
        try (var operation = ContainmentMutation.open()) {
            scope = new AtomicEdit(owner);
            CURRENT.set(scope);
            OPEN.incrementAndGet();
            Throwable failure = null;
            try {
                try { scope.group(action); }
                catch (RuntimeException | Error error) { failure = error; }
                scope.rewind();
                failure = dispatch(scope.commit, failure == null ? scope.ruleFailure : failure);
            } finally {
                CURRENT.remove();
                OPEN.decrementAndGet();
            }
            ObserverFailures.rethrow(dispatch(scope.observers, failure));
        }
    }

    private void group(Runnable action) {
        if (grouping) {
            action.run();
            return;
        }
        var group = new Object();
        grouping = true;
        commit.add(() -> publishingGroup = group);
        try { action.run(); }
        finally {
            grouping = false;
            created = null;
            commit.add(() -> publishingGroup = null);
        }
    }

    static void maintain(VObject owner, Runnable publish, Runnable action) {
        group(owner, () -> current().rule(owner, publish, action));
    }

    private void rule(VObject owner, Runnable publish, Runnable action) {
        var previous = ruleOwner;
        if (publish != null) commit.add(publish);
        ruleOwner = owner;
        try { action.run(); }
        catch (RuntimeException | Error error) {
            ruleFailure = ObserverFailures.add(ruleFailure, error);
            throw error;
        } finally {
            ruleOwner = previous;
        }
    }

    private void rewind() {
        for (int n = restore.size() - 1; n >= 0; --n) restore.get(n).run();
        committed = true;
    }

    static void run(VObject root, Runnable action) {
        var scope = CURRENT.get();
        if (scope != null) {
            if (scope.root != root || scope.committed || scope.ruleOwner != null || scope.queryDepth != 0)
                throw new IllegalStateException("Cannot start a different atomic edit during an atomic edit");
            action.run();
            return;
        }
        if (!(root instanceof VObjectInternalModifiable)
                || !((VObjectInternalModifiable) root)._vmf_supportsAtomicEdit())
            throw new UnsupportedOperationException("Regenerate the model or use a supported atomic root");
        scope = new AtomicEdit(root);
        if (NativeChange.replaying()) scope.publishingGroup = new Object();
        CURRENT.set(scope);
        OPEN.incrementAndGet();
        try {
            try {
                action.run();
                ObserverFailures.rethrow(scope.ruleFailure);
            } finally {
                scope.rewind();
            }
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
