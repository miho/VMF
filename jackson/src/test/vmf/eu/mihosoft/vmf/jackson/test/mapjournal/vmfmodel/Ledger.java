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
package eu.mihosoft.vmf.jackson.test.mapjournal.vmfmodel;

import eu.mihosoft.vcollections.VMap;
import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.Annotation;
import eu.mihosoft.vmf.core.DefaultValue;

import java.util.Map;

interface Ledger {
    String getId();
    VMap<String, Integer> getCounts();
    @Contains Ledger[] getChildren();
}

interface Labels {
    @DefaultValue("java.util.Map.of(\"default\", \"label\")")
    VMap<String, String> getNames();
    VMap<String, Character> getCharacters();
    VMap<String, Double> getNumbers();
    @DefaultValue("new java.util.LinkedHashMap<>()")
    @Annotation(key = "vmf:csharp:bind-default", value = "true")
    @Annotation(key = "vmf:typescript:bind-default", value = "true")
    @Annotation(key = "vmf:python:bind-default", value = "true")
    Map<String, String> getExternal();
}
