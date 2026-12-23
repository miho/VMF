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
import eu.mihosoft.vmf.runtime.core.ChangeRecorder;
import eu.mihosoft.vmf.runtime.core.Transaction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@SuppressWarnings("deprecation")
final class RawRecorder implements ChangeRecorder {
    private final OrderedChanges captured = new OrderedChanges();
    private final List<Transaction> groups = new ArrayList<>();
    private ChangesImpl stream;
    private int start;
    private long generation;

    RawRecorder(ChangesImpl stream) { this.stream = stream; }

    void capture(NativeChange change, long stamp) {
        var primary = OrderedChanges.primary(change, this, generation);
        if (primary != null) captured.add(primary, stamp, start);
    }

    @Override public List<Change> changes() { return Collections.unmodifiableList(captured.changes); }
    @Override public List<Transaction> transactions() { return Collections.unmodifiableList(groups); }

    @Override public Transaction publishTransaction() {
        AtomicEdit.requireIdle();
        if (stream == null) throw new IllegalStateException("Recorder is closed");
        int end = captured.changes.size();
        var tx = new ChangesImpl.TransactionImpl(captured.changes.subList(start, end));
        if (end > start) groups.add(tx);
        start = end;
        return tx;
    }

    @Override public void clear() {
        AtomicEdit.requireIdle();
        generation++;
        captured.clear();
        groups.clear();
        start = 0;
    }

    @Override public void close() {
        AtomicEdit.requireIdle();
        if (stream == null) return;
        stream.detachRecorder(this);
        stream = null;
        clear();
    }
}
