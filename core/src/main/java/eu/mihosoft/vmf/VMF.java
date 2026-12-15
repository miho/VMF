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
package eu.mihosoft.vmf;

import eu.mihosoft.jcompiler.JCompiler;
import eu.mihosoft.vmf.core.CodeGenerator;
import eu.mihosoft.vmf.core.Model;
import eu.mihosoft.vmf.core.codegen.ProtobufWirePlan;
import eu.mihosoft.vmf.core.codegen.ResolvedModel;
import eu.mihosoft.vmf.core.codegen.WireLock;
import eu.mihosoft.vmf.protobuf.ProtobufGenerator;
import eu.mihosoft.vmf.core.TypeUtil;
import eu.mihosoft.vmf.core.io.FileResourceSet;
import eu.mihosoft.vmf.core.io.IOUtils;
import eu.mihosoft.vmf.core.io.Resource;
import eu.mihosoft.vmf.core.io.ResourceSet;
import eu.mihosoft.vmf.csharp.CSharpGenerator;
import eu.mihosoft.vmf.python.PythonGenerator;
import eu.mihosoft.vmf.typescript.TypeScriptGenerator;
import io.github.classgraph.ClassGraph;

import java.io.File;
import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

/**
 * This class performs the code generation of a given VMF model.
 * 
 * Created by miho on 03.01.2017.
 *
 * @author Michael Hoffer <info@michaelhoffer.de>
 */
public class VMF {
    
    private VMF() {
        //
    }

    /**
     * Generates code for the specified model definition.
     *
     * @param outputDir output directory for the generated code, e.g., '<em>main/java/src-gen</em>'
     * @param interfaces model interfaces (all interfaces must be in the same package,
     *                   package must end with '.vmfmodel')
     * @throws IOException if the code generation fails due to I/O related problems
     * @throws IllegalArgumentException if the specified model is empty
     */
    public static void generate(File outputDir, Class<?>... interfaces) throws IOException {
        new CodeGenerator().generate(new FileResourceSet(outputDir),interfaces);
    }

    /**
     * Generates code for the specified model definition.
     *
     * @param resourceSet target resource set
     * @param interfaces model interfaces (all interfaces must be in the same package,
     *                   package must end with '.vmfmodel')
     * @throws IOException if the code generation fails due to I/O related problems
     * @throws IllegalArgumentException if the specified model is empty
     */
    public static void generate(ResourceSet resourceSet, Class<?>... interfaces) throws IOException {
        new CodeGenerator().generate(resourceSet, interfaces);
    }


