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

import eu.mihosoft.vmf.runtime.core.internal.InterfaceMetadata;

import java.util.List;
import java.util.stream.Collectors;

/** Static reflection with no model, builder instance, or concrete subtype. */
final class InterfaceReflection implements Reflect {
    // Cache the unbound declaration by defining class, never by its name or a particular application.
    private static final ClassValue<InterfaceMetadata> DECLARATIONS = new ClassValue<>() {
        @Override
        protected InterfaceMetadata computeValue(Class<?> modelClass) {
            var declaration = modelClass.getDeclaredAnnotation(InterfaceMetadata.Declaration.class);
            if (declaration == null) {
                throw new IllegalStateException("Missing static metadata for interface-only type '"
                        + modelClass.getName() + "'. Regenerate the model with the current VMF generator.");
            }
            try {
                return declaration.value().getConstructor().newInstance();
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Cannot read static metadata for interface-only type '"
                        + modelClass.getName() + "'.", failure);
            }
        }
    };

    private final Type type;
    private final InterfaceMetadata declaration;
    private final List<Property> properties;

    InterfaceReflection(Type type) {
        this.type = type;
        this.declaration = DECLARATIONS.get(type.javaClass());
        this.properties = declaration.properties.stream()
                .map(entry -> new Property(type, entry))
                .collect(Collectors.toUnmodifiableList());
    }

    @Override public Type type() { return type; }
    @Override public List<Type> allTypes() { return List.copyOf(declaration.allTypes.get()); }
    @Override public List<Annotation> annotations() { return declaration.annotations; }
    @Override public List<Property> properties() { return properties; }
}
