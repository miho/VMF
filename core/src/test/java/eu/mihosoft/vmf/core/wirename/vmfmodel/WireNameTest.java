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
 */
package eu.mihosoft.vmf.core.wirename.vmfmodel;

import eu.mihosoft.vmf.core.Annotation;
import eu.mihosoft.vmf.core.AnnotationInfo;
import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.Id;
import eu.mihosoft.vmf.core.InterfaceOnly;
import eu.mihosoft.vmf.core.Model;
import eu.mihosoft.vmf.core.ModelType;
import eu.mihosoft.vmf.core.Prop;
import eu.mihosoft.vmf.core.VmfReflectionAnnotations;
import eu.mihosoft.vmf.core.WireName;
import eu.mihosoft.vmf.core.codegen.ResolvedModel;
import eu.mihosoft.vmf.core.io.MemoryResourceSet;
import eu.mihosoft.vmf.csharp.CSharpGenerator;
import eu.mihosoft.vmf.python.PythonGenerator;
import eu.mihosoft.vmf.typescript.TypeScriptGenerator;
import org.junit.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.Assert.*;

@InterfaceOnly
interface WireNameTrait {
    @WireName("trait_code")
    @WireName(value = "trait-code", format = WireName.XML)
    String getCode();
}

@WireName("plant")
@WireName(value = "PlantXml", format = WireName.XML)
@WireName(value = "plant_json", format = WireName.JSON)
@WireName(value = "plant_pb", format = "protobuf")
interface WireNamePlant extends WireNameTrait {
    @Id
    String getId();

    @WireName("vol_l")
    @WireName(value = "volume-liters", format = WireName.XML)
    @WireName(value = "vol_pb", format = "protobuf")
    double getVolumeLiters();

    @WireName(value = "$ref", format = WireName.JSON)
    @WireName(value = "ref-id", format = WireName.XML)
    String getExternalRef();

    @Contains
    WireNameUnit[] getUnits();
}

@WireName("unit")
interface WireNameUnit {
    @Id
    String getId();

    String getLabel();
}

// Subtype does NOT inherit type-level @WireName("unit"), but CAN declare its own.
interface WireNameSubUnit extends WireNameUnit {
    int getCapacity();
}

// Overrides inherited property-level @WireName from WireNameTrait.
interface WireNameOverride extends WireNameTrait {
    @Override
    @WireName("custom_code")
    String getCode();
}

// Soft backward compatibility: legacy @Annotation(key = "vmf:wire:type") and vmf:jackson:rename,
// optionally combined with format-specific @WireName overrides.
@Annotation(key = "vmf:wire:type", value = "legacy-item")
@WireName(value = "LegacyItemXml", format = WireName.XML)
interface WireNameLegacy {
    @Annotation(key = "vmf:jackson:rename", value = "legacy_field")
    @WireName(value = "legacy-field", format = WireName.XML)
    String getField();
}

// --- Invalid declarations ---

@WireName("   ")
interface WireNameBlankType {
    String getName();
}

interface WireNameBlankProperty {
    @WireName("")
    String getName();
}

@WireName(value = "plant", format = "XML")
interface WireNameUppercaseFormat {
    String getName();
}

interface WireNameBadFormatChar {
    @WireName(value = "foo", format = "xml:v1")
    String getName();
}

interface WireNameInvalidXmlNCName {
    @WireName(value = "$bad", format = WireName.XML)
    String getName();
}

interface WireNameReservedJsonField {
    @WireName("@vmf-type")
    String getKind();
}

interface WireNameReservedXmlField {
    @WireName(value = "vmf-id", format = WireName.XML)
    String getKey();
}

@WireName("a")
@WireName("b")
interface WireNameDuplicateDefaultType {
    String getName();
}

interface WireNameDuplicateFormatProp {
    @WireName(value = "a", format = WireName.XML)
    @WireName(value = "b", format = WireName.XML)
    String getName();
}

@WireName("a")
@Annotation(key = "vmf:wire:type", value = "b")
interface WireNameConflictsWithLegacyType {
    String getName();
}

interface WireNameConflictsWithLegacyProp {
    @WireName("a")
    @Annotation(key = "vmf:jackson:rename", value = "b")
    String getName();
}

