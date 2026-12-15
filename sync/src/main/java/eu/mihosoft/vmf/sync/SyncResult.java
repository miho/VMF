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
package eu.mihosoft.vmf.sync;

import java.util.List;

/** Result of one check, transformation, reconciliation or session flush. */
public final class SyncResult {
    private final List<SyncIssue> issues;
    private final int writes;
    private final int examined;

    SyncResult(List<SyncIssue> issues, int writes, int examined) {
        this.issues = List.copyOf(issues);
        this.writes = writes;
        this.examined = examined;
    }

    /** @return whether the mapping agrees with no unresolved issues */
    public boolean ok() { return issues.isEmpty(); }
    /** @return unresolved differences in traversal and rule order */
    public List<SyncIssue> issues() { return issues; }
    /** @return mapping operations applied, counting one call to a connection setter as one operation */
    public int writes() { return writes; }
    /** @return distinct item keys examined during planning */
    public int examined() { return examined; }
}
