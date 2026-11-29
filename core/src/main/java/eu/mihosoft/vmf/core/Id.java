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
package eu.mihosoft.vmf.core;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a single-valued {@code String} or {@code java.util.UUID} property as the
 * stable identifier of a model object.
 *
 * <p>A model type may declare (or inherit) at most one {@code @Id} property. When present on a
 * mutable model type:</p>
 * <ul>
 *   <li>Reference-aware snapshots (JSON, XML, YAML across Java, C#, and TypeScript) use this
 *       property's value directly as the object's reference target ID instead of emitting a
 *       synthetic {@code @vmf-id} field.</li>
 *   <li>Within a serialized containment tree, non-null {@code @Id} values on mutable objects must
 *       be unique and non-empty; any referenced object whose type declares {@code @Id} must have
 *       a non-null ID.</li>
 *   <li>Change journal bindings ({@code JournalBinding.forModel(...)} in Java and
 *       {@code JournalBinding.ForModel(...)} in C#) automatically extract and restore object IDs
 *       without hand-written boilerplate.</li>
 *   <li>Generated reflection metadata exposes {@code vmf:property:id = "true"} on the property
 *       and {@code vmf:type:id-property = "<propertyName>"} on the declaring/inheriting type.</li>
 * </ul>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Id {
}
