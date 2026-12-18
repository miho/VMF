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
 * A committed graph and its position in one journal history. Session exports are detached.
 * A transport adapter may also construct this value from a received snapshot.
 * @param <T> the model root type
 */
public final class JournalCheckpoint<T extends VObject> {
    private final String model;
    private final int version;
    private final String root;
    private final String checkpoint;
    private final long sequence;
    private final T state;

    public JournalCheckpoint(String model, int version, String root, String checkpoint, long sequence, T state) {
        this.model = model;
        this.version = version;
        this.root = root;
        this.checkpoint = checkpoint;
        this.sequence = sequence;
        this.state = state;
    }

    public String model() { return model; }
    public int version() { return version; }
    public String root() { return root; }
    public String checkpoint() { return checkpoint; }
    public long sequence() { return sequence; }
    public T state() { return state; }
}
