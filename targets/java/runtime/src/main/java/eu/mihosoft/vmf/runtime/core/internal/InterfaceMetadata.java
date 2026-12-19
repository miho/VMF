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
package eu.mihosoft.vmf.runtime.core.internal;

import eu.mihosoft.vmf.runtime.core.Annotation;
import eu.mihosoft.vmf.runtime.core.Multiplicity;
import eu.mihosoft.vmf.runtime.core.Type;
import eu.mihosoft.vmf.runtime.core.TypeDescriptor;
import eu.mihosoft.vmf.runtime.core.ValueConstraint;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.List;
import java.util.function.Supplier;

/**
 * Generated declaration shared by all applications of an interface-only type.
 * Resolve type parameters only when reflecting on a particular application.
 */
public abstract class InterfaceMetadata {
    // An application loader may share nested classes with its parent. Only the
    // interface's own Class identifies the type, independently of its metadata holder.
    private static final ClassValue<Type> TYPES = new ClassValue<>() {
        @Override
        @SuppressWarnings("deprecation")
        protected Type computeValue(Class<?> modelClass) {
            return Type.newInstance(true, false, true, modelClass.getName(), modelClass);
        }
    };

    public static Type typeOf(Class<?> modelClass) {
        return TYPES.get(modelClass);
    }

    /** Identifies the exact declaration without inheriting markers from Java supertypes. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    public @interface Declaration {
        Class<? extends InterfaceMetadata> value();
    }

    public final Supplier<List<Type>> allTypes;
    public final List<Annotation> annotations;
    public final List<Entry> properties;

    protected InterfaceMetadata(Supplier<List<Type>> allTypes, List<Annotation> annotations, List<Entry> properties) {
        this.allTypes = allTypes;
        this.annotations = List.copyOf(annotations);
        this.properties = List.copyOf(properties);
    }

    /** One effective property, using the same type IDs as generated implementations. */
    public static final class Entry {
        public final String name;
        public final TypeDescriptor descriptor;
        public final boolean model;
        public final boolean list;
        public final Multiplicity multiplicity;
        public final List<Annotation> annotations;
        public final List<ValueConstraint> constraints;

        public Entry(String name, String typeName, int typeId, boolean modelElement, Multiplicity multiplicity,
                     List<Annotation> annotations, List<ValueConstraint> constraints) {
            this.name = name;
            this.descriptor = TypeDescriptor.fromTypeName(typeName);
            this.list = typeId == -2;
            this.model = typeId >= 0 || (list && modelElement);
            this.multiplicity = multiplicity;
            this.annotations = List.copyOf(annotations);
            this.constraints = List.copyOf(constraints);
        }
    }
}
