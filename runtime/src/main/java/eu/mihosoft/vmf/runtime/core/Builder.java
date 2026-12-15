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

/**
 *
 */
public interface Builder {
    /**
     * Sets an initial value through the generated builder using the exact logical
     * property name. Use boxed scalars, model instances and the corresponding
     * collection or map values, just as for the generated with-method.
     * @param property logical model property name
     * @param value initial value
     * @return this builder
     * @throws IllegalArgumentException for unknown or non-initializable properties
     * @throws UnsupportedOperationException for older builders without named inputs
     */
    default Builder with(String property, Object value) {
        throw new UnsupportedOperationException("Regenerate the model to initialize builder properties by name");
    }

    default VObject build() {
        throw new UnsupportedOperationException("Cannot build interface-only type");
    }
}
