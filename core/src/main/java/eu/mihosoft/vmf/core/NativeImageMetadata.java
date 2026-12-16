/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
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

import eu.mihosoft.vmf.core.io.ResourceSet;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Reachability metadata for the reflective operations on a generated Java model. */
final class NativeImageMetadata {
    private NativeImageMetadata() {}

    static void write(ResourceSet output, Model model, String catalog) throws IOException {
        List<String> entries = new ArrayList<>();
        entries.add(methods(catalog, "getTypes"));
        // Jackson also queries the implementation's superinterfaces when identifying model values.
        entries.add(query(catalog + "$ObjectInternal"));
        entries.add(query(model.getPackageName() + "." + VMFEngineProperties.VMF_IMPL_PKG_EXT + ".VCloneableInternal"));
        for (ModelType type : model.getTypes()) {
            String api = type.getFullTypeName();
            String builder = api + "$Builder";
            Implementation implementation = type.getImplementation();
            String impl = implementation.getPackageName() + "." + implementation.getTypeName();
            // ModelMethod looks up delegated operations. Jackson and journals inspect builder overloads.
            entries.add(declaredMethods(api));
            entries.add(query(api + "[]"));
            entries.add(query(builder + "[]"));
            if (!type.isImmutable()) {
                entries.add(declaredMethods(type.getReadOnlyInterface().getFullTypeName()));
                entries.add(query(implementation.getPackageName() + ".__VMF_TYPE_" + implementation.getTypeName()));
            }
            if (type.isInterfaceOnly()) {
                entries.add(query(builder));
                entries.add(methods(builder + "$__VMF_" + type.getTypeName() + "_Metadata", "<init>"));
                continue;
            }

            if (!type.isImmutable()) {
                var view = type.getReadOnlyImplementation();
                entries.add(query(view.getPackageName() + "." + view.getTypeName()));
            }
            entries.add(declaredMethods(builder));
            String builderImpl = impl + "$Builder" + VMFEngineProperties.VMF_IMPL_CLASS_EXT;
            if (type.isImmutable()) {
                // Immutable operations live on the implementation. Replay calls withX on the concrete builder.
                entries.add(implementation.getMethodDelegations().isEmpty()
                        ? methods(impl, "__vmf_snapshotMetadata", "asReadOnly") : declaredMethods(impl));
                entries.add("{\"type\":\"" + builderImpl + "\",\"allDeclaredMethods\":true,\"allPublicConstructors\":true}");
            } else {
                entries.add(methods(impl, "<init>", "__vmf_snapshotMetadata", "asReadOnly"));
                entries.add(methods(builderImpl, "<init>"));
            }
        }
        // One file per package so independent models can share a source root and a JAR.
        String path = "META-INF/native-image/eu.mihosoft.vmf/" + model.getPackageName() + "/reachability-metadata.json";
        try (var resource = output.open(path)) {
            resource.open().write("{\n  \"reflection\": [\n    " + String.join(",\n    ", entries) + "\n  ]\n}\n");
        }
    }

    private static String query(String name) {
        return "{\"type\":\"" + name + "\"}";
    }

    private static String declaredMethods(String name) {
        return "{\"type\":\"" + name + "\",\"allDeclaredMethods\":true}";
    }

    private static String methods(String name, String... names) {
        List<String> methods = new ArrayList<>();
        for (String method : names) {
            methods.add("{\"name\":\"" + method + "\",\"parameterTypes\":[]}");
        }
        return "{\"type\":\"" + name + "\",\"methods\":[" + String.join(",", methods) + "]}";
    }
}
