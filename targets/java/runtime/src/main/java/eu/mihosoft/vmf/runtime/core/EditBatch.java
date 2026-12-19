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
import java.util.Optional;

/**
 * The recursive changes observed during one explicit edit. Membership and
 * order are fixed. Sources and model-valued payloads retain live identity.
 * @see Changes#afterEdit
 */
public final class EditBatch {
    private final List<Change> changes;
    private final Throwable failure;

    public EditBatch(List<? extends Change> changes, Throwable failure) {
        this.changes = List.copyOf(changes);
        this.failure = failure;
    }

    /** Returns the read-only changes in order of first modeled delivery. */
    public List<Change> changes() {
        return changes;
    }

    /** Returns the failure escaping the edit body, if any, before completion callbacks ran. */
    public Optional<Throwable> failure() {
        return Optional.ofNullable(failure);
    }
}
