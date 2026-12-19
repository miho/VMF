/*
 * Copyright 2017-2024 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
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

import eu.mihosoft.vmf.runtime.core.internal.ReflectImpl;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Reflection API of an object/type. The reflection API of an object can be accessed via the {@code vmf()} method:
 * 
 * <pre><code>
 * VObject o = ...
 * Reflect r = o.vmf().reflect()
 * </code></pre>
 *
 * @author Michael Hoffer (info@michaelhoffer.de)
 * @see {@link VMF}
 */
public interface Reflect {

    /**
     * Returns the list of annotations of this object.
     * @return the list of annotations of this object
     */
    List<Annotation> annotations();

    /**
     * Returns annotation specified by key.
     * @param key the key of the annotation to return
     * @return the first annotation with the specified key
     * @see #annotationsByKey(String)
     */
    default Optional<Annotation> annotationByKey(String key) {
        return annotations().stream().filter(a->key.equals(a.getKey())).findFirst();
    }

    /**
     * Returns annotations specified by key.
     * @param key the key of the annotation to return
     * @return annotations specified by key
     * @see #annotationByKey(String)
     */
    default List<Annotation> annotationsByKey(String key) {
        return annotations().stream().filter(a->key.equals(a.getKey())).collect(Collectors.toList());
    }

    /**
     * Returns the list of properties of this object.
     * @return the list of properties of this object
     */
    List<Property> properties();

    /** @return the effective delegated methods, including inherited operations */
    @SuppressWarnings("deprecation")
    default List<ModelMethod> methods() {
        return ModelMethod.methods(ReflectImpl.methodOwner(this, type().javaClass()), ReflectImpl.methodReceiver(this));
    }

    /** @param name exact logical name
     *  @return all overloads of this name */
    default List<ModelMethod> methodsByName(String name) {
        return methods().stream().filter(m -> m.getName().equals(name)).collect(Collectors.toUnmodifiableList());
    }

    /** @param name exact logical name
     *  @return the unique matching method, or empty when absent
     *  @throws IllegalArgumentException if the name is overloaded */
    default Optional<ModelMethod> methodByName(String name) {
        var matches = methodsByName(name);
        if (matches.size() > 1) throw new IllegalArgumentException("Overloaded method " + name + ": specify parameter types");
        return matches.stream().findFirst();
    }

    /** @param name exact logical name
     *  @param parameters erased parameter classes, using the array class for varargs
     *  @return the method matching the given signature, or empty */
    default Optional<ModelMethod> method(String name, Class<?>... parameters) {
        return methodsByName(name).stream().filter(m -> m.matches(parameters)).findFirst();
    }

    /** @param <T> model type
     *  @return the same per-object behavior binding as {@link VMF#behavior()}
     *  @throws IllegalStateException for type metadata, immutable values and read-only views */
    @SuppressWarnings("deprecation")
    default <T extends VObject> Behavior<T> behavior() {
        var receiver = ReflectImpl.methodReceiver(this);
        if (!(receiver instanceof Mutable)) throw new IllegalStateException("Expected a mutable model object");
        return receiver.vmf().behavior();
    }

    /**
     * Returns a snapshot of property names, declared types and annotations, in reflection order.
     * The list and its entries are immutable and detached from the model object.
     *
     * @return the immutable property metadata
     * @see #properties()
     */
    @SuppressWarnings("deprecation")
    default List<PropertyMetadata> propertyMetadata() {
        List<Property> properties = ReflectImpl.readProperties(this);
        List<PropertyMetadata> metadata = new ArrayList<>(properties.size());
        for (Property property : properties) {
            metadata.add(new PropertyMetadata(property));
        }
        return List.copyOf(metadata);
    }

    /**
     * Returns the model property specified by name.
     * @param name the model property specified by name
     * @return the model property specified by name
     */
    default Optional<Property> propertyByName(String name) {
        for (Property property : properties()) {
            if (name.equals(property.getName())) return Optional.of(property);
        }
        return Optional.empty();
    }

    /**
     * Returns the type of this object.
     */
    Type type();

    /** @return a fresh default instance of the reflected type, independent of the reflected object */
    default VObject newInstance() {
        return type().newInstance();
    }

    /** @return a fresh builder for the reflected type, without copying any current property values */
    default Builder newBuilder() {
        return type().newBuilder();
    }

    /**
     * Returns all types of this VMF model.
     * @return all types of this VMF model
     */
    List<Type> allTypes();
}
