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
package eu.mihosoft.vmftest.interfacereflection;

import eu.mihosoft.jcompiler.JCompiler;
import eu.mihosoft.vmf.VMF;
import eu.mihosoft.vmf.core.io.MemoryResource;
import eu.mihosoft.vmf.core.io.MemoryResourceSet;
import eu.mihosoft.vmf.runtime.core.PropertyMetadata;
import eu.mihosoft.vmf.runtime.core.Type;
import eu.mihosoft.vmf.runtime.core.internal.ReflectImpl;
import org.junit.Test;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

public class InterfaceReflectionTest {

    @Test
    public void packagesNativeImageMetadataAlongsideTheGeneratedModel() throws Exception {
        String path = "/META-INF/native-image/eu.mihosoft.vmf/" + Named.class.getPackageName()
                + "/reachability-metadata.json";
        try (var input = Named.class.getResourceAsStream(path)) {
            assertNotNull(path, input);
            String metadata = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(metadata.contains(Named.class.getName() + "$Builder$__VMF_Named_Metadata"));
            assertTrue(metadata.contains(RobotArm.class.getPackageName() + ".impl.RobotArmImpl$BuilderImpl"));
        }
    }

    @Test
    public void discoveredInterfaceExposesOnlyItsOwnContract() {
        var arm = RobotArm.newInstance();
        var model = arm.vmf().reflect();
        Type named = model.allTypes().stream().filter(t -> t.getName().equals(Named.class.getName()))
                .findFirst().orElseThrow();

        assertEquals(2, model.type().reflect().propertyMetadata().size());
        assertTrue(named.isInterfaceOnly());
        var reflection = named.reflect();
        assertSame(named, reflection.type());
        assertEquals(model.allTypes(), reflection.allTypes());
        assertTrue(reflection.annotationByKey("vmf:type:interface-only").isPresent());
        assertTrue(reflection.propertyByName("angle").isEmpty());
        List<PropertyMetadata> metadata = reflection.propertyMetadata();
        assertEquals(1, metadata.size());
        var name = metadata.get(0);
        assertEquals("name", name.getName());
        assertEquals(String.class.getName(), name.getTypeName());
        assertTrue(name.annotations().stream().anyMatch(a -> a.getKey().equals("label")
                && a.getValue().equals("Display name")));
        assertEquals(name.annotations(), reflection.propertyByName("name").orElseThrow().annotations());
        assertThrows(UnsupportedOperationException.class, metadata::clear);
        assertThrows(UnsupportedOperationException.class, name.annotations()::clear);

        model.propertyByName("name").orElseThrow().set("Axis");
        assertEquals("Axis", arm.getName());
    }

    @Test
    public void inheritedDeclarationsWorkWithoutAnyConcreteSubtype() {
        var inspection = Inspection.type().reflect();
        assertEquals("Inspection \"A\"", inspection.annotationByKey("label").orElseThrow().getValue());
        assertEquals("id", inspection.annotationByKey("vmf:type:id-property").orElseThrow().getValue());
        var names = inspection.propertyMetadata().stream().map(PropertyMetadata::getName).collect(Collectors.toList());
        assertEquals(List.of("id", "limit", "name", "tags", "target"), names);
        var limit = inspection.propertyByName("limit").orElseThrow();
        assertEquals(1, limit.getMultiplicity().getLower());
        assertEquals(1, limit.getConstraints().size());
        assertFalse(limit.getConstraints().get(0).isSatisfiedBy(-1.0));
        assertTrue(limit.getConstraints().get(0).isSatisfiedBy(90.0));
        assertThrows(UnsupportedOperationException.class, limit.getConstraints()::clear);
        var tags = inspection.propertyByName("tags").orElseThrow().getType();
        assertTrue(tags.isListType());
        assertEquals(String.class.getName(), tags.getElementTypeName().orElseThrow());
        var target = inspection.propertyByName("target").orElseThrow().getType();
        assertEquals(Named.type(), target);
        assertTrue(target.isInterfaceOnly());
        assertEquals(1, target.reflect().propertyMetadata().size());
        assertTrue(Marker.type().reflect().propertyMetadata().isEmpty());
    }

