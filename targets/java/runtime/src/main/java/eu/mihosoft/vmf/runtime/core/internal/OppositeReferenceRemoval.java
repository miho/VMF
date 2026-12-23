/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
 * Copyright 2017-2019 Goethe Center for Scientific Computing, University Frankfurt. All rights reserved.
 * Copyright 2017 Samuel Michaelis. All rights reserved.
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
 * M. Hoffer, C. Poliwoda, & W. Wuttke. (2013). Visual reflection library:
 * a framework for declarative GUI programming. InComputing and Visualization in Science, 2013, 16(4),
 * 181–192. http://dx.doi.org/10.1007/s00791-014-0230-y
 */
package eu.mihosoft.vmf.runtime.core.internal;

import eu.mihosoft.vcollections.VList;
import eu.mihosoft.vcollections.VListChangeEvent;
import eu.mihosoft.vmf.runtime.core.VObject;

import java.util.IdentityHashMap;

/** Identifies which native histories observed the indexed removal in a generated scalar edit. */
public final class OppositeReferenceRemoval implements AutoCloseable {
    private static final ThreadLocal<OppositeReferenceRemoval> ACTIVE = new ThreadLocal<>();
    private static final OppositeReferenceRemoval NONE = new OppositeReferenceRemoval(null, null, null);

    private final VList<?> list;
    private final VObject member;
    private final OppositeReferenceRemoval previous;
    private IdentityHashMap<Object, Long> histories;
    private ListChangeImpl indexedRemoval;
    private java.util.List<Runnable> completions;

    private OppositeReferenceRemoval(VList<?> list, VObject member, OppositeReferenceRemoval previous) {
        this.list = list;
        this.member = member;
        this.previous = previous;
    }

    public static OppositeReferenceRemoval begin(VList<?> list, VObject member) {
        if (list == null) return NONE;
        var removal = new OppositeReferenceRemoval(list, member, ACTIVE.get());
        ACTIVE.set(removal);
        // A recorder distinguishes the indexed removal from the following scalar
        // assignment. Keep that bracket around the internal commit relays too.
        if (AtomicEdit.recording()) AtomicEdit.signal(() -> ACTIVE.set(removal));
        return removal;
    }

    static boolean isCommittedSourceRemoval(VListChangeEvent<?> event) {
        var removal = ACTIVE.get();
        if (removal == null || event.source() != removal.list || !event.wasRemoved() || event.wasAdded()
                || ChangeInternal.CHANGE_TYPE_CROSS_REF.equals(event.eventInfo())) return false;
        for (var removed : event.removed().elements()) {
            if (removed == removal.member) return true;
        }
        return false;
    }

    static void record(ListChangeImpl change, Object history, long generation) {
        var removal = ACTIVE.get();
        if (removal == null || !change.removesFrom(removal.list, removal.member)) return;
        if (removal.histories == null) removal.histories = new IdentityHashMap<>();
        removal.histories.put(history, generation);
        removal.indexedRemoval = change;
    }

    /** Both manual recording and live history keep only independently writable edits. */
    static NativeChange primary(NativeChange change, Object history, long generation) {
        if (change instanceof ListChangeImpl) record((ListChangeImpl) change, history, generation);
        if (!(change instanceof PropChangeImpl)) return change;
        var property = (PropChangeImpl) change;
        if (!ChangeInternal.CHANGE_TYPE_SCALAR_AFTER_OPPOSITE_REMOVAL.equals(property.getInternalChangeInfo())) return change;
        var removal = ACTIVE.get();
        if (removal == null || removal.member != property.object() || removal.histories == null) return change;
        Long recorded = removal.histories.get(history);
        if (recorded == null || recorded != generation) return change;
        if (property.newValue() == null) return null;
        // The inverse removal already cleared the scalar. Preserve the original live event.
        var assignment = new PropChangeImpl(property.object(), property.propertyName(), null, property.newValue(),
                property.getTimestamp(), ChangeInternal.CHANGE_TYPE_EMPTY);
        assignment.precedingRemoval = removal.indexedRemoval;
        return assignment;
    }

    static boolean afterRemoval(Runnable action) {
        var removal = ACTIVE.get();
        if (removal == null) return false;
        while (removal.previous != null) removal = removal.previous;
        if (removal.completions == null) removal.completions = new java.util.ArrayList<>();
        removal.completions.add(action);
        return true;
    }

    @Override public void close() {
        if (list == null) return;
        if (AtomicEdit.recording()) AtomicEdit.signal(this::close);
        ACTIVE.set(previous);
        if (completions != null) completions.forEach(Runnable::run);
    }
}