@Annotation(key = "vmf:wire:type:xml", value = "ManualXml")
interface WireNameManualTypeFormatAnnotation {
    String getName();
}

interface WireNameManualPropAnnotation {
    @Annotation(key = "vmf:wire:name", value = "manual")
    String getName();
}

interface WireNameManualPropFormatAnnotation {
    @Annotation(key = "vmf:wire:name:xml", value = "manual-xml")
    String getName();
}

@WireName("shared")
interface WireNameCollideA {
    String getName();
}

@WireName("shared")
interface WireNameCollideB {
    String getName();
}

@WireName("alpha")
@WireName(value = "SameXml", format = WireName.XML)
interface WireNameFormatCollideA {
    String getName();
}

@WireName("beta")
@WireName(value = "SameXml", format = WireName.XML)
interface WireNameFormatCollideB {
    String getName();
}

interface WireNameDuplicatePropField {
    @WireName("same")
    String getFirst();

    @WireName("same")
    String getSecond();
}

interface WireNameDuplicatePropFormatField {
    @WireName("first")
    @WireName(value = "same-xml", format = WireName.XML)
    String getFirst();

    @WireName("second")
    @WireName(value = "same-xml", format = WireName.XML)
    String getSecond();
}

public class WireNameTest {

    @Test
    public void projectsTypeAndPropertyWireNamesIntoReflectionAndResolvedModel() {
        Model model = Model.newInstance(
                WireNameTrait.class, WireNamePlant.class, WireNameUnit.class,
                WireNameSubUnit.class, WireNameOverride.class, WireNameLegacy.class);

        ModelType plant = model.resolveType("eu.mihosoft.vmf.core.wirename.WireNamePlant").orElseThrow();
        assertEquals("plant", plant.getWireTypeName().orElseThrow());
        assertEquals("plant", plant.getWireTypeNameForFormat(WireName.ALL));
        assertEquals("plant_json", plant.getWireTypeNameForFormat(WireName.JSON));
        assertEquals("PlantXml", plant.getWireTypeNameForFormat(WireName.XML));
        assertEquals("plant_pb", plant.getWireTypeNameForFormat("protobuf"));
        assertEquals("plant", plant.getWireTypeNameForFormat(WireName.YAML));

        List<AnnotationInfo> plantAnns = VmfReflectionAnnotations.forType(plant);
        assertEquals("plant", findSingle(plantAnns, "vmf:wire:type"));
        assertEquals("plant_json", findSingle(plantAnns, "vmf:wire:type:json"));
        assertEquals("plant_pb", findSingle(plantAnns, "vmf:wire:type:protobuf"));
        assertEquals("PlantXml", findSingle(plantAnns, "vmf:wire:type:xml"));

        // Property @WireName emits vmf:wire:name and vmf:wire:name:<format>, not vmf:jackson:rename.
        Prop vol = prop(plant, "volumeLiters");
        assertEquals("vol_l", vol.getWireName());
        assertEquals("vol_l", vol.getWireNameForFormat(WireName.JSON));
        assertEquals("volume-liters", vol.getWireNameForFormat(WireName.XML));
        assertEquals("vol_pb", vol.getWireNameForFormat("protobuf"));
        List<AnnotationInfo> volAnns = VmfReflectionAnnotations.forProperty(vol);
        assertEquals("vol_l", findSingle(volAnns, "vmf:wire:name"));
        assertEquals("vol_pb", findSingle(volAnns, "vmf:wire:name:protobuf"));
        assertEquals("volume-liters", findSingle(volAnns, "vmf:wire:name:xml"));
        assertTrue(volAnns.stream().noneMatch(a -> "vmf:jackson:rename".equals(a.getKey())));

        // Format-only property @WireName falls back to model property name for other formats.
        Prop extRef = prop(plant, "externalRef");
        assertEquals("externalRef", extRef.getWireName());
        assertEquals("$ref", extRef.getWireNameForFormat(WireName.JSON));
        assertEquals("ref-id", extRef.getWireNameForFormat(WireName.XML));
        assertEquals("externalRef", extRef.getWireNameForFormat(WireName.YAML));
        List<AnnotationInfo> extRefAnns = VmfReflectionAnnotations.forProperty(extRef);
        assertTrue(extRefAnns.stream().noneMatch(a -> "vmf:wire:name".equals(a.getKey())));
        assertEquals("$ref", findSingle(extRefAnns, "vmf:wire:name:json"));
        assertEquals("ref-id", findSingle(extRefAnns, "vmf:wire:name:xml"));

        // Inherited property-level @WireName from @InterfaceOnly trait.
        Prop inheritedCode = prop(plant, "code");
        assertEquals("trait_code", inheritedCode.getWireName());
        assertEquals("trait-code", inheritedCode.getWireNameForFormat(WireName.XML));
        List<AnnotationInfo> codeAnns = VmfReflectionAnnotations.forProperty(inheritedCode);
        assertEquals("trait_code", findSingle(codeAnns, "vmf:wire:name"));
        assertEquals("trait-code", findSingle(codeAnns, "vmf:wire:name:xml"));

        // Overridden getter replaces inherited @WireName.
        ModelType overrideType = model.resolveType("eu.mihosoft.vmf.core.wirename.WireNameOverride").orElseThrow();
        Prop overriddenCode = prop(overrideType, "code");
        assertEquals("custom_code", overriddenCode.getWireName());
        assertEquals("custom_code", overriddenCode.getWireNameForFormat(WireName.XML));

        // Type-level @WireName is NOT inherited by subtypes.
        ModelType subUnit = model.resolveType("eu.mihosoft.vmf.core.wirename.WireNameSubUnit").orElseThrow();
        assertTrue(subUnit.getWireTypeName().isEmpty());
        assertEquals(subUnit.getFullTypeName(), subUnit.getWireTypeNameForFormat(WireName.ALL));

        // Soft backward compatibility: legacy @Annotation(key = "vmf:wire:type") + vmf:jackson:rename
        // combined with format-specific @WireName overrides without duplicate reflection entries.
        ModelType legacy = model.resolveType("eu.mihosoft.vmf.core.wirename.WireNameLegacy").orElseThrow();
        assertEquals("legacy-item", legacy.getWireTypeName().orElseThrow());
        assertEquals("LegacyItemXml", legacy.getWireTypeNameForFormat(WireName.XML));
        List<AnnotationInfo> legacyAnns = VmfReflectionAnnotations.forType(legacy);
        assertEquals(1, legacyAnns.stream().filter(a -> "vmf:wire:type".equals(a.getKey())).count());
        assertEquals("legacy-item", findSingle(legacyAnns, "vmf:wire:type"));
        assertEquals("LegacyItemXml", findSingle(legacyAnns, "vmf:wire:type:xml"));

        Prop legacyField = prop(legacy, "field");
        assertEquals("legacy_field", legacyField.getWireName());
        assertEquals("legacy-field", legacyField.getWireNameForFormat(WireName.XML));
        List<AnnotationInfo> legacyFieldAnns = VmfReflectionAnnotations.forProperty(legacyField);
        assertEquals("legacy_field", findSingle(legacyFieldAnns, "vmf:jackson:rename"));
        assertEquals("legacy-field", findSingle(legacyFieldAnns, "vmf:wire:name:xml"));
        assertTrue(legacyFieldAnns.stream().noneMatch(a -> "vmf:wire:name".equals(a.getKey())));

        // ResolvedModel exposes default and per-format wire names cleanly.
        ResolvedModel resolved = ResolvedModel.from(
                model,
                WireNameTrait.class, WireNamePlant.class, WireNameUnit.class,
                WireNameSubUnit.class, WireNameOverride.class, WireNameLegacy.class);
        ResolvedModel.Type resolvedPlant = resolved.findType("WireNamePlant").orElseThrow();
        assertEquals("plant", resolvedPlant.getWireTypeName());
        assertEquals("plant_json", resolvedPlant.getWireTypeName("json"));
        assertEquals("PlantXml", resolvedPlant.getWireTypeName("xml"));
        assertEquals("plant_pb", resolvedPlant.getWireTypeName("protobuf"));
        assertEquals("plant", resolvedPlant.getWireTypeName("yaml"));
        ResolvedModel.Property resolvedExtRef = resolvedPlant.getEffectiveProperties().stream()
                .filter(p -> "externalRef".equals(p.getName())).findFirst().orElseThrow();
        assertEquals("externalRef", resolvedExtRef.getWireName());
        assertEquals("$ref", resolvedExtRef.getWireName("json"));
        assertEquals("ref-id", resolvedExtRef.getWireName("xml"));
    }

