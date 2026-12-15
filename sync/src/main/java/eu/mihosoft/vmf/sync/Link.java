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

import eu.mihosoft.vmf.runtime.core.VObject;

/**
 * A directed connection between two objects of one model. Omit absent links
 * from the enumeration. A null endpoint represents an invalid connection.
 * @param <T> item type on this side of the mapping
 */
public final class Link<T extends VObject> {
    private final T source;
    private final T target;
    private final Object connection;

    /**
     * Describe one edge, preserving the original object for diagnostics.
     * @param source outgoing endpoint
     * @param target incoming endpoint
     * @param connection reference owner or explicit connection object
     */
    public Link(T source, T target, Object connection) {
        this.source = source;
        this.target = target;
        this.connection = connection;
    }

    /** @return original outgoing endpoint */
    public T source() { return source; }
    /** @return original incoming endpoint */
    public T target() { return target; }
    /** @return original connection evidence */
    public Object connection() { return connection; }
}
