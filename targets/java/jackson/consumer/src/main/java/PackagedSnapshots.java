import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import eu.mihosoft.vmf.conformance.values.ArchiveRoot;
import eu.mihosoft.vmf.conformance.values.DefaultEntry;
import eu.mihosoft.vmf.conformance.values.DefaultSettings;
import eu.mihosoft.vmf.jackson.VMFJacksonModule;
import eu.mihosoft.vmf.jackson.VMFJsonSchemaGenerator;
import eu.mihosoft.vmf.runtime.core.VObject;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.function.Supplier;

import static eu.mihosoft.vmf.jackson.VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL;
import static eu.mihosoft.vmf.jackson.VMFJacksonModule.RUNTIME_TYPE.RELEASE;

/** Runs with just the packaged dependencies. The optional XML entry point uses a separate classpath. */
public final class PackagedSnapshots {
    public static void main(String[] args) throws Exception {
        verify(args, null);
    }

    static void verify(String[] args, Supplier<ObjectMapper> xml) throws Exception {
        verifyJar(VMFJacksonModule.class, "vmf-jackson-" + args[0] + ".jar");
        verifyJar(VObject.class, "vmf-runtime-" + args[0] + ".jar");
        check(new ObjectMapper().version().toString().equals(args[1]), "Unexpected Jackson version");
        var loader = PackagedSnapshots.class.getClassLoader();
        check(loader.getResource("eu/mihosoft/vmf/VMF.class") == null,
                "The VMF generator leaked onto the Jackson runtime classpath");
        check((loader.getResource("com/fasterxml/jackson/dataformat/xml/XmlMapper.class") != null) == (xml != null),
                "Unexpected XML classpath");
        var fixtures = Path.of(args[2]);
        var json = new ObjectMapper().registerModule(VMFJacksonModule.newInstance().withReferences(true));
        var archive = json.readValue(fixtures.resolve("archive-references.json").toFile(), ArchiveRoot.class);
        verifyArchive(archive);
        independentStreams(json, archive);
        snapshots(ObjectMapper::new, archive);
        snapshots(YAMLMapper::new, archive);
        if (xml != null) {
            snapshots(xml, archive);
            var settings = xml.get().registerModule(VMFJacksonModule.newInstance())
                    .readValue(fixtures.resolve("xml-additive-fields.xml").toFile(), DefaultSettings.class);
            check("known".equals(settings.getName()) && settings.getLimit() == 7
                    && "nested".equals(settings.getEntries().get(0).getLabel()), "Existing XML document");
        }
        String schema = VMFJsonSchemaGenerator.newInstance().generateSchemaAsString(DefaultSettings.class);
        for (var selector : VMFJacksonModule.RUNTIME_TYPE.values()) {
            check(schema.equals(VMFJsonSchemaGenerator.newInstance(selector)
                    .generateSchemaAsString(DefaultSettings.class)), "Schema factory defaults differ for " + selector);
        }
        System.out.printf("Verified packaged VMF %s and Jackson %s with JSON and YAML%s.%n",
                args[0], args[1], xml == null ? " (XML absent)" : " and XML");
    }

    private static void verifyJar(Class<?> type, String expected) throws Exception {
        var location = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
        check(location.getFileName().toString().equals(expected), "Expected " + expected + ", loaded " + location);
    }

    private static void snapshots(Supplier<ObjectMapper> factory, ArchiveRoot archive) throws IOException {
        snapshots(factory, archive, VMFJacksonModule::newInstance);
        snapshots(factory, archive, () -> VMFJacksonModule.newInstance(RELEASE));
    }

    private static void snapshots(Supplier<ObjectMapper> factory, ArchiveRoot archive,
                                  Supplier<VMFJacksonModule> modules) throws IOException {
        var current = factory.get().registerModule(modules.get());
        var legacy = factory.get().registerModule(VMFJacksonModule.newInstance(EXPERIMENTAL));
        var settings = DefaultSettings.newBuilder().withName("Pressure & flow")
                .withEntries(DefaultEntry.newBuilder().withLabel("inlet").build()).build();
        String plain = legacy.writeValueAsString(settings);
        check(plain.equals(current.writeValueAsString(settings)) && plain.contains("display_name")
                && !plain.contains("vmf-id"), "Plain snapshot wire names and defaults");
        var loaded = current.readValue(plain, DefaultSettings.class);
        check("Pressure & flow".equals(loaded.getName()) && "inlet".equals(loaded.getEntries().get(0).getLabel()),
                "Plain snapshot contents");
        try {
            current.writeValueAsString(archive);
            throw new AssertionError("Default writer accepted a mutable reference");
        } catch (JsonMappingException expected) {
            // Mutable links require explicit reference support.
        }

        var previous = factory.get().registerModule(VMFJacksonModule.newInstance(EXPERIMENTAL).withReferences(true));
        var references = factory.get().registerModule(modules.get().withReferences(true));
        String oldDocument = previous.writeValueAsString(archive);
        String newDocument = references.writeValueAsString(archive);
        check(oldDocument.equals(newDocument), "Reference snapshot changed across factories");
        verifyArchive(references.readValue(oldDocument, ArchiveRoot.class));
        verifyArchive(previous.readValue(newDocument, ArchiveRoot.class));

        var candidate = new IdentitySnapshots(factory.get(), modules.get());
        var experimental = new IdentitySnapshots(factory.get(), VMFJacksonModule.newInstance(EXPERIMENTAL));
        candidate.verify("experimental", experimental.board("experimental"), experimental.catalog("experimental"));
        experimental.verify("candidate", candidate.board("candidate"), candidate.catalog("candidate"));
    }

    private static void verifyArchive(ArchiveRoot archive) {
        var head = archive.getHead();
        var left = head.getChildren().get(0);
        var right = head.getInset();
        var trail = head.getTrail();
        check(left.getParent() == head && right.getInsetOf() == head
                && archive.getReview().get(0) == left && archive.getReview().get(2) == right
                && trail.get(0) == right && trail.get(1) == null && trail.get(2) == left
                && trail.get(3) == right && trail.get(4) == head, "Restored opposites and shared references");
    }

    private static void independentStreams(ObjectMapper mapper, ArchiveRoot archive) throws IOException {
        var output = new StringWriter();
        var writer = mapper.writerFor(ArchiveRoot.class);
        try (var generator = new JsonFactory().createGenerator(output)) {
            generator.writeStartArray();
            writer.writeValue(generator, archive);
            writer.writeValue(generator, archive);
            check(!generator.isClosed() && generator.getCodec() == null, "Caller-owned generator");
            generator.writeEndArray();
        }
        var reader = mapper.readerFor(ArchiveRoot.class);
        try (var parser = new JsonFactory().createParser(output.toString())) {
            check(parser.nextToken() == JsonToken.START_ARRAY, "Expected two snapshots");
            check(parser.nextToken() == JsonToken.START_OBJECT, "Expected first snapshot");
            ArchiveRoot first = reader.readValue(parser);
            check(parser.nextToken() == JsonToken.START_OBJECT, "Expected second snapshot");
            ArchiveRoot second = reader.readValue(parser);
            verifyArchive(first);
            verifyArchive(second);
            check(first.getHead() != second.getHead(), "Leaked reference state across snapshots");
            check(parser.nextToken() == JsonToken.END_ARRAY && !parser.isClosed() && parser.getCodec() == null,
                    "Caller-owned parser");
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