    @Test
    public void emitsWireNamesAcrossCSharpTypeScriptAndPythonGenerators() throws IOException {
        Class<?>[] sources = {
                WireNameTrait.class, WireNamePlant.class, WireNameUnit.class, WireNameLegacy.class
        };
        MemoryResourceSet csharp = new MemoryResourceSet();
        CSharpGenerator.generate(csharp, sources);
        String csSnapshot = csharp.asString();
        assertTrue(csSnapshot.contains("FormatWireNames ="));
        assertTrue(csSnapshot.contains("[\"xml\"] = \"PlantXml\""));
        assertTrue(csSnapshot.contains("[\"json\"] = \"plant_json\""));
        assertTrue(csSnapshot.contains("[\"xml\"] = \"volume-liters\""));
        assertTrue(csSnapshot.contains("[\"json\"] = \"$ref\""));
        assertTrue(csSnapshot.contains("vmf:wire:type:protobuf"));
        assertTrue(csSnapshot.contains("vmf:wire:name:protobuf"));
        assertTrue(csSnapshot.contains("vmf:wire:name"));

        MemoryResourceSet ts = new MemoryResourceSet();
        TypeScriptGenerator.generate(ts, sources);
        String tsCode = ts.asString();
        assertTrue(tsCode.contains("[\"plant_json\"]: \"eu.mihosoft.vmf.core.wirename.WireNamePlant\""));
        assertTrue(tsCode.contains("wireName: \"$ref\""));
        assertTrue(tsCode.contains("wireName: \"vol_l\""));
        assertTrue(tsCode.contains("\"vmf:wire:type:xml\", \"PlantXml\""));
        assertTrue(tsCode.contains("\"vmf:wire:name:protobuf\", \"vol_pb\""));

        MemoryResourceSet py = new MemoryResourceSet();
        PythonGenerator.generate(py, sources);
        String pyCode = py.asString();
        assertTrue(pyCode.contains("\"plant_json\": \"eu.mihosoft.vmf.core.wirename.WireNamePlant\""));
        assertTrue(pyCode.contains("wire_name=\"$ref\""));
        assertTrue(pyCode.contains("wire_name=\"vol_l\""));
        assertTrue(pyCode.contains("(\"vmf:wire:type:xml\", \"PlantXml\")"));
        assertTrue(pyCode.contains("(\"vmf:wire:name:protobuf\", \"vol_pb\")"));
    }

