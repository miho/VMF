/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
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
package eu.mihosoft.vmf.core.codegen;

import eu.mihosoft.vmf.core.VmfReflectionAnnotations;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.MetadataAnnotation;

import java.util.*;

/** The locked layout carried from the common model projection into target snapshot registries. */
public final class ProtobufMetadata {
    public final int number;
    public final String signature;
    public final Map<String, Integer> enumNumbers;

    private ProtobufMetadata(int number, String signature) {
        this.number = number;
        this.signature = signature;
        var entries = new LinkedHashMap<String, Integer>();
        if (signature.contains("/enum:")) {
            for (String pair : signature.substring(signature.lastIndexOf('/') + 1).split(",")) {
                int split = pair.indexOf('=');
                entries.put(pair.substring(0, split), Integer.parseInt(pair.substring(split + 1)));
            }
        }
        enumNumbers = Collections.unmodifiableMap(entries);
    }

    public static Optional<ProtobufMetadata> from(List<MetadataAnnotation> annotations) {
        String tag = null;
        String encoding = null;
        for (var entry : annotations) {
            if (entry.getKey().equals(VmfReflectionAnnotations.WIRE_TAG)) tag = entry.getValue();
            if (entry.getKey().equals(VmfReflectionAnnotations.PROTOBUF)) encoding = entry.getValue();
        }
        return tag == null || encoding == null ? Optional.empty()
                : Optional.of(new ProtobufMetadata(Integer.parseInt(tag), encoding));
    }
}