    @Test
    public void inheritedJavaMarkersDoNotMakeAnInterfaceConstructible() {
        var monitor = Monitor.type().reflect();
        Type arm = monitor.propertyByName("arm").orElseThrow().getType();
        assertTrue(arm.isInterfaceOnly());
        assertEquals(3, arm.reflect().propertyMetadata().size());
        assertFalse(arm.superTypes().get(0).isInterfaceOnly());
    }

    @Test
    public void immutableInterfaceHasMetadataButNoBuilder() throws Exception {
        // Only Java supports @Immutable and @InterfaceOnly on the same declaration.
        // Generate that combination here, separately from the shared model packages.
        var source = new MemoryResource();
        try (var writer = new PrintWriter(source.openForWriting(), false, StandardCharsets.UTF_8)) {
            writer.append("package sample.readings.vmfmodel;\n")
                    .append("import eu.mihosoft.vmf.core.*;\n")
                    .append("@Immutable @InterfaceOnly interface Reading { double getValue(); }\n")
                    .append("@Immutable interface AngleReading extends Reading {}\n")
                    .append("interface Monitor { Reading getReading(); }\n");
        }
        var output = new MemoryResourceSet();
        VMF.generate(output, source);
        var compiler = JCompiler.newInstance();
        for (var file : output.getMemSet().values()) compiler.addSource(file.asString());
        var classes = compiler.compileAll().checkNoErrors(true).loadClasses();
        Type monitor = (Type) classes.get("sample.readings.Monitor").getMethod("type").invoke(null);
        Type angle = (Type) classes.get("sample.readings.AngleReading").getMethod("type").invoke(null);
        Class<?> declaration = classes.get("sample.readings.Reading");

        Type reading = monitor.reflect().propertyByName("reading").orElseThrow().getType();
        assertTrue(reading.isInterfaceOnly());
        assertEquals("double", reading.reflect().propertyMetadata().get(0).getTypeName());
        assertEquals(declaration.getMethod("type").invoke(null), reading);
        assertTrue(angle.superTypes().get(0).isInterfaceOnly());
        assertFalse(angle.isInterfaceOnly());
        assertThrows(NoSuchMethodException.class, () -> declaration.getMethod("newBuilder"));
    }

    @Test
    @SuppressWarnings("deprecation")
    public void declarationsHaveNoFactoryOrInstanceAccess() {
        assertThrows(NoSuchMethodException.class, () -> Named.class.getMethod("newBuilder"));
        assertThrows(NoSuchMethodException.class, () -> Named.class.getMethod("newInstance"));
        assertTrue(ReflectImpl.generatedDeclaration(Named.class).isEmpty());
        var reflection = Named.type().reflect();
        assertThrows(UnsupportedOperationException.class, reflection.properties()::clear);
        assertThrows(UnsupportedOperationException.class, reflection.annotations()::clear);
        var name = reflection.propertyByName("name").orElseThrow();
        assertRequiresInstance(name::get);
        assertRequiresInstance(() -> name.set("invalid"));
        assertRequiresInstance(name::unset);
        assertRequiresInstance(name::isSet);
        assertRequiresInstance(name::getDefault);
        assertRequiresInstance(() -> name.setDefault("invalid"));
        assertRequiresInstance(() -> name.addChangeListener(change -> fail()));
    }

    private static void assertRequiresInstance(Runnable operation) {
        var failure = assertThrows(RuntimeException.class, operation::run);
        assertTrue(failure.getMessage().contains("without access to an instance"));
    }

    public interface Legacy {}

    @Test
    @SuppressWarnings("deprecation")
    public void olderGeneratedModelsExplainHowToObtainMissingMetadata() {
        Type legacy = Type.newInstance(true, false, true, Legacy.class.getName(), Legacy.class);
        var failure = assertThrows(IllegalStateException.class, legacy::reflect);
        assertTrue(failure.getMessage().contains(Legacy.class.getName()));
        assertTrue(failure.getMessage().contains("Regenerate"));
    }
}
