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
package eu.mihosoft.vmf.jackson.test.stableid;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import eu.mihosoft.vmf.jackson.VMFDocumentFormat;
import eu.mihosoft.vmf.jackson.VMFJacksonModule;
import eu.mihosoft.vmf.jackson.VMFJournalCodec;
import eu.mihosoft.vmf.jackson.VMFJsonSchemaGenerator;
import eu.mihosoft.vmf.runtime.core.journal.ChangeJournal;
import eu.mihosoft.vmf.runtime.core.journal.JournalBinding;
import eu.mihosoft.vmf.runtime.core.journal.JournalRecorder;
import eu.mihosoft.vmf.runtime.core.journal.JournalReplayer;
import eu.mihosoft.vmf.runtime.core.journal.ModelJournalBinding;
import org.junit.jupiter.api.Test;

import java.io.StringWriter;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StableIdAndJournalBindingTest {

    private static final UUID SENSOR_1 = UUID.fromString("980e13c6-84a0-49d6-821d-737269635aef");
    private static final UUID SENSOR_2 = UUID.fromString("11111111-2222-3333-4444-555555555555");

    @Test
    void replayIdentifiesEachHeaderMismatchBeforeApplyingFrames() {
        Plant root = Plant.newBuilder().withId("plant-1").build();
        var binding = JournalBinding.forModel("Plant", 1, Plant.class);
        var journal = new ChangeJournal("Plant", 1, "plant-1", "ckpt-0", 0, List.of());
        Plant copy = JournalReplayer.replay(root, binding, "ckpt-0", journal);
        assertNotSame(root, copy);
        assertEquals("plant-1", copy.getId());

        assertEquals("Model ID mismatch. Binding expects 'Gauge', journal contains 'Plant'.",
                assertThrows(IllegalArgumentException.class, () -> JournalReplayer.replay(root,
                        JournalBinding.forModel("Gauge", 1, Plant.class), "ckpt-0", journal)).getMessage());
        assertEquals("Model version mismatch. Binding expects 2, journal contains 1.",
                assertThrows(IllegalArgumentException.class, () -> JournalReplayer.replay(root,
                        JournalBinding.forModel("Plant", 2, Plant.class), "ckpt-0", journal)).getMessage());
        assertEquals("Checkpoint ID mismatch. Caller supplied 'other', journal contains 'ckpt-0'.",
                assertThrows(IllegalArgumentException.class, () ->
                        JournalReplayer.replay(root, binding, "other", journal)).getMessage());
        root.setId("other");
        assertEquals("Root ID mismatch. Checkpoint contains 'other', journal contains 'plant-1'.",
                assertThrows(IllegalArgumentException.class, () ->
                        JournalReplayer.replay(root, binding, "ckpt-0", journal)).getMessage());
        assertEquals("other", root.getId());
    }

    private static ObjectMapper jsonMapper() {
        return new ObjectMapper().registerModule(
                VMFJacksonModule.newInstance(VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL)
                        .withModelWireTypeAliases(Plant.class)
                        .withReferences(true));
    }

    private static YAMLMapper yamlMapper() {
        YAMLMapper mapper = new YAMLMapper();
        mapper.registerModule(
                VMFJacksonModule.newInstance(VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL)
                        .withModelWireTypeAliases(Plant.class)
                        .withReferences(true));
        return mapper;
    }

    private static XmlMapper xmlMapper() {
        XmlMapper mapper = new XmlMapper();
        mapper.registerModule(
                VMFJacksonModule.newInstance(VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL)
                        .withModelWireTypeAliases(Plant.class)
                        .withReferences(true));
        return mapper;
    }

    private static Plant samplePlant() {
        Vessel v1 = Vessel.newBuilder().withId("vessel-1").withLabel("Feed").withVolume(12.5).build();
        Vessel v2 = Vessel.newBuilder().withId("vessel-2").withLabel("Mix").withVolume(25.0).build();
        Sensor s1 = Sensor.newBuilder().withUid(SENSOR_1).withKind("level").build();
        Note n1 = Note.newBuilder().withText("pinned").build();
        Note n2 = Note.newBuilder().withText("plain").build();
        Plant plant = Plant.newBuilder()
                .withId("plant-1")
                .withName("Pilot")
                .withVessels(v1, v2)
                .withSensors(s1)
                .withNotes(n1, n2)
                .withPrimaryVessel(v2)
                .withWatchedSensors(s1, s1)
                .withPinnedNote(n1)
                .build();
        return plant;
    }

    @Test
    void snapshotFactoriesPreserveDefaultsAndAcceptExistingWireDocuments() throws Exception {
        var plain = VMFJacksonModule.newInstance();
        assertEquals(VMFJacksonModule.ReferenceMode.REJECT, plain.getReferenceMode());
        assertFalse(VMFJsonSchemaGenerator.newInstance().isReferencesEnabled());
        var plant = samplePlant();
        var mapper = new ObjectMapper().registerModule(VMFJacksonModule.newInstance()
                .withModelWireTypeAliases(Plant.class).withReferences(true));
        assertThrows(JsonMappingException.class, () -> new ObjectMapper().registerModule(plain)
                .writeValueAsString(plant));
        String oldJson = jsonMapper().writeValueAsString(plant);
        Plant restored = mapper.readValue(oldJson, Plant.class);
        assertSame(restored.getVessels().get(1), restored.getPrimaryVessel());
        assertEquals(oldJson, mapper.writeValueAsString(restored));
        assertEquals(VMFJsonSchemaGenerator.newInstance(VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL)
                        .withReferences(true).generateSchemaAsString(Plant.class),
                VMFJsonSchemaGenerator.newInstance().withReferences(true).generateSchemaAsString(Plant.class));
        var release = VMFJacksonModule.RUNTIME_TYPE.RELEASE;
        var schema = VMFJsonSchemaGenerator.newInstance(release);
        assertFalse(schema.isReferencesEnabled());
        assertEquals(VMFJsonSchemaGenerator.newInstance().withReferences(true).generateSchemaAsString(Plant.class),
                schema.withReferences(true).generateSchemaAsString(Plant.class));
        assertFalse(VMFJsonSchemaGenerator.newInstance(release).isReferencesEnabled());
        VMFJacksonModule.newInstance(release).withReferences(true);
        assertEquals(VMFJacksonModule.ReferenceMode.REJECT, VMFJacksonModule.newInstance(release).getReferenceMode());
        assertThrows(NullPointerException.class, () -> VMFJacksonModule.newInstance(null));
        assertThrows(NullPointerException.class, () -> VMFJsonSchemaGenerator.newInstance(null));
    }

    @Test
    void callerOwnedJsonGeneratorWritesIndependentGraphsWithoutInstallingACodec() throws Exception {
        ObjectMapper mapper = jsonMapper();
        var buffer = new StringWriter();
        var writer = mapper.writerFor(Plant.class);
        try (var generator = new JsonFactory().createGenerator(buffer)) {
            generator.writeStartArray();
            writer.writeValue(generator, samplePlant());
            writer.writeValue(generator, samplePlant());
            generator.writeEndArray();
            assertNull(generator.getCodec());
        }
        Plant[] plants = mapper.readValue(buffer.toString(), Plant[].class);
        assertEquals(2, plants.length);
        assertNotSame(plants[0].getPinnedNote(), plants[1].getPinnedNote());
        for (Plant plant : plants) {
            assertSame(plant.getNotes().get(0), plant.getPinnedNote());
            assertSame(plant.getVessels().get(1), plant.getPrimaryVessel());
        }
    }

    @Test
    void callerOwnedJsonParserRestoresIdsAndLeavesCodecUntouched() throws Exception {
        ObjectMapper mapper = jsonMapper();
        try (var parser = new JsonFactory().createParser(mapper.writeValueAsBytes(samplePlant()))) {
            Plant copy = mapper.readerFor(Plant.class).readValue(parser);
            assertEquals(SENSOR_1, copy.getSensors().get(0).getUid());
            assertSame(copy.getSensors().get(0), copy.getWatchedSensors().get(1));
            assertSame(copy.getNotes().get(0), copy.getPinnedNote());
            assertNull(parser.getCodec());
        }
    }

    @Test
    void callerOwnedJsonParserStillEnforcesDuplicateFieldsAndNumericRange() throws Exception {
        var reader = jsonMapper().readerFor(Vessel.class);
        for (String invalid : List.of("{\"id\":\"a\",\"id\":\"b\"}", "{\"id\":\"a\",\"vol_l\":1e-500}")) {
            try (var parser = new JsonFactory().createParser(invalid)) {
                assertThrows(JsonMappingException.class, () -> reader.readValue(parser), invalid);
            }
        }
    }

    @Test
    void optionBRoundTripsAcrossJsonYamlAndXmlAndValidatesAgainstDraft07Schema() throws Exception {
        Plant original = samplePlant();

        // JSON: @Id types omit @vmf-id; Note without @Id falls back to synthetic @vmf-id = "1".
        ObjectMapper json = jsonMapper();
        String jsonText = json.writeValueAsString(original);
        JsonNode root = json.readTree(jsonText);
        assertNull(root.get("@vmf-id"));
        assertEquals("plant-1", root.get("id").asText());
        assertEquals("vessel-2", root.get("primaryVessel").asText());
        assertNull(root.at("/vessels/0/@vmf-id").textValue());
        assertNull(root.at("/vessels/1/@vmf-id").textValue());
        assertEquals("plant-1", root.at("/vessels/1/primaryFor").asText());
        assertNull(root.at("/sensors/0/@vmf-id").textValue());
        assertEquals(SENSOR_1.toString(), root.at("/watchedSensors/0").asText());
        assertEquals("1", root.at("/notes/0/@vmf-id").asText());
        assertNull(root.at("/notes/1/@vmf-id").textValue());
        assertEquals("1", root.get("pinnedNote").asText());

        // Draft-07 schema omits @vmf-id on mutable @Id types, keeps it on Note, and validates the payload.
        JsonNode schema = VMFJsonSchemaGenerator.createObjectMapper().valueToTree(
                VMFJsonSchemaGenerator.newInstance(VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL)
                        .withModelWireTypeAliases(Plant.class)
                        .withReferences(true)
                        .generateSchema(Plant.class));
        assertFalse(schema.at("/properties/@vmf-id").isObject(), "Plant declares @Id so schema omits @vmf-id");
        assertFalse(schema.at("/definitions/" + Vessel.class.getName() + "/properties/@vmf-id").isObject());
        assertFalse(schema.at("/definitions/" + Sensor.class.getName() + "/properties/@vmf-id").isObject());
        assertTrue(schema.at("/definitions/" + Note.class.getName() + "/properties/@vmf-id").isObject(),
                "Note has no @Id so schema keeps synthetic @vmf-id");
        var errors = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V7).getSchema(schema).validate(root);
        assertTrue(errors.isEmpty(), "Expected payload to match Draft-07 schema: " + errors);

        Plant fromJson = json.readValue(jsonText, Plant.class);
        assertSame(fromJson.getVessels().get(1), fromJson.getPrimaryVessel());
        assertSame(fromJson, fromJson.getVessels().get(1).getPrimaryFor());
        assertSame(fromJson.getSensors().get(0), fromJson.getWatchedSensors().get(0));
        assertSame(fromJson.getNotes().get(0), fromJson.getPinnedNote());

        // YAML round-trip
        YAMLMapper yaml = yamlMapper();
        String yamlText = yaml.writeValueAsString(original);
        assertFalse(yamlText.contains("\"@vmf-id\": \"plant-1\""));
        Plant fromYaml = yaml.readValue(yamlText, Plant.class);
        assertSame(fromYaml.getVessels().get(1), fromYaml.getPrimaryVessel());
        assertSame(fromYaml.getSensors().get(0), fromYaml.getWatchedSensors().get(0));
        assertSame(fromYaml.getNotes().get(0), fromYaml.getPinnedNote());

        // XML round-trip
        XmlMapper xml = xmlMapper();
        String xmlText = xml.writeValueAsString(original);
        assertTrue(xmlText.contains("<primaryVessel>vessel-2</primaryVessel>"), xmlText);
        assertTrue(xmlText.contains("<vmf-id>1</vmf-id>"), xmlText);
        Plant fromXml = xml.readValue(xmlText, Plant.class);
        assertSame(fromXml.getVessels().get(1), fromXml.getPrimaryVessel());
        assertSame(fromXml, fromXml.getVessels().get(1).getPrimaryFor());
        assertSame(fromXml.getSensors().get(0), fromXml.getWatchedSensors().get(0));
        assertSame(fromXml.getNotes().get(0), fromXml.getPinnedNote());
    }

    @Test
    void journalBindingForModelEliminatesManualIdTypeAndFactorySwitches() throws Exception {
        Plant checkpoint = Plant.newBuilder()
                .withId("plant-1")
                .withName("Initial")
                .withVessels(Vessel.newBuilder().withId("v-1").withLabel("Feed").withVolume(10.0).build())
                .build();

        ModelJournalBinding binding = JournalBinding.forModel("plant.twin", 1, Plant.class)
                .withWirePropertyNames();

        Plant working = checkpoint.vmf().content().deepCopy();
        ChangeJournal journal = JournalRecorder.recordFrame(working, binding, "cp-0", 0L, model -> {
            model.setName("Updated");
            Vessel v2 = Vessel.newBuilder().withId("v-2").withLabel("Reactor").withVolume(42.5).build();
            Sensor s2 = Sensor.newBuilder().withUid(SENSOR_2).withKind("temp").build();
            model.getVessels().add(v2);
            model.getSensors().add(s2);
            model.setPrimaryVessel(v2);
            model.getWatchedSensors().add(s2);
        });

        // Wire property rename (vol_l) and vmf:wire:type ("plant") are picked up automatically.
        String canonicalJson = VMFJournalCodec.write(journal);
        assertTrue(canonicalJson.contains("\"vol_l\""), canonicalJson);
        assertTrue(canonicalJson.contains(SENSOR_2.toString()), canonicalJson);

        // Replay via canonical codec
        Plant replayed = JournalReplayer.replay(checkpoint, binding, "cp-0", VMFJournalCodec.read(canonicalJson));
        assertEquals("Updated", replayed.getName());
        assertEquals(2, replayed.getVessels().size());
        assertEquals("v-2", replayed.getPrimaryVessel().getId());
        assertEquals(42.5, replayed.getPrimaryVessel().getVolume(), 1e-9);
        assertSame(replayed.getVessels().get(1), replayed.getPrimaryVessel());
        assertSame(replayed, replayed.getVessels().get(1).getPrimaryFor());
        assertEquals(1, replayed.getSensors().size());
        assertEquals(SENSOR_2, replayed.getSensors().get(0).getUid());
        assertSame(replayed.getSensors().get(0), replayed.getWatchedSensors().get(0));

        // Direct ChangeJournal serialization & deserialization via VMFJacksonModule (JSON & YAML)
        ObjectMapper json = jsonMapper();
        String moduleJson = json.writeValueAsString(journal);
        assertEquals(json.readTree(canonicalJson), json.readTree(moduleJson));
        ChangeJournal decodedJson = json.readValue(moduleJson, ChangeJournal.class);
        Plant replayedFromModuleJson = JournalReplayer.replay(checkpoint, binding, "cp-0", decodedJson);
        assertEquals("Updated", replayedFromModuleJson.getName());
        assertEquals(SENSOR_2, replayedFromModuleJson.getWatchedSensors().get(0).getUid());

        YAMLMapper yaml = yamlMapper();
        String moduleYaml = yaml.writeValueAsString(journal);
        ChangeJournal decodedYaml = yaml.readValue(moduleYaml, ChangeJournal.class);
        Plant replayedFromModuleYaml = JournalReplayer.replay(checkpoint, binding, "cp-0", decodedYaml);
        assertEquals("Updated", replayedFromModuleYaml.getName());
        assertSame(replayedFromModuleYaml.getVessels().get(1), replayedFromModuleYaml.getPrimaryVessel());

        // Direct ChangeJournal serialization & deserialization via VMFJacksonModule in XML (canonical <vmf-journal>)
        XmlMapper xml = xmlMapper();
        String moduleXml = xml.writeValueAsString(journal);
        assertTrue(moduleXml.startsWith("<vmf-journal>") && moduleXml.endsWith("</vmf-journal>"), moduleXml);
        assertTrue(moduleXml.contains("<transactions><transaction>"), moduleXml);

        // Cross-interchange between XmlMapper and VMFJournalCodec XML
        ChangeJournal decodedByCodec = VMFJournalCodec.read(moduleXml, VMFDocumentFormat.XML);
        Plant replayedCodecFromModuleXml = JournalReplayer.replay(checkpoint, binding, "cp-0", decodedByCodec);
        assertSame(replayedCodecFromModuleXml.getVessels().get(1), replayedCodecFromModuleXml.getPrimaryVessel());
        assertEquals(SENSOR_2, replayedCodecFromModuleXml.getWatchedSensors().get(0).getUid());

        String codecXml = VMFJournalCodec.write(journal, VMFDocumentFormat.XML);
        ChangeJournal decodedByXmlMapper = xml.readValue(codecXml, ChangeJournal.class);
        assertEquals(VMFJournalCodec.write(journal), VMFJournalCodec.write(decodedByXmlMapper));
        Plant replayedModuleFromCodecXml = JournalReplayer.replay(checkpoint, binding, "cp-0", decodedByXmlMapper);
        assertSame(replayedModuleFromCodecXml.getVessels().get(1), replayedModuleFromCodecXml.getPrimaryVessel());

        ChangeJournal roundTrippedModuleXml = xml.readValue(moduleXml, ChangeJournal.class);
        assertEquals(VMFJournalCodec.write(journal), VMFJournalCodec.write(roundTrippedModuleXml));
    }

    public static final class JournalEnvelope {
        public String label;
        public ChangeJournal journal;
    }

    @Test
    void xmlMapperChangeJournalHandlesSpecialTextPrettyPrintingStrictDuplicatesNestedAndRejections() throws Exception {
        Plant checkpoint = Plant.newBuilder()
                .withId("plant-xml")
                .withName("Initial")
                .withVessels(Vessel.newBuilder().withId("v-1").withLabel("A").withVolume(1.0).build())
                .build();
        ModelJournalBinding binding = JournalBinding.forModel("plant.xml", 1, Plant.class);

        Plant working = checkpoint.vmf().content().deepCopy();
        ChangeJournal journal;
        try (JournalRecorder recorder = JournalRecorder.start(working, binding, "cp-xml", 10L)) {
            working.setName(null);
            recorder.publishFrame();
            working.setName("");
            recorder.publishFrame();
            working.setName("   ");
            recorder.publishFrame();
            working.setName("\t\n");
            recorder.publishFrame();
            working.setName("line1\r\nline2\u0007Grüße🔧");
            recorder.publishFrame();
            journal = recorder.finish();
        }

        XmlMapper prettyStrictXml = xmlMapper();
        prettyStrictXml.enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);
        prettyStrictXml.enable(com.fasterxml.jackson.core.JsonGenerator.Feature.STRICT_DUPLICATE_DETECTION);

        String written = prettyStrictXml.writeValueAsString(journal);
        assertTrue(written.contains("null=\"true\""), written);
        assertTrue(written.contains("encoding=\"base64\""), written);

        // Codec reads XmlMapper output identically
        ChangeJournal fromCodec = VMFJournalCodec.read(written, VMFDocumentFormat.XML);
        assertEquals(VMFJournalCodec.write(journal), VMFJournalCodec.write(fromCodec));

        // XmlMapper reads both its own pretty output and canonical VMFJournalCodec XML
        ChangeJournal fromPretty = prettyStrictXml.readValue(written, ChangeJournal.class);
        assertEquals(VMFJournalCodec.write(journal), VMFJournalCodec.write(fromPretty));
        ChangeJournal fromCanonical = prettyStrictXml.readValue(
                VMFJournalCodec.write(journal, VMFDocumentFormat.XML), ChangeJournal.class);
        assertEquals(VMFJournalCodec.write(journal), VMFJournalCodec.write(fromCanonical));

        Plant replayed = JournalReplayer.replay(checkpoint, binding, "cp-xml", fromPretty);
        assertEquals("line1\r\nline2\u0007Grüße🔧", replayed.getName());

        // Empty journal (transactions empty)
        ChangeJournal empty = JournalRecorder.recordFrame(
                checkpoint.vmf().content().deepCopy(), binding, "cp-empty", 0L, model -> {});
        String emptyXml = prettyStrictXml.writeValueAsString(empty);
        assertEquals(VMFJournalCodec.write(empty),
                VMFJournalCodec.write(prettyStrictXml.readValue(emptyXml, ChangeJournal.class)));
        assertEquals(VMFJournalCodec.write(empty),
                VMFJournalCodec.write(VMFJournalCodec.read(emptyXml, VMFDocumentFormat.XML)));

        // Nested ChangeJournal inside a regular XML wrapper POJO
        JournalEnvelope envelope = new JournalEnvelope();
        envelope.label = "batch-1";
        envelope.journal = journal;
        String wrappedXml = prettyStrictXml.writeValueAsString(envelope);
        JournalEnvelope restoredEnvelope = prettyStrictXml.readValue(wrappedXml, JournalEnvelope.class);
        assertEquals("batch-1", restoredEnvelope.label);
        assertEquals(VMFJournalCodec.write(journal), VMFJournalCodec.write(restoredEnvelope.journal));

        // Strict rejections on invalid XML
        XmlMapper xml = xmlMapper();
        assertThrows(JsonMappingException.class, () -> xml.readValue(
                written.replace("<vmf-journal>", "<wrong-root>").replace("</vmf-journal>", "</wrong-root>"),
                ChangeJournal.class));
        assertThrows(JsonMappingException.class, () -> xml.readValue(
                written.replace("<transaction>", "<wrongItem>").replace("</transaction>", "</wrongItem>"),
                ChangeJournal.class));
        assertThrows(JsonMappingException.class, () -> xml.readValue(
                written.replace("<version>1</version>", "<version>1</version><version>1</version>"),
                ChangeJournal.class));
        assertThrows(JsonMappingException.class, () -> xml.readValue(
                written.replace("<version>1</version>", "<version bad=\"1\">1</version>"),
                ChangeJournal.class));
    }

    @Test
    void journalBindingForModelSupportsSimpleTypeNamesAliasesAndRejectsMissingId() {
        ModelJournalBinding simpleBinding = JournalBinding.forModel("plant.simple", 1, Plant.class)
                .withSimpleTypeNames()
                .withTypeAlias("sensor/v1", Sensor.class);

        Plant plant = Plant.newBuilder().withId("p-1").build();
        Vessel vessel = Vessel.newBuilder().withId("v-1").build();
        Sensor sensor = Sensor.newBuilder().withUid(SENSOR_1).build();
        Note noteWithoutId = Note.newBuilder().withText("no-id").build();

        assertEquals("plant", simpleBinding.type(plant));
        assertEquals("Vessel", simpleBinding.type(vessel));
        assertEquals("sensor/v1", simpleBinding.type(sensor));
        assertEquals("v-1", simpleBinding.id(vessel));
        assertEquals(SENSOR_1.toString(), simpleBinding.id(sensor));

        Vessel createdVessel = (Vessel) simpleBinding.create("Vessel", "v-9");
        assertEquals("v-9", createdVessel.getId());
        Sensor createdSensor = (Sensor) simpleBinding.create("sensor/v1", SENSOR_2.toString());
        assertEquals(SENSOR_2, createdSensor.getUid());

        IllegalArgumentException missingId = assertThrows(IllegalArgumentException.class,
                () -> simpleBinding.id(noteWithoutId));
        assertTrue(missingId.getMessage().contains("@Id"), missingId.getMessage());
    }
}
