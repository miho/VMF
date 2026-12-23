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

import eu.mihosoft.vmf.runtime.core.UndoHistory;
import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.Set;

/** Automatic boundaries and cursor for the shared native capture feed. */
@SuppressWarnings("deprecation")
final class LiveHistory implements UndoHistory {
    // A replay on an overlapping root is one external operation for each observing history.
    private static final ThreadLocal<Set<LiveHistory>> REPLAY = new ThreadLocal<>();
    private ChangesImpl stream;
    private final ArrayDeque<OrderedChanges> done = new ArrayDeque<>();
    private final ArrayDeque<OrderedChanges> undone = new ArrayDeque<>();
    private OrderedChanges pending;
    private boolean moving, deferred;
    private int depth;
    private final int limit;
    private long generation;

    LiveHistory(ChangesImpl stream, int limit) {
        this.stream = stream;
        this.limit = limit;
    }

    @Override public void close() {
        if (stream == null) return;
        clear();
        stream.detachHistory(this);
        stream = null;
    }

    @Override public void clear() {
        AtomicEdit.requireIdle();
        if (moving) throw new IllegalStateException("Cannot clear history during replay");
        discard();
    }

    private void discard() {
        generation++;
        pending = null;
        done.clear();
        undone.clear();
    }

    void enter() { depth++; }

    void leave() {
        if (--depth == 0) finish();
    }

    void capture(NativeChange change, long stamp) {
        if (moving || stream == null) return;
        change = OrderedChanges.primary(change, this, generation);
        if (change == null) return;
        if (pending == null) pending = new OrderedChanges();
        // A nearer listener can cause a write before the ancestor sees the triggering change (H4).
        while (!done.isEmpty() && done.peekLast().stamps.get(0) > stamp) {
            var later = done.removeLast();
            for (int i = 0; i < later.changes.size(); i++)
                pending.add((NativeChange) later.changes.get(i), later.stamps.get(i));
        }
        pending.add(change, stamp);
    }

    void finish() {
        if (pending == null || stream.isEditing() || depth != 0 || deferred) return;
        var replay = REPLAY.get();
        if (replay != null) {
            replay.add(this);
            return;
        }
        if (ContainmentMutation.afterMutation(this::resume) || OppositeReferenceRemoval.afterRemoval(this::resume)) {
            deferred = true;
            return;
        }
        done.addLast(pending);
        pending = null;
        if (done.size() > limit) done.removeFirst();
        undone.clear();
    }

    private void resume() { deferred = false; finish(); }

    @Override public boolean canUndo() { return available(done, true); }
    @Override public boolean canRedo() { return available(undone, false); }

    private boolean available(ArrayDeque<OrderedChanges> stack, boolean undo) {
        return !moving && pending == null && !stack.isEmpty() && ReplayPlan.accepts(stack.getLast().changes, undo);
    }

    @Override public Result undo() { return move(done, undone, true); }
    @Override public Result redo() { return move(undone, done, false); }

    private Result move(ArrayDeque<OrderedChanges> from, ArrayDeque<OrderedChanges> to, boolean undo) {
        AtomicEdit.requireIdle();
        if (stream == null) return Result.EMPTY;
        if (moving || stream.isEditing() || depth != 0 || pending != null || REPLAY.get() != null)
            throw new IllegalStateException("Cannot replay during an edit or delivery");
        if (from.isEmpty()) return Result.EMPTY;
        var step = from.getLast();
        if (!ReplayPlan.accepts(step.changes, undo)) return Result.STALE;
        stream.edit(() -> {
            var observed = new LinkedHashSet<LiveHistory>();
            REPLAY.set(observed);
            moving = true;
            try {
                if (!new ChangesImpl.TransactionImpl(step.changes).replay(undo))
                    throw new IllegalStateException("An observer invalidated the remaining changes");
                to.addLast(from.removeLast());
            } catch (RuntimeException | Error failure) {
                discard();
                throw new IllegalStateException("Replay interrupted. Some writes may have been applied. History cleared.", failure);
            } finally {
                moving = false;
                REPLAY.remove();
                observed.forEach(LiveHistory::finish);
            }
        });
        return Result.APPLIED;
    }
}
