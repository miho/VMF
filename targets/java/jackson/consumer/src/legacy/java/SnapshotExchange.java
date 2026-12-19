import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import eu.mihosoft.vmf.conformance.values.ArchiveRoot;
import eu.mihosoft.vmf.conformance.values.DefaultEntry;
import eu.mihosoft.vmf.conformance.values.DefaultSettings;
import eu.mihosoft.vmf.jackson.VMFJacksonModule;
import eu.mihosoft.vmf.runtime.core.VObject;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Supplier;

/** Compiled twice, once against the unmodified 0.5.0 API and once against the candidate. */
public final class SnapshotExchange {
    public static void main(String[] args) throws Exception {
        run(args, () -> VMFJacksonModule.newInstance(VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL));
    }

    static void run(String[] args, Supplier<VMFJacksonModule> modules) throws Exception {
        String version = args[0], operation = args[1], producer = args[2];
        var documents = Path.of(args[3]);
        verifyJar(VMFJacksonModule.class, "vmf-jackson-" + version + ".jar");
        verifyJar(VObject.class, "vmf-runtime-" + version + ".jar");
        Map<String, Supplier<ObjectMapper>> formats = Map.of(
                "json", ObjectMapper::new, "yaml", YAMLMapper::new, "xml", XmlMapper::new);

        if (operation.equals("read") || operation.equals("exchange")) {
            var input = documents.resolve(producer);
            for (var format : formats.entrySet()) {
                var plain = format.getValue().get().registerModule(modules.get());
                var references = format.getValue().get().registerModule(modules.get().withReferences(true));
                var settings = plain.readValue(input.resolve("settings." + format.getKey()).toFile(), DefaultSettings.class);
                var archive = references.readValue(input.resolve("archive." + format.getKey()).toFile(), ArchiveRoot.class);
                verify(settings, archive, producer);
                var identities = new IdentitySnapshots(format.getValue().get(), modules.get());
                identities.verify(producer, Files.readString(input.resolve("board." + format.getKey())),
                        Files.readString(input.resolve("catalog." + format.getKey())));
            }
            System.out.printf("VMF %s verified defaults, references, UUIDs, subtypes, aliases and invalid inputs "
                    + "in JSON, YAML and XML from %s.%n", version, producer);
        }

        if (operation.equals("write") || operation.equals("exchange")) {
            var output = Files.createDirectories(documents.resolve(version));
            var settings = DefaultSettings.newBuilder().withName("Settings " + version)
                    .withEntries(DefaultEntry.newBuilder().withLabel("inlet & outlet").build()).build();
            var archive = new ObjectMapper().registerModule(modules.get().withReferences(true))
                    .readValue(new File(args[4]), ArchiveRoot.class);
            // Version markers make an accidental same-version read fail in both documents.
            archive.getHead().setName("Archive " + version);
            for (var format : formats.entrySet()) {
                var plain = format.getValue().get().registerModule(modules.get());
                var references = format.getValue().get().registerModule(modules.get().withReferences(true));
                plain.writeValue(output.resolve("settings." + format.getKey()).toFile(), settings);
                references.writeValue(output.resolve("archive." + format.getKey()).toFile(), archive);
                var identities = new IdentitySnapshots(format.getValue().get(), modules.get());
                Files.writeString(output.resolve("board." + format.getKey()), identities.board(version));
                Files.writeString(output.resolve("catalog." + format.getKey()), identities.catalog(version));
            }
        }
    }

    private static void verify(DefaultSettings settings, ArchiveRoot archive, String producer) {
        if (!("Settings " + producer).equals(settings.getName()) || settings.getLimit() != 7
                || !"inlet & outlet".equals(settings.getEntries().get(0).getLabel()))
            throw new AssertionError("Lost a renamed field, inherited default or contained value");
        var head = archive.getHead();
        var left = head.getChildren().get(0);
        var right = head.getInset();
        var trail = head.getTrail();
        if (!("Archive " + producer).equals(head.getName()) || left.getParent() != head || right.getInsetOf() != head
                || archive.getReview().get(0) != left || archive.getReview().get(2) != right
                || trail.get(0) != right || trail.get(1) != null || trail.get(2) != left
                || trail.get(3) != right || trail.get(4) != head)
            throw new AssertionError("Lost graph identity, containment opposites or reference slots");
    }

    private static void verifyJar(Class<?> type, String expected) throws Exception {
        var location = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
        if (!location.getFileName().toString().equals(expected))
            throw new AssertionError("Expected " + expected + ", loaded " + location);
    }
}
