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
package eu.mihosoft.vmf.cli;

import eu.mihosoft.vmf.GenerationTarget;
import eu.mihosoft.vmf.VMF;
import eu.mihosoft.vmf.GenerationOptions;
import eu.mihosoft.vmf.core.codegen.WireLock;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/** Generates model sources from a set of Java VMF declarations. */
public final class GenerateModel {
    private GenerateModel() {
    }

    public static void main(String[] args) throws IOException {
        String targets = Arrays.stream(GenerationTarget.values())
                .map(target -> target.name().toLowerCase(Locale.ROOT))
                .collect(Collectors.joining("|"));
        boolean update = args.length > 0 && args[0].equals("--update-wire-lock");
        if (args.length < (update ? 2 : 3)) {
            throw new IllegalArgumentException(
                    "Usage: GenerateModel <" + targets + "> <output-directory> [--wire-lock path] <model.java>..."
                            + " or GenerateModel --update-wire-lock [--allow-breaking|--retire-changed] <model.java>...");
        }

        Path lock = null;
        var files = new ArrayList<File>();
        var change = WireLock.Change.UPDATE;
        var options = new java.util.LinkedHashMap<String, String>();
        for (int i = update ? 1 : 2; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--allow-breaking") || arg.equals("--retire-changed")) {
                if (!update || change != WireLock.Change.UPDATE)
                    throw new IllegalArgumentException("Select one policy with --update-wire-lock");
                change = arg.equals("--allow-breaking") ? WireLock.Change.ALLOW_BREAKING : WireLock.Change.RETIRE_CHANGED;
            } else if (arg.startsWith("--")) {
                if (++i == args.length) throw new IllegalArgumentException("Missing value for " + arg);
                if (arg.equals("--wire-lock")) lock = Path.of(args[i]);
                else if (!update && java.util.Set.of("--proto-package", "--java-package", "--csharp-namespace",
                        "--go-package").contains(arg)) options.put(arg, args[i]);
                else throw new IllegalArgumentException("Unknown option " + arg);
            } else files.add(new File(arg));
        }
        File[] sources = files.toArray(new File[0]);
        if (update) {
            VMF.updateWireLock(lock == null ? VMF.adjacentLock(sources) : lock, change, sources);
            return;
        }
        GenerationTarget target;
        try {
            target = GenerationTarget.valueOf(args[0].toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("Unknown generation target '" + args[0]
                    + "'. Choose " + targets + ".", error);
        }

        if (lock == null && options.isEmpty()) VMF.generate(target, new File(args[1]), sources);
        else VMF.generate(target, new File(args[1]), new GenerationOptions(lock == null ? VMF.adjacentLock(sources) : lock)
                .protoPackage(options.get("--proto-package")).javaPackage(options.get("--java-package"))
                .csharpNamespace(options.get("--csharp-namespace")).goPackage(options.get("--go-package")), sources);
    }
}
