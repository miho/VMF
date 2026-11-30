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
package eu.mihosoft.vmftest.externaltypes.vmfmodel;


import eu.mihosoft.vmf.core.Annotation;
import eu.mihosoft.vmf.core.DelegateTo;
import eu.mihosoft.vmf.core.ExternalType;

@ExternalType(pkgName = "java.util")
@Annotation(key = "vmf:csharp:external-type", value = "System.Collections.ArrayList")
@Annotation(key = "vmf:typescript:external-type", value = "JavaList")
@Annotation(key = "vmf:typescript:external-module", value = "@vmftest/hosts")
@Annotation(key = "vmf:python:external-type", value = "JavaList")
@Annotation(key = "vmf:python:external-module", value = "vmftest_hosts")
interface List {

}

@ExternalType(pkgName = "eu.mihosoft.vmftest.externaltypes")
@Annotation(key = "vmf:csharp:external-type", value = "Eu.Mihosoft.Vmftest.Externaltypes.Host.ModelAction")
@Annotation(key = "vmf:typescript:external-type", value = "ModelAction")
@Annotation(key = "vmf:typescript:external-module", value = "@vmftest/hosts")
@Annotation(key = "vmf:python:external-type", value = "ModelAction")
@Annotation(key = "vmf:python:external-module", value = "vmftest_hosts")
interface MyAction {

}

@ExternalType(
        pkgName = "eu.mihosoft.vmftest.externaltypes"
)
interface MyType {

}

@ExternalType(pkgName = "java.awt")
@Annotation(key = "vmf:csharp:external-type", value = "Eu.Mihosoft.Vmftest.Externaltypes.Host.Image")
@Annotation(key = "vmf:typescript:external-type", value = "Image")
@Annotation(key = "vmf:typescript:external-module", value = "@vmftest/hosts")
@Annotation(key = "vmf:python:external-type", value = "Image")
@Annotation(key = "vmf:python:external-module", value = "vmftest_hosts")
interface Image {

}

@ExternalType(pkgName = "java.awt.image")
@Annotation(key = "vmf:csharp:external-type", value = "Eu.Mihosoft.Vmftest.Externaltypes.Host.BufferedImage")
@Annotation(key = "vmf:typescript:external-type", value = "BufferedImage")
@Annotation(key = "vmf:typescript:external-module", value = "@vmftest/hosts")
@Annotation(key = "vmf:python:external-type", value = "BufferedImage")
@Annotation(key = "vmf:python:external-module", value = "vmftest_hosts")
interface BufferedImage { }

interface Model {
    String getName();

    List getList();

    List[] getLists();


    // should compile correctly
    java.awt.image.BufferedImage getBImage();

    // should compile as well
    java.awt.image.BufferedImage[] getBImages();

    // should compile as well
    Image[] getImages();

    // should compile as well
    Image getImage();

    @DelegateTo(className = "eu.mihosoft.vmftest.externaltypes.ModelBehavior")
    void runAction(MyAction action);
}

