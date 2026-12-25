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
import eu.mihosoft.vmf.runtime.core.ChangeListener;
import eu.mihosoft.vmf.runtime.core.VObject;
import vjavax.observer.collection.CollectionChangeEvent;

/** One instance-local rule. No permanent global registry or recursive listeners. */
final class Maintenance {
    final VObject owner;
    private final String property;
    private final ChangeListener rule;
    private boolean running;

    Maintenance(VObject owner, String property, ChangeListener rule) {
        this.owner = owner;
        this.property = property;
        this.rule = rule;
    }

    static boolean fresh() {
        return !NativeChange.replaying() && (!AtomicEdit.active() || AtomicEdit.recording());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    void list(CollectionChangeEvent<?, ?, ?> event, Runnable publish) {
        run(new ListChangeImpl(owner, property, (CollectionChangeEvent) event), publish);
    }

    Runnable assignment(VObject oldChild, VObject newChild) {
        return () -> run(new PropChangeImpl(owner, property, oldChild, newChild, ""), null);
    }

    void run(Change change, Runnable publish) {
        AtomicEdit.maintain(owner, publish, () -> {
            if (running) throw new IllegalStateException("Cyclic maintenance of " + property);
            running = true;
            try { rule.onChange(change); }
            finally { running = false; }
        });
    }
}
