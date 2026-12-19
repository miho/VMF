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
package eu.mihosoft.vmf.protobuf;

import eu.mihosoft.vmf.runtime.core.ModelRegistry;
import eu.mihosoft.vmf.runtime.core.Type;
import eu.mihosoft.vmf.runtime.core.VObject;

import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static eu.mihosoft.vmf.protobuf.Wire.require;

/**
 * Direct snapshot codec for models generated with a wire lock.
 * Readers and writers must agree on the declared root type.
 */
public final class VMFProtobuf {
    public enum References { IDS, REJECT, OMIT }

    private final ModelRegistry registry;
    private final Map<String, Plan> plans;
    private final Map<String, ExternalValueCodec<?>> codecs;
    final References references;
    final int maxBytes, maxDepth;

    /** Uses IDs for references and limits snapshots to 16 MiB and 100 message levels. */
    public VMFProtobuf(ModelRegistry registry) {
        this(registry, new ConcurrentHashMap<>(), Map.of(), References.IDS, 16 * 1024 * 1024, 100);
    }

    private VMFProtobuf(ModelRegistry registry, Map<String, Plan> plans, Map<String, ExternalValueCodec<?>> codecs,
                        References references, int maxBytes, int maxDepth) {
        this.registry = Objects.requireNonNull(registry);
        this.plans = plans;
        this.codecs = Map.copyOf(codecs);
        this.references = Objects.requireNonNull(references);
        require(maxBytes > 0 && maxDepth > 0 && maxDepth <= 256, "Expected positive size and depth in 1..256");
        this.maxBytes = maxBytes;
        this.maxDepth = maxDepth;
    }

    public VMFProtobuf withLimits(int bytes, int depth) {
        return new VMFProtobuf(registry, plans, codecs, references, bytes, depth);
    }

    public VMFProtobuf withReferences(References mode) {
        return new VMFProtobuf(registry, plans, codecs, mode, maxBytes, maxDepth);
    }

    public <T> VMFProtobuf withCodec(Class<T> type, ExternalValueCodec<T> codec) {
        var next = new HashMap<>(codecs);
        next.put(type.getName(), codec);
        return new VMFProtobuf(registry, plans, next, references, maxBytes, maxDepth);
    }

    /** Writes using the exact runtime model type as the declared root. */
    public byte[] write(VObject root) {
        return new Writer(this).write(actual(root), root);
    }

    /** Use this overload when sending a subtype through a declared base type. */
    public <T extends VObject> byte[] write(Class<T> declared, T root) {
        return new Writer(this).write(root(declared), Objects.requireNonNull(root));
    }

    public <T extends VObject> T read(Class<T> declared, byte[] bytes) {
        require(bytes.length <= maxBytes, "Protobuf size limit exceeded");
        return declared.cast(new Reader(this).read(root(declared), bytes));
    }

    /**
     * Reads one whole snapshot without closing the caller's stream. At most the
     * configured limit plus one byte is consumed, even for an unbounded stream.
     */
    public <T extends VObject> T readFrom(Class<T> declared, InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(maxBytes);
        require(bytes.length < maxBytes || input.read() == -1, "Protobuf size limit exceeded");
        return read(declared, bytes);
    }

    private Plan root(Class<?> api) {
        Plan result = plan(api.getName());
        require(result.api == api, "Root type from a different model class loader");
        return result;
    }

    Plan plan(String name) {
        return plans.computeIfAbsent(name, n -> {
            Type type = registry.findType(n).orElseThrow(() -> new IllegalArgumentException("Unregistered type " + n));
            return new Plan(type, registry.findJavaType(n).orElseThrow());
        });
    }

    Plan actual(VObject object) {
        Type type = registry.typeOf(object).orElseThrow(() -> new IllegalArgumentException("Unregistered VMF object"));
        return plan(type.getName());
    }

    Plan variant(Plan base, int number) {
        for (Type type : registry.typesAssignableTo(base.api)) {
            if (type.isInterfaceOnly()) continue;
            Plan candidate = plan(type.getName());
            if (candidate.api.getPackageName().equals(base.api.getPackageName()) && candidate.number == number)
                return candidate;
        }
        throw new IllegalArgumentException("Unknown " + base.type.getName() + " variant " + number);
    }

    @SuppressWarnings("unchecked")
    ExternalValueCodec<Object> external(String value) {
        String name = value.substring("external:".length());
        var codec = codecs.get(name);
        require(codec != null, "Missing external codec for " + name);
        return (ExternalValueCodec<Object>) codec;
    }
}
