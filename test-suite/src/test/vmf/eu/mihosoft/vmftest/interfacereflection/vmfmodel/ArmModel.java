/*
 * Copyright 2017-2024 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
 * Copyright 2017-2019 Goethe Center for Scientific Computing, University Frankfurt. All rights reserved.
 * Copyright 2017 Samuel Michaelis. All rights reserved.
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
package eu.mihosoft.vmftest.interfacereflection.vmfmodel;

import eu.mihosoft.vmf.core.Annotation;
import eu.mihosoft.vmf.core.GetterOnly;
import eu.mihosoft.vmf.core.Id;
import eu.mihosoft.vmf.core.Immutable;
import eu.mihosoft.vmf.core.InterfaceOnly;
import eu.mihosoft.vmf.core.Multiplicity;
import eu.mihosoft.vmf.core.Range;

@InterfaceOnly
interface Named {
    @Annotation(key = "label", value = "Display name")
    String getName();
}

interface RobotArm extends Named {
    double getAngle();
}

@InterfaceOnly
interface Identified extends Named {
    @Id String getId();
}

@InterfaceOnly
interface Calibrated extends Named {
    @Multiplicity(lower = 1)
    @Range(min = "0", max = "360")
    Double getLimit();
}

// No concrete implementation exists for this diamond.
@InterfaceOnly
@Annotation(key = "label", value = "Inspection \"A\"")
interface Inspection extends Identified, Calibrated {
    @GetterOnly String[] getTags();
    Named getTarget();
}

@InterfaceOnly
interface Marker {}

@InterfaceOnly
interface Instrumented extends RobotArm {
    boolean isOnline();
}

@Immutable
@InterfaceOnly
interface Reading {
    double getValue();
}

@Immutable
interface AngleReading extends Reading {}

interface Monitor {
    Instrumented getArm();
    Reading getReading();
}
