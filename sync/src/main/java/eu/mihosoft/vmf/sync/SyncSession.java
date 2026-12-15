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

import java.util.function.Supplier;

/**
 * Single-writer synchronization handle. Listener or setter failure during application
 * closes this handle. Applied writes may remain and require checking and reconciliation.
 */
public final class SyncSession implements AutoCloseable {
    private Supplier<SyncResult> operation;
    private Runnable release;
    private boolean running;

    SyncSession(Supplier<SyncResult> operation, Runnable release) {
        this.operation = operation;
        this.release = release;
    }

    /**
     * Compare edits with the last agreed state and apply one conflict-free plan.
     * A reported conflict leaves both edits available for correction and retry.
     * @return the result of this flush
     */
    public SyncResult flush() {
        if (operation == null) throw new IllegalStateException("Session is closed");
        if (running) throw new IllegalStateException("Cannot flush during propagation");
        running = true;
        try {
            return operation.get();
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        } finally {
            running = false;
        }
    }

    /** Release both subscriptions and all retained models. Safe to repeat. */
    @Override public void close() {
        if (operation == null) return;
        operation = null;
        var action = release;
        release = null;
        action.run();
    }
}
