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
package eu.mihosoft.vmf.csharp;

import eu.mihosoft.vmf.core.Model;
import eu.mihosoft.vmf.core.codegen.CSharpCapabilities;
import eu.mihosoft.vmf.core.codegen.ResolvedModel;
import eu.mihosoft.vmf.core.io.Resource;
import eu.mihosoft.vmf.core.io.ResourceSet;
import org.apache.velocity.VelocityContext;
import org.apache.velocity.app.VelocityEngine;
import org.apache.velocity.runtime.resource.loader.ClasspathResourceLoader;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** C# source backend for the portable VMF model subset. */
public final class CSharpGenerator {
    private static final String MODEL_TEMPLATE = "eu/mihosoft/vmf/csharp/model.vm";

    private CSharpGenerator() {
    }

    /**
     * Generates a C# model from Java VMF declarations.
     *
     * @param output generated source destination
     * @param declarations Java VMF model definitions
     * @throws IOException if the generated source cannot be written
     * @throws IllegalArgumentException if the model requires unsupported C# features
     */
    public static void generate(ResourceSet output, Class<?>... declarations) throws IOException {
        Objects.requireNonNull(output, "output");
        generateModel(output, ResolvedModel.from(Model.newInstance(declarations), declarations));
    }

    public static void generateModel(ResourceSet output, ResolvedModel model) throws IOException {
        CSharpCapabilities.validate(model);
        CSharpRenderModel prepared = new CSharpRenderModel(model);

        // Finish all model checks and rendering before opening any output resource.
        StringWriter rendered = new StringWriter();
        VelocityContext context = new VelocityContext();
        context.put("namespace", prepared.getNamespace());
        context.put("types", prepared.getTypes());
        context.put("sharedBehaviorBindings", prepared.getSharedBehaviorBindings());
        context.put("registrations", prepared.getSnapshots().getRegistrations());
        context.put("aliases", prepared.getSnapshots().getAliases());
        context.put("reflection", prepared.getReflection());
        context.put("externalValueCodecs", prepared.requiresExternalValueCodecs());
        context.put("immutableArgumentChecks", prepared.needsImmutableArgumentChecks());
        context.put("modelTypes", CSharpTypeMetadataRenderModel.prepare(model, prepared));
        Engine.INSTANCE.getTemplate(MODEL_TEMPLATE, StandardCharsets.UTF_8.name()).merge(context, rendered);
        String source = rendered.toString().replace("\r\n", "\n");

        try (Resource resource = output.open(prepared.getOutputPath())) {
            PrintWriter writer = resource.open();
            writer.write(source);
            if (writer.checkError()) {
                throw new IOException("Could not write " + prepared.getOutputPath());
            }
        }
    }

    private static final class Engine {
        private static final VelocityEngine INSTANCE = create();

        private static VelocityEngine create() {
            VelocityEngine engine = new VelocityEngine();
            engine.setProperty("resource.loaders", "classpath");
            engine.setProperty("resource.loader.classpath.class", ClasspathResourceLoader.class.getName());
            engine.setProperty("runtime.strict_mode.enable", true);
            engine.setProperty("parser.space_gobbling", "lines");
            engine.init();
            return engine;
        }
    }
}
