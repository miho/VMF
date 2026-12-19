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

import java.util.ArrayList;
import java.util.List;

/** A difference or conflict on a mapped item, field or connection. */
public final class SyncIssue {
    private final String code;
    private final String rule;
    private final String key;
    private final List<Object> objects;
    private final List<String> properties;

    SyncIssue(String code, String rule, String key, List<String> properties, Object... objects) {
        this.code = code;
        this.rule = rule;
        this.key = key;
        this.properties = List.copyOf(properties);
        var evidence = new ArrayList<>();
        for (Object item : objects) {
            if (item != null && evidence.stream().noneMatch(previous -> previous == item)) evidence.add(item);
        }
        this.objects = List.copyOf(evidence);
    }

    /** @return stable diagnostic identifier */
    public String code() { return code; }
    /** @return mapping rule identifier, or {@code items} for membership */
    public String rule() { return rule; }
    /** @return affected stable key, or null if unavailable */
    public String key() { return key; }
    /** @return involved live objects and connections, preserving distinct identities */
    public List<Object> objects() { return objects; }
    /** @return logical property names or the connection rule identifier */
    public List<String> properties() { return properties; }

    @Override public String toString() { return code + " at " + rule + "[" + key + "]"; }
}