    @Test
    public void rejectsInvalidWireNameDeclarations() {
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameBlankType.class));
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameBlankProperty.class));
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameUppercaseFormat.class));
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameBadFormatChar.class));
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameInvalidXmlNCName.class));
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameReservedJsonField.class));
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameReservedXmlField.class));
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameDuplicateDefaultType.class));
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameDuplicateFormatProp.class));
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameConflictsWithLegacyType.class));
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameConflictsWithLegacyProp.class));
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameManualTypeFormatAnnotation.class));
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameManualPropAnnotation.class));
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameManualPropFormatAnnotation.class));
        assertThrows(IllegalArgumentException.class,
                () -> Model.newInstance(WireNameCollideA.class, WireNameCollideB.class));
        assertThrows(IllegalArgumentException.class,
                () -> Model.newInstance(WireNameFormatCollideA.class, WireNameFormatCollideB.class));
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameDuplicatePropField.class));
        assertThrows(IllegalArgumentException.class, () -> Model.newInstance(WireNameDuplicatePropFormatField.class));
    }

    private static Prop prop(ModelType type, String name) {
        return type.getImplementation().getProperties().stream()
                .filter(p -> name.equals(p.getName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing property " + name));
    }

    private static String findSingle(List<AnnotationInfo> annotations, String key) {
        List<AnnotationInfo> matches = annotations.stream()
                .filter(a -> key.equals(a.getKey()))
                .collect(java.util.stream.Collectors.toList());
        assertEquals("Expected exactly one annotation for key " + key, 1, matches.size());
        return matches.get(0).getValue();
    }
}
