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

/**
 * Opt-in, single-writer history of live edits to one mutable containment root.
 * The handle is independent of manual recording and persisted journals.
 * @see ChangeRecorder
 */
public interface UndoHistory extends AutoCloseable {
    /** Result of attempting to move through live history. */
    enum Result {
        /** The operation completed. */ APPLIED,
        /** There was no step in that direction. */ EMPTY,
        /** A precondition failed before the first write. */ STALE
    }

    /** Open an unbounded undo stack on a mutable root. */
    static UndoHistory open(VObject root) { return open(root, Integer.MAX_VALUE); }

    /** Retain at most maxSteps. A second open on the same root fails until the first is closed. */
    @SuppressWarnings("deprecation")
    static UndoHistory open(VObject root, int maxSteps) {
        return eu.mihosoft.vmf.runtime.core.internal.ChangesImpl.mutable(root).openHistory(maxSteps);
    }

    /** Stop tracking and release both stacks. Safe to call more than once. */
    @Override void close();
    /** Release both stacks and keep tracking new edits. */
    void clear();
    /** Whether the last step can be undone now. */
    boolean canUndo();
    /** Whether the last undone step can be redone now. */
    boolean canRedo();
    /** Undo the last step. Reentrant replay is illegal. Interrupted replay clears both stacks and throws. */
    Result undo();
    /** Redo the last undone step. Reentrant replay is illegal. Interrupted replay clears both stacks and throws. */
    Result redo();
}
