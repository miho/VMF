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

import eu.mihosoft.vmf.runtime.core.Change;
import eu.mihosoft.vmf.runtime.core.VObject;

/** Identifies the write made by a native history entry across synchronous model relays. */
abstract class NativeChange implements Change {
    private static final ThreadLocal<NativeChange> ACTIVE = new ThreadLocal<>();
    private boolean recorded;
    private boolean replay;

    static boolean replaying() { return ACTIVE.get() != null; }

    final void markRecorded() { recorded = true; }

    @Override public final boolean isReplay() { return replay; }

    @Override public final boolean isRedoable() { return ReplayPlan.accepts(this, false); }

    @Override public final boolean redo() {
        if (!isRedoable()) return false;
        write(object(), false);
        return true;
    }

    @Override public final void undo() {
        tryUndo();
    }

    final boolean tryUndo() {
        if (!isUndoable()) return false;
        write(object(), true);
        return true;
    }

    @Override public final void apply(VObject target) {
        write(target, false);
    }

    private void write(VObject target, boolean undo) {
        NativeChange previous = ACTIVE.get();
        try {
            ACTIVE.set(recorded && target == object() ? this : null);
            if (undo) undoChange();
            else applyChange(target);
        } finally {
            // Restore the scope without allocating a new ThreadLocal entry for each write.
            ACTIVE.set(previous);
        }
    }

    abstract void undoChange();
    abstract void applyChange(VObject target);

    // Each observer gets its own Change. Save the flag before callbacks, then
    // suspend the scope so even a listener editing the same property is a fresh edit.
    @SuppressWarnings("deprecation")
    final NativeChange beginDelivery() {
        var active = ACTIVE.get();
        if (active != null) {
            // Read-only observers see the corresponding wrapper as their source.
            // The mutator also emits inverse and containment notifications.
            replay = true;
            ACTIVE.remove();
        }
        return active;
    }

    final void resumeReplay() { ACTIVE.set(this); }
}
