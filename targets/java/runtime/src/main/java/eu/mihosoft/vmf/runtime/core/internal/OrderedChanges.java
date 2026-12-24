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
import java.util.ArrayList;
import java.util.List;

/** A writable mutation precedes changes triggered by its listeners, even at a more distant root. */
final class OrderedChanges {
    final List<Change> changes = new ArrayList<>();
    final List<Long> stamps = new ArrayList<>();

    static NativeChange primary(NativeChange change, Object session, long generation) {
        var primary = OppositeReferenceRemoval.primary(change, session, generation);
        if (primary != null) primary.markRecorded();
        return primary;
    }

    static int insertionPoint(List<Long> stamps, int start, long stamp) {
        int at = stamps.size();
        if (stamp > 0) while (at > start && stamps.get(at - 1) > stamp) at--;
        return at;
    }

    void add(NativeChange change, long stamp) { add(change, stamp, 0); }

    void add(NativeChange change, long stamp, int start) {
        int at = insertionPoint(stamps, start, stamp);
        // Each session groups only the writes visible to that session.
        Object group = AtomicEdit.publishingGroup();
        if (group != null && !(change instanceof MaintainedChange)) {
            if (at > start && changes.get(at - 1) instanceof MaintainedChange) {
                var previous = (MaintainedChange) changes.get(at - 1);
                if (previous.group == group) {
                    previous.parts.add(change);
                    return;
                }
            }
            change = new MaintainedChange(change, group);
        }
        stamps.add(at, stamp);
        changes.add(at, change);
    }

    void clear() {
        changes.clear();
        stamps.clear();
    }
}
