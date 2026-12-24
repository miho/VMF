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
import eu.mihosoft.vmf.runtime.core.PropertyChange;
import eu.mihosoft.vmf.runtime.core.RefSetChange;
import eu.mihosoft.vmf.runtime.core.VObject;
import eu.mihosoft.vcollections.VListChangeEvent;
import eu.mihosoft.vcollections.VMapChangeEvent;
import eu.mihosoft.vcollections.VSetChangeEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** A single directly replayable recorder item. Observers and journals still
 * receive each individual change, including the dependent writes. */
final class MaintainedChange extends NativeChange {
    final List<Change> parts = new ArrayList<>();
    private final Change source;

    final Object group;

    MaintainedChange(NativeChange source, Object group) {
        this.group = group;
        this.source = source;
        parts.add(source);
        markRecorded();
    }

    @Override public VObject object() { return source.object(); }
    @Override public String propertyName() { return source.propertyName(); }
    @Override public ChangeType getType() { return source.getType(); }
    @Override public Optional<PropertyChange> propertyChange() { return source.propertyChange(); }
    @Override public Optional<VListChangeEvent<Object>> listChange() { return source.listChange(); }
    @Override public Optional<VMapChangeEvent<Object, Object>> mapChange() { return source.mapChange(); }
    @Override public Optional<VSetChangeEvent<Object>> setChange() { return source.setChange(); }
    @Override public Optional<RefSetChange> referenceSetChange() { return source.referenceSetChange(); }
    @Override public long getTimestamp() { return source.getTimestamp(); }
    @Override public boolean isUndoable() { return ReplayPlan.accepts(parts, true); }
    @Override void undoChange() { replay(true); }
    @Override void applyChange(VObject target) {
        if (target != object()) throw new IllegalArgumentException("Dependent writes require the original graph");
        replay(false);
    }

    private void replay(boolean undo) {
        AtomicEdit.requireIdle();
        try (var operation = ContainmentMutation.open()) {
            AtomicEdit.run(object(), () -> {
                if (!new ChangesImpl.TransactionImpl(parts).replay(undo))
                    throw new IllegalStateException("Stale maintenance operation");
            });
        }
    }
}