    /**
     * Generates a model for the selected target from already compiled model interfaces.
     *
     * @param target output language
     * @param output target resource set
     * @param interfaces model interfaces from one package ending with '.vmfmodel'
     * @throws IOException if an output resource cannot be written
     * @throws IllegalArgumentException if the model is invalid or unsupported by the target
     */
    public static void generate(GenerationTarget target, ResourceSet output, Class<?>... interfaces) throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(output, "output");
        generate(target, output, null, interfaces);
    }

    /** Generate from compiled declarations using an explicit wire lock, if supplied. */
    public static void generate(GenerationTarget target, ResourceSet output, GenerationOptions options,
                                Class<?>... interfaces) throws IOException {
        if (target == GenerationTarget.PROTOBUF && options == null)
            throw new IllegalArgumentException("Protobuf requires " + WireLock.FILE + ". " + WireLock.UPDATE);
        Model model = Model.newInstance(interfaces);
        if (options != null) {
            var plan = ProtobufWirePlan.prepare(ResolvedModel.from(model, interfaces), interfaces,
                    options.wireLock(), WireLock.Change.VERIFY);
            if (target == GenerationTarget.PROTOBUF) {
                ProtobufGenerator.generate(output, plan, options);
                return;
            }
            model.setWirePlan(plan);
        }
        switch (target) {
            case JAVA:
                new CodeGenerator().generateModel(output, model);
                break;
            case CSHARP:
                CSharpGenerator.generateModel(output, ResolvedModel.from(model, interfaces));
                break;
            case TYPESCRIPT:
                TypeScriptGenerator.generateModel(output, ResolvedModel.from(model, interfaces));
                break;
            case PYTHON:
                PythonGenerator.generateModel(output, ResolvedModel.from(model, interfaces));
                break;
            default:
                throw new IllegalArgumentException("Unsupported generation target: " + target);
        }
    }

    /**
     * Compiles Java VMF model declarations and generates sources for the selected target.
     * Uses the thread context classloader for model dependencies when it is a URL classloader.
     *
     * @param target output language
     * @param outputDir output directory
     * @param sourceFiles model declarations from one package ending with '.vmfmodel'
     * @throws IOException if compilation or output fails
     * @throws IllegalArgumentException if the model is invalid or unsupported by the target
     */
    public static void generate(GenerationTarget target, File outputDir, File... sourceFiles) throws IOException {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        URLClassLoader modelLoader = loader instanceof URLClassLoader ? (URLClassLoader) loader : null;
        generate(target, new FileResourceSet(outputDir), modelLoader, sourceFiles);
    }

    /**
     * Compiles Java VMF declarations with the given dependency classloader and generates sources
     * for the selected target.
     *
     * @param target output language
     * @param output target resource set
     * @param classLoader model dependency classloader, or null to use the compiler default
     * @param sourceFiles model declarations from one package ending with '.vmfmodel'
     * @throws IOException if compilation or output fails
     * @throws IllegalArgumentException if the model is invalid or unsupported by the target
     */
    public static void generate(
            GenerationTarget target, ResourceSet output, URLClassLoader classLoader, File... sourceFiles)
            throws IOException {
        Path lock = adjacentLock(sourceFiles);
        generate(target, output, Files.notExists(lock) ? null : new GenerationOptions(lock),
                compileDefinitions(classLoader, sourceFiles));
    }

    public static Path adjacentLock(File... sources) {
        if (sources.length == 0) throw new IllegalArgumentException("No VMF declarations supplied");
        return sources[0].toPath().toAbsolutePath().resolveSibling(WireLock.FILE);
    }

    public static void generate(GenerationTarget target, File output, GenerationOptions options,
                                File... sources) throws IOException {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        generate(target, new FileResourceSet(output), options,
                compileDefinitions(loader instanceof URLClassLoader ? (URLClassLoader) loader : null, sources));
    }

    /** Explicit maintenance operation. Normal generation never modifies model sources. */
    public static void updateWireLock(Path lock, WireLock.Change change, Class<?>... declarations) throws IOException {
        if (change == WireLock.Change.VERIFY) throw new IllegalArgumentException("Choose a wire lock update policy");
        var model = ResolvedModel.from(Model.newInstance(declarations), declarations);
        ProtobufWirePlan.prepare(model, declarations, lock, change).lock().write(lock);
    }

    public static void updateWireLock(Path lock, WireLock.Change change, File... sources) throws IOException {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        updateWireLock(lock, change, loader instanceof URLClassLoader ? (URLClassLoader) loader : null, sources);
    }

    public static void updateWireLock(Path lock, WireLock.Change change, URLClassLoader loader,
                                      File... sources) throws IOException {
        updateWireLock(lock, change, compileDefinitions(loader, sources));
    }

    public static void updateWireLock(File lock, String policy, ClassLoader loader, String packageName) throws IOException {
        updateWireLock(lock.toPath(), WireLock.Change.valueOf(policy),
                listClassesInPackage(loader, packageName).toArray(new Class<?>[0]));
    }

    public static void generate(GenerationTarget target, File output, ClassLoader loader, String packageName,
                                File lock) throws IOException {
        generate(target, new FileResourceSet(output), new GenerationOptions(lock.toPath()),
                listClassesInPackage(loader, packageName).toArray(new Class<?>[0]));
    }

    /**
     * Generates code for the specified model definition. The context classloader of the current thread is used to
     * locate the model interfaces.
     *
     * @param outputDir output directory for the generated code, e.g., '<em>main/java/src-gen</em>'
     * @param packageName package that contains the model interfaces
     *                    (all interfaces must be in the same package, package must end with '.vmfmodel')
     * @throws IOException if the code generation fails due to I/O related problems
     * @throws IllegalArgumentException if the specified model is empty
     */
    /**
     * Generates code for a target language from the compiled model interfaces of a package.
     *
     * @param target the language to generate
     * @param outputDir output directory for the generated code
     * @param classLoader the class loader that contains the compiled model interfaces
     * @param packageName the package of the model interfaces (ends with '.vmfmodel')
     * @throws IOException if the code generation fails due to I/O related problems
     * @throws IllegalArgumentException if the model is empty or uses features the target does not support
     */
    public static void generate(GenerationTarget target, File outputDir, ClassLoader classLoader, String packageName)
            throws IOException {
        Collection<Class<?>> interfaces = listClassesInPackage(classLoader, packageName);
        generate(target, new FileResourceSet(outputDir), interfaces.toArray(new Class[interfaces.size()]));
    }

    /**
     * Generates code for a target language from model source files.
     *
     * @param target the language to generate
     * @param outputDir output directory for the generated code
     * @param classLoader the class loader that contains the dependencies of the model interfaces
     * @param sourceFiles source files that contain the interface definitions (one package ending with '.vmfmodel')
     * @throws IOException if the code generation fails due to I/O related problems
     * @throws IllegalArgumentException if the model is empty or uses features the target does not support
     */
    public static void generate(GenerationTarget target, File outputDir, URLClassLoader classLoader,
                                File... sourceFiles) throws IOException {
        generate(target, new FileResourceSet(outputDir), classLoader, sourceFiles);
    }

    public static void generate(File outputDir, String packageName) throws IOException {
        Collection<Class<?>> interfaces = listClassesInPackage(
                Thread.currentThread().getContextClassLoader(), packageName);
        generate(outputDir,interfaces.toArray(new Class[interfaces.size()]));
    }

    /**
     * Generates code for the specified model definition.
     *
     * @param outputDir output resource set for the generated code, e.g., '<em>main/java/src-gen</em>'
     * @param classLoader the classloader that shall be used to locate the model interfaces in the specified package
     * @param packageName package that contains the model interfaces
     *                    (all interfaces must be in the same package, package must end with '.vmfmodel')
     * @throws IOException if the code generation fails due to I/O related problems
     * @throws IllegalArgumentException if the specified model is empty
     */
    public static void generate(ResourceSet outputDir, ClassLoader classLoader, String packageName) throws IOException {
        Collection<Class<?>> interfaces = listClassesInPackage(classLoader, packageName);
        generate(outputDir,interfaces.toArray(new Class[interfaces.size()]));
    }

    /**
     * Generates code for the specified model definition.
     *
     * @param outputDir output directory for the generated code, e.g., '<em>main/java/src-gen</em>'
     * @param classLoader the classloader that shall be used to locate the model interfaces in the specified package
     * @param packageName package that contains the model interfaces
     *                    (all interfaces must be in the same package, package must end with '.vmfmodel')
     * @throws IOException if the code generation fails due to I/O related problems
     * @throws IllegalArgumentException if the specified model is empty
     */
    public static void generate(File outputDir, ClassLoader classLoader, String packageName) throws IOException {
        Collection<Class<?>> interfaces = listClassesInPackage(classLoader, packageName);
        generate(outputDir,interfaces.toArray(new Class[interfaces.size()]));
    }

    /**
     * Generates code for the specified model definition.
     *
     * @param outputDir output resource set for the generated code, e.g., '<em>main/java/src-gen</em>'
     * @param classLoader the classloader that shall be used to locate the dependencies of the model interfaces
     * @param sourceFiles source files that contain the interface definitions
     *                    (all interfaces must be in the same package, package must end with '.vmfmodel')
     * @throws IOException if the code generation fails due to I/O related problems
     * @throws IllegalArgumentException if the specified model is empty
     */
    public static void generate(ResourceSet outputDir, URLClassLoader classLoader, File... sourceFiles) throws IOException {
        generate(GenerationTarget.JAVA, outputDir, classLoader, sourceFiles);
    }

    private static Class<?>[] compileDefinitions(URLClassLoader classLoader, File... sourceFiles) throws IOException {

        JCompiler compiler = JCompiler.newInstance();

        if(classLoader!=null) {
            compiler.setParentClassLoader(classLoader);
        }

        for(File f : sourceFiles) {
            String code = new String(Files.readAllBytes(f.toPath()), Charset.forName("UTF-8"));
            try {
                compiler.addSource(code);
            } catch (Exception ex) {
                throw new IOException("Cannot add source file '"+f+"'", ex);
            }
        }

        Map<String,Class<?>> modelClasses;

        try {
            modelClasses = compiler.compileAll().checkNoErrors(true).loadClasses();
        } catch (Exception ex) {
            throw new IOException("Cannot compile model definitions.", ex);
        }

        return modelClasses.values().toArray(new Class<?>[0]);
    }

    /**
     * Generates code for the specified model definition.
     *
     * @param outputDir output resource set for the generated code, e.g., '<em>main/java/src-gen</em>'
     * @param sourceFiles source files that contain the interface definitions
     *                    (all interfaces must be in the same package, package must end with '.vmfmodel')
     * @throws IOException if the code generation fails due to I/O related problems
     * @throws IllegalArgumentException if the specified model is empty
     */
    public static void generate(ResourceSet outputDir, File... sourceFiles) throws IOException {

        URLClassLoader contextLoader = null;
        if(Thread.currentThread().getContextClassLoader() instanceof URLClassLoader) {
            contextLoader = (URLClassLoader) Thread.currentThread().getContextClassLoader();
        }

        generate(outputDir,contextLoader,sourceFiles);
    }

    /**
     * Generates code for the specified model definition.
     *
     * @param outputDir output resource set for the generated code, e.g., '<em>main/java/src-gen</em>'
     * @param classLoader the classloader that shall be used to locate the dependencies of the model interfaces
     * @param resources resources that contain the interface definitions
     *                    (all interfaces must be in the same package, package must end with '.vmfmodel')
     * @throws IOException if the code generation fails due to I/O related problems
     * @throws IllegalArgumentException if the specified model is empty
     */
    public static void generate(ResourceSet outputDir, URLClassLoader classLoader, Resource... resources) throws IOException {

        JCompiler compiler = JCompiler.newInstance();

        if(classLoader!=null) {
            compiler.setParentClassLoader(classLoader);
        }

        for(Resource f : resources) {

            String code = IOUtils.resourceToString(f);
            try {
                compiler.addSource(code);
            } catch (Exception ex) {
                throw new IOException("Cannot add source file '"+f+"'", ex);
            }
        }

        Map<String,Class<?>> modelClasses;

        try {
            modelClasses = compiler.compileAll().checkNoErrors(true).loadClasses();
        } catch (Exception ex) {
            throw new IOException("Cannot compile model definitions.", ex);
        }

        generate(outputDir,modelClasses.values().toArray(new Class[modelClasses.values().size()]));
    }

    /**
     * Generates code for the specified model definition.
     *
     * @param outputDir output resource set for the generated code, e.g., '<em>main/java/src-gen</em>'
     * @param resources resources that contain the interface definitions
     *                    (all interfaces must be in the same package, package must end with '.vmfmodel')
     * @throws IOException if the code generation fails due to I/O related problems
     * @throws IllegalArgumentException if the specified model is empty
     */
    public static void generate(ResourceSet outputDir, Resource... resources) throws IOException {

        URLClassLoader contextLoader = null;
        if(Thread.currentThread().getContextClassLoader() instanceof URLClassLoader) {
            contextLoader = (URLClassLoader) Thread.currentThread().getContextClassLoader();
        }

        generate(outputDir,contextLoader,resources);
    }

    /**
     * Generates code for the specified model definition.
     *
     * @param outputDir output directory for the generated code, e.g., '<em>main/java/src-gen</em>'
     * @param classLoader the classloader that shall be used to locate the dependencies of the model interfaces
     * @param sourceFiles source files that contain the interface definitions
     *                    (all interfaces must be in the same package, package must end with '.vmfmodel')
     * @throws IOException if the code generation fails due to I/O related problems
     * @throws IllegalArgumentException if the specified model is empty
     */
    public static void generate(File outputDir, URLClassLoader classLoader, File... sourceFiles) throws IOException {
        // url classloader is used since java compiler api is limited to classpath based configuration which is not
        // possible without 
        generate(new FileResourceSet(outputDir),classLoader,sourceFiles);
    }

    /**
     * Generates code for the specified model definition.
     *
     * @param outputDir output directory for the generated code, e.g., '<em>main/java/src-gen</em>'
     * @param sourceFiles source files that contain the interface definitions
     *                    (all interfaces must be in the same package, package must end with '.vmfmodel')
     * @throws IOException if the code generation fails due to I/O related problems
     * @throws IllegalArgumentException if the specified model is empty
     */
    public static void generate(File outputDir, File... sourceFiles) throws IOException {
        generate(new FileResourceSet(outputDir), sourceFiles);
    }

    /**
     * Lists all classes in the specified package.
     * @param classLoader classloader used for searching the package content
     * @param packageName package name
     * @return all classes in the specified package
     *
     * @throws IllegalArgumentException if the specified model is empty
     */
    private static Collection<Class<?>> listClassesInPackage(ClassLoader classLoader, String packageName) {
        List<String> clsNames = new ClassGraph().whitelistPackages(packageName).enableAllInfo()
                .addClassLoader(classLoader)
                .scan().getAllClasses().getNames();      

        return clsNames.stream().map(clsName->loadClass(classLoader, clsName)).
                filter(cls->cls!=null).filter(cls->{
                    // Annotations from other packages are allowed since we use them inside the model.
                    // Thus, we remove annotations originating from other packages from this list to prevent
                    // error messages.
                    //
                    // Other classes originating from other packages are not removed since we generate an error message
                    // in this case to prevent illegal code generation.
                    return Objects.equals(TypeUtil.getPackageName(cls),packageName)||!cls.isAnnotation();
                }).
                collect(Collectors.toList());
    }

    /**
     * Loads a class from a specified classloader.
     * @param classLoader classloader that shall be used for classloading
     * @param clsName the name of the class to load
     * @return the reuested class or {@code null} if the requested class cannot be found
     *
     * @throws IllegalArgumentException if the specified model is empty
     */
    private static Class<?> loadClass(ClassLoader classLoader,String clsName) {
        try {
            return classLoader.loadClass(clsName);
        } catch (ClassNotFoundException e) {
            //
        }

        return null;
    }

}
