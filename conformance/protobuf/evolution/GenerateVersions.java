import eu.mihosoft.vmf.GenerationOptions;
import eu.mihosoft.vmf.GenerationTarget;
import eu.mihosoft.vmf.VMF;
import eu.mihosoft.vmf.core.codegen.WireLock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Build both revisions under the same package name. Only update copies in the build directory. */
public final class GenerateVersions {
    public static void main(String[] args) throws Exception {
        Path source = Path.of(args[0]);
        Path output = Path.of(args[1]);
        Path oldLock = output.resolve("v1/vmf-wire.lock");
        Path newLock = output.resolve("v2/vmf-wire.lock");
        Files.createDirectories(oldLock.getParent());
        Files.createDirectories(newLock.getParent());
        var first = source.resolve("v1/Inventory.java").toFile();
        var second = source.resolve("v2/Inventory.java").toFile();
        VMF.updateWireLock(oldLock, WireLock.Change.UPDATE, first);
        Files.copy(oldLock, newLock);
        try {
            VMF.updateWireLock(newLock, WireLock.Change.UPDATE, second);
            throw new AssertionError("Incompatible price encoding accepted without a policy");
        } catch (IllegalArgumentException ex) {
            if (!ex.getMessage().contains("Inventory.price changed from")) throw ex;
        }
        if (!Files.readString(oldLock).equals(Files.readString(newLock)))
            throw new AssertionError("Failed update modified the lock");
        VMF.updateWireLock(newLock, WireLock.Change.RETIRE_CHANGED, second);

        Path originalPanel = Path.of(args[2]);
        Path panelLock = output.resolve("panel.lock");
        for (String version : List.of("v1", "v2")) {
            Path dir = output.resolve(version);
            Path lock = dir.resolve("vmf-wire.lock");
            Path expected = source.resolve(version + "/vmf-wire.lock");
            if (!Files.readAllLines(lock).equals(Files.readAllLines(expected)))
                throw new AssertionError("Wire allocation changed. Compare " + lock + " with " + expected);
            generate(dir, source.resolve(version + "/Inventory.java"), lock);

            // The original Panel predates Protobuf. Assign its tags once, then carry them into v2.
            Path panel = version.equals("v1") ? originalPanel : source.resolve("v2/Panel.java");
            VMF.updateWireLock(panelLock, WireLock.Change.UPDATE, panel.toFile());
            generate(dir, panel, panelLock);
            // The journal itself uses the standard V1 schema, independent of snapshot wire tags.
            for (var target : List.of(GenerationTarget.JAVA, GenerationTarget.CSHARP,
                    GenerationTarget.TYPESCRIPT, GenerationTarget.PYTHON)) {
                VMF.generate(target, dir.resolve(target.name().toLowerCase(java.util.Locale.ROOT)).toFile(),
                        source.resolve("Board.java").toFile());
            }
        }
    }

    private static void generate(Path dir, Path model, Path lock) throws Exception {
        var options = new GenerationOptions(lock);
        for (String name : List.of("java", "csharp", "typescript", "python", "protobuf")) {
            VMF.generate(GenerationTarget.valueOf(name.toUpperCase(java.util.Locale.ROOT)),
                    dir.resolve(name).toFile(), options, model.toFile());
        }
    }
}
