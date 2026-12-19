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
package eu.mihosoft.vmf.jackson.test.wirename;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.toml.TomlMapper;
import com.fasterxml.jackson.dataformat.xml.XmlFactory;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import eu.mihosoft.vmf.jackson.VMFJacksonModule;
import eu.mihosoft.vmf.jackson.VMFJsonSchemaGenerator;
import eu.mihosoft.vmf.runtime.core.journal.ChangeJournal;
import eu.mihosoft.vmf.runtime.core.journal.JournalBinding;
import eu.mihosoft.vmf.runtime.core.journal.JournalRecorder;
import eu.mihosoft.vmf.runtime.core.journal.JournalReplayer;
import eu.mihosoft.vmf.runtime.core.journal.ModelJournalBinding;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class WireNameSerializationTest {

    private static VMFJacksonModule newModule(boolean references) {
        return VMFJacksonModule.newInstance(VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL)
                .withModelWireTypeAliases(WirePlant.class)
                .withReferences(references);
    }

    private static WirePlant samplePlant() {
        WireTank tank = WireTank.newBuilder()
                .withId("tank-1")
                .withVolumeLiters(250.5)
                .withMaxPressureBar(4.2)
                .build();
        WireUnit unit = WireUnit.newBuilder()
                .withId("unit-1")
                .withVolumeLiters(80.0)
                .build();
        LegacyTag tag = LegacyTag.newBuilder()
                .withId("tag-1")
                .withLabel("alpha")
                .build();
        WirePlant plant = WirePlant.newBuilder()
                .withId("plant-1")
                .withName("Pilot")
                .withExternalRef("urn:plant:pilot")
                .build();
        plant.getUnits().add(tank);
        plant.getUnits().add(unit);
        plant.setPrimaryUnit(tank);
        plant.getLegacyTags().add(tag);
        return plant;
    }

    @Test
    void nestedWireNamesSurviveIndependentYamlParser() throws Exception {
        ObjectMapper mapper = new YAMLMapper().registerModule(newModule(true));
        try (var parser = new YAMLFactory().createParser(mapper.writeValueAsString(samplePlant()))) {
            assertNull(parser.getCodec());
            WirePlant plant = mapper.readerFor(WirePlant.class).readValue(parser);
            assertSame(plant.getUnits().get(0), plant.getPrimaryUnit());
            assertInstanceOf(WireTank.class, plant.getPrimaryUnit());
            assertEquals(250.5, plant.getPrimaryUnit().getVolumeLiters());
        }
    }

    @Test
    void nestedWireNamesSurviveIndependentXmlParser() throws Exception {
        ObjectMapper mapper = new XmlMapper().registerModule(newModule(true));
        try (var parser = new XmlFactory().createParser(mapper.writeValueAsString(samplePlant()))) {
            assertNull(parser.getCodec());
            WirePlant plant = mapper.readerFor(WirePlant.class).readValue(parser);
            assertSame(plant.getUnits().get(0), plant.getPrimaryUnit());
            assertInstanceOf(WireTank.class, plant.getPrimaryUnit());
            assertEquals(250.5, plant.getPrimaryUnit().getVolumeLiters());
        }
    }

    @Test
    void roundTripsSeparateWireNamesAcrossJsonXmlYamlAndCustomToml() throws Exception {
        WirePlant plant = samplePlant();

        // 1. JSON (uses default @WireName + JSON-specific "$ref" + legacy vmf:jackson:rename)
        ObjectMapper jsonMapper = new ObjectMapper().registerModule(newModule(true));
        String json = jsonMapper.writeValueAsString(plant);
        JsonNode jsonTree = jsonMapper.readTree(json);
        assertEquals("Pilot", jsonTree.get("display_name").asText());
        assertEquals("urn:plant:pilot", jsonTree.get("$ref").asText());
        assertEquals("tank-1", jsonTree.get("primary_unit").asText());
        assertEquals("tank", jsonTree.at("/units/0/@vmf-type").asText());
        assertEquals(250.5, jsonTree.at("/units/0/vol_l").asDouble());
        assertEquals(4.2, jsonTree.at("/units/0/max_bar").asDouble());
        assertEquals("unit", jsonTree.at("/units/1/@vmf-type").asText());
        assertEquals("alpha", jsonTree.at("/legacyTags/0/tag_label").asText());

        WirePlant fromJson = jsonMapper.readValue(json, WirePlant.class);
        assertEquals("Pilot", fromJson.getName());
        assertEquals("urn:plant:pilot", fromJson.getExternalRef());
        assertSame(fromJson.getUnits().get(0), fromJson.getPrimaryUnit());
        assertTrue(fromJson.getPrimaryUnit() instanceof WireTank);
        assertEquals(4.2, ((WireTank) fromJson.getPrimaryUnit()).getMaxPressureBar());
        assertEquals("alpha", fromJson.getLegacyTags().get(0).getLabel());

        // 2. XML (uses format = "xml" overrides for root, discriminator, and property elements)
        XmlMapper xmlMapper = new XmlMapper();
        xmlMapper.registerModule(newModule(true));
        String xml = xmlMapper.writeValueAsString(plant);
        assertTrue(xml.startsWith("<PlantXml>"), "Expected XML root <PlantXml>, got: " + xml);
        assertTrue(xml.contains("<display-name>Pilot</display-name>"), xml);
        assertTrue(xml.contains("<external-ref>urn:plant:pilot</external-ref>"), xml);
        assertTrue(xml.contains("<plant-units>"), xml);
        assertTrue(xml.contains("<vmf-type>TankXml</vmf-type>"), xml);
        assertTrue(xml.contains("<volume-liters>250.5</volume-liters>"), xml);
        assertTrue(xml.contains("<max-bar>4.2</max-bar>"), xml);
        assertTrue(xml.contains("<primary-unit>tank-1</primary-unit>"), xml);
        assertTrue(xml.contains("<tag_label>alpha</tag_label>"), xml);

        WirePlant fromXml = xmlMapper.readValue(xml, WirePlant.class);
        assertEquals("Pilot", fromXml.getName());
        assertEquals("urn:plant:pilot", fromXml.getExternalRef());
        assertSame(fromXml.getUnits().get(0), fromXml.getPrimaryUnit());
        assertTrue(fromXml.getPrimaryUnit() instanceof WireTank);
        assertEquals(250.5, fromXml.getPrimaryUnit().getVolumeLiters());
        assertEquals(4.2, ((WireTank) fromXml.getPrimaryUnit()).getMaxPressureBar());
        assertEquals("alpha", fromXml.getLegacyTags().get(0).getLabel());

        // 3. YAML (uses format = "yaml" overrides where present, falling back to default)
        YAMLMapper yamlMapper = new YAMLMapper();
        yamlMapper.registerModule(newModule(true));
        String yaml = yamlMapper.writeValueAsString(plant);
        assertTrue(yaml.contains("plant_name_yaml:"), yaml);
        assertTrue(yaml.contains("tank_yaml"), yaml);
        assertTrue(yaml.contains("vol_yaml:"), yaml);
        assertTrue(yaml.contains("externalRef:"), yaml); // no yaml override, falls back to model name

        WirePlant fromYaml = yamlMapper.readValue(yaml, WirePlant.class);
        assertEquals("Pilot", fromYaml.getName());
        assertEquals("urn:plant:pilot", fromYaml.getExternalRef());
        assertSame(fromYaml.getUnits().get(0), fromYaml.getPrimaryUnit());
        assertEquals(250.5, fromYaml.getPrimaryUnit().getVolumeLiters());

        // 4. Custom extensible format ("toml") works without changing vmf-core or vmf-jackson!
        // Note: Jackson's TomlParser wraps a TreeTraversingParser with null ObjectCodec, so
        // withFormat("toml") lets the deserializer select the custom format explicitly as well.
        WireTank soloTank = WireTank.newBuilder()
                .withId("tank-solo")
                .withVolumeLiters(12.5)
                .withMaxPressureBar(3.0)
                .build();
        TomlMapper tomlMapper = new TomlMapper();
        tomlMapper.registerModule(newModule(false).withFormat("toml"));
        String toml = tomlMapper.writeValueAsString(soloTank);
        assertTrue(toml.contains("vol_toml = 12.5"), toml);
        assertTrue(toml.contains("tank_toml"), toml);
        assertTrue(toml.contains("max_bar = 3.0"), toml);

        WireUnit fromToml = tomlMapper.readValue(toml, WireUnit.class);
        assertTrue(fromToml instanceof WireTank);
        assertEquals(12.5, fromToml.getVolumeLiters());
        assertEquals(3.0, ((WireTank) fromToml).getMaxPressureBar());

        // Also verify custom format override works over plain ObjectMapper (e.g. "protobuf").
        ObjectMapper customMapper = new ObjectMapper().registerModule(newModule(false).withFormat("protobuf"));
        String pbJson = customMapper.writeValueAsString(soloTank);
        assertTrue(pbJson.contains("\"vol_pb\":12.5"), pbJson);
        WireUnit fromPbJson = customMapper.readValue(pbJson, WireUnit.class);
        assertTrue(fromPbJson instanceof WireTank);
        assertEquals(12.5, fromPbJson.getVolumeLiters());
    }

    @Test
    void jsonSchemaAndChangeJournalAndReflectionHonorWireNames() throws Exception {
        // Draft-07 JSON Schema uses JSON-specific overrides and default @WireName.
        JsonNode schema = VMFJsonSchemaGenerator.createObjectMapper().valueToTree(
                VMFJsonSchemaGenerator.newInstance(VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL)
                        .withModelWireTypeAliases(WirePlant.class)
                        .withReferences(true)
                        .generateSchema(WirePlant.class));
        assertTrue(schema.at("/properties/display_name").isObject());
        assertTrue(schema.at("/properties/$ref").isObject());
        assertTrue(schema.at("/properties/primary_unit").isObject());
        assertTrue(schema.at("/definitions/tank/properties/vol_l").isObject());
        assertTrue(schema.at("/definitions/legacy-tag/properties/tag_label").isObject());

        // Automatic JournalBinding uses format = "journal" wire type & property names.
        ModelJournalBinding binding = JournalBinding.forModel("wire.plant", 1, WirePlant.class)
                .withWirePropertyNames();
        WirePlant checkpoint = samplePlant();
        ObjectMapper jsonMapper = new ObjectMapper().registerModule(newModule(true));
        WirePlant working = jsonMapper.readValue(jsonMapper.writeValueAsString(checkpoint), WirePlant.class);

        ChangeJournal journal = JournalRecorder.recordFrame(working, binding, "cp-1", 0L, model -> {
            model.setName("Updated");
            WireTank t2 = WireTank.newBuilder()
                    .withId("tank-2")
                    .withVolumeLiters(500.0)
                    .withMaxPressureBar(6.0)
                    .build();
            model.getUnits().add(t2);
        });

        String journalJson = jsonMapper.writeValueAsString(journal);
        assertTrue(journalJson.contains("\"plant_name_j\""), journalJson);
        assertTrue(journalJson.contains("\"tank/v1\""), journalJson);
        assertTrue(journalJson.contains("\"vol_journal\""), journalJson);

        WirePlant replayed = JournalReplayer.replay(checkpoint, binding, "cp-1", journal);
        assertEquals("Updated", replayed.getName());
        assertEquals(3, replayed.getUnits().size());
        assertTrue(replayed.getUnits().get(2) instanceof WireTank);
        assertEquals(500.0, replayed.getUnits().get(2).getVolumeLiters());

        // Reflection exposes generic key/value vmf:wire:* annotations (including custom "protobuf")
        // while keeping legacy vmf:jackson:rename intact on LegacyTag.
        WirePlant plant = samplePlant();
        assertEquals("plant", plant.vmf().reflect().annotationByKey("vmf:wire:type").orElseThrow().getValue());
        assertEquals("PlantXml", plant.vmf().reflect().annotationByKey("vmf:wire:type:xml").orElseThrow().getValue());
        assertEquals("plant/v1", plant.vmf().reflect().annotationByKey("vmf:wire:type:journal").orElseThrow().getValue());
        assertEquals("display_name", plant.vmf().reflect().propertyByName("name").orElseThrow()
                .annotationByKey("vmf:wire:name").orElseThrow().getValue());
        assertEquals("display-name", plant.vmf().reflect().propertyByName("name").orElseThrow()
                .annotationByKey("vmf:wire:name:xml").orElseThrow().getValue());
        assertEquals("vol_pb", plant.getPrimaryUnit().vmf().reflect().propertyByName("volumeLiters").orElseThrow()
                .annotationByKey("vmf:wire:name:protobuf").orElseThrow().getValue());
        assertEquals("tag_label", plant.getLegacyTags().get(0).vmf().reflect().propertyByName("label").orElseThrow()
                .annotationByKey("vmf:jackson:rename").orElseThrow().getValue());
    }
}
