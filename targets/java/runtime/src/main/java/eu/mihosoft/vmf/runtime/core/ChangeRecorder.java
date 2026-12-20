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

import java.util.List;
import java.util.Objects;

/**
 * Owned recording of native changes for custom tooling. For an editor use {@link UndoHistory}.
 * Publication is explicit. Published transactions remain usable after the recorder closes.
 */
public interface ChangeRecorder extends AutoCloseable {
    /** Start tracking the mutable root and its contained objects. */
    @SuppressWarnings("deprecation")
    static ChangeRecorder open(VObject root) {
        return eu.mihosoft.vmf.runtime.core.internal.ChangesImpl.mutable(root).openRecorder();
    }

    /** Save one transaction, even for an empty action. A failing action leaves its writes applied. */
    static Transaction capture(VObject root, Runnable action) {
        Objects.requireNonNull(action, "action");
        try (var recorder = open(root)) {
            action.run();
            return recorder.publishTransaction();
        }
    }

    /** Read-only view of the captured changes. */
    List<Change> changes();
    /** Read-only view of previously published nonempty groups. */
    List<Transaction> transactions();
    /** Return the changes since the last publication. Empty groups are never stored. */
    Transaction publishTransaction();
    /** Discard all retained changes and groups and keep recording. */
    void clear();
    /** Stop recording and release retained changes and groups. */
    @Override void close();
}
