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
package eu.mihosoft.vmf.core;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares the wire name of a VMF model type or property across serialization formats and targets.
 *
 * <p>On a model interface, {@code @WireName} sets the wire type discriminator (e.g. {@code @vmf-type} /
 * {@code <vmf-type>}, XML root alias, and change-journal type name). On a property getter, it sets the
 * serialized field or element name.</p>
 *
 * <p>By default ({@link #format()} omitted or {@link #ALL}), the name applies to document formats.
 * Protobuf identifiers require an explicit {@link #PROTOBUF} override. Numbers come from the wire lock.
 * Repeat {@code @WireName} with a non-empty {@link #format()} to override the name for a specific
 * format (for example {@link #JSON}, {@link #XML}, {@link #YAML}, {@link #JOURNAL}, or any custom
 * lowercase format identifier matching {@code [a-z][a-z0-9_-]*}):</p>
 *
 * <pre><code>
 * {@literal @}WireName("plant")
 * {@literal @}WireName(value = "PlantDocument", format = WireName.XML)
 * interface Plant {
 *     {@literal @}WireName("vol_l")
 *     {@literal @}WireName(value = "volume-liters", format = WireName.XML)
 *     double getVolumeLiters();
 * }
 * </code></pre>
 *
 * <p>Generated reflection metadata projects {@code @WireName} into reserved {@code vmf:wire:*}
 * key/value annotations uniformly across targets:</p>
 * <ul>
 *   <li>Types: {@code vmf:wire:type} (default) and {@code vmf:wire:type:<format>} (format override).</li>
 *   <li>Properties: {@code vmf:wire:name} (default) and {@code vmf:wire:name:<format>} (format override).</li>
 * </ul>
 *
 * <p>Type-level {@code @WireName} declarations are not inherited by subtypes. Property-level
 * {@code @WireName} declarations are inherited along with the property and may be overridden when
 * redeclaring the getter.</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
@Repeatable(WireNames.class)
public @interface WireName {
    /** Default document name. Protobuf schema identifiers require an explicit format. */
    String ALL = "";
    /** JSON wire format (also used by Draft-07 JSON Schema). */
    String JSON = "json";
    /** XML wire format. */
    String XML = "xml";
    /** YAML wire format. */
    String YAML = "yaml";
    /** Change-journal wire format. */
    String JOURNAL = "journal";
    /** Protobuf schema identifier. */
    String PROTOBUF = "protobuf";

    /** Non-blank wire name for the annotated type or property. */
    String value();

    /**
     * Optional target format identifier. Leave empty ({@link #ALL}) for the default wire name
     * across all formats, or specify a lowercase identifier matching {@code [a-z][a-z0-9_-]*}
     * (e.g. {@link #JSON}, {@link #XML}, {@link #YAML}, {@link #JOURNAL}, or a custom format).
     */
    String format() default ALL;
}
