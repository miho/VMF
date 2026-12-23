package eu.mihosoft.vmf.aot;

import com.fasterxml.jackson.databind.ObjectMapper;
import eu.mihosoft.vmf.jackson.VMFJacksonModule;
import eu.mihosoft.vmf.jackson.VMFJournalCodec;
import eu.mihosoft.vmf.jackson.VMFJsonSchemaGenerator;
import eu.mihosoft.vmf.portable.PortableRunner;
import eu.mihosoft.vmf.portable.documents.Catalog;
import eu.mihosoft.vmf.portable.documents.Section;
import eu.mihosoft.vmf.portable.documents.Tool;
import eu.mihosoft.vmf.portable.stableid.Board;
import eu.mihosoft.vmf.portable.stableid.Identified;
import eu.mihosoft.vmf.portable.stableid.Slot;
import eu.mihosoft.vmf.protobuf.VMFProtobuf;
import eu.mihosoft.vmf.protobuf.VMFJournalProtobuf;
import eu.mihosoft.vmf.runtime.core.ModelRegistry;
import eu.mihosoft.vmf.runtime.core.journal.JournalBinding;
import eu.mihosoft.vmf.runtime.core.journal.JournalRecorder;
import eu.mihosoft.vmf.runtime.core.journal.JournalReplayer;
import eu.mihosoft.vmf.sync.JournalClientState;
import eu.mihosoft.vmf.sync.JournalSession;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/** Use the same native executable for the portable suite and for native-to-native interchange. */
public final class AotChecks {
    public static void main(String[] args) throws IOException {
        if (!"runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode"))) {
            throw new IllegalStateException("Run the GraalVM native executable.");
        }
        Path directory = Path.of(args[0]);
        if (args.length == 2) {
            readDocuments(directory, args[1]);
            System.out.println("GraalVM read .NET JSON, Protobuf and journal.");
            return;
        }

        Files.createDirectories(directory);
        if (Identified.type().reflect().propertyByName("code").isEmpty()) {
            throw new AssertionError("Missing interface-only metadata");
        }
        Tool tool = Tool.newBuilder().withName("gauge").withSize(17).build();
        Catalog catalog = Catalog.newBuilder().withTitle("Workshop").withOptional(0).withSerial(9007199254740993L)
                .withMain(Section.newBuilder().withItems(tool).build()).withFavorite(tool)
                .withHighlights(tool, tool).build();
        Section main = catalog.getMain();
        try {
            main.vmf().atomicEdit(() -> {
                tool.setSize(42);
                main.getItems().clear();
                throw new IllegalStateException("cancel");
            });
            throw new AssertionError("Atomic body did not throw");
        } catch (IllegalStateException expected) {
            if (!"cancel".equals(expected.getMessage()) || tool.getSize() != 17
                    || main.getItems().size() != 1 || main.getItems().get(0) != tool) throw expected;
        }
        main.vmf().atomicEdit(() -> { main.getItems().remove(0); main.getItems().add(tool); tool.setSize(18); });
        if (tool.getSize() != 18 || main.getItems().get(0) != tool) throw new AssertionError("Atomic commit");
        tool.setSize(17);
        Files.writeString(directory.resolve("java.json"), mapper().writeValueAsString(catalog));
        String schema = VMFJsonSchemaGenerator.newInstance(VMFJacksonModule.RUNTIME_TYPE.RELEASE)
                .withModelWireTypeAliases(Catalog.class).withReferences(true).generateSchemaAsString(Catalog.class);
        var document = new ObjectMapper().readTree(schema);
        var fields = document.path("properties");
        if (!"http://json-schema.org/draft-07/schema#".equals(document.path("$schema").asText())
                || !fields.has("@vmf-id") || !fields.has("entry_count") || fields.has("count")
                || !fields.at("/favorite/propertyOrder").isInt()) {
            throw new AssertionError("Native schema lost the reference ID, wire name or editor order");
        }
        Files.writeString(directory.resolve("java.schema.json"), schema);
        Files.write(directory.resolve("java.pb"), protobuf().write(catalog));
        var journal = JournalRecorder.recordFrame(checkpoint(), binding(), "cp", 0, board -> {
            board.setTitle("Updated");
            board.getActiveSlot().setLabel("B");
        });
        Files.writeString(directory.resolve("java-journal.json"), VMFJournalCodec.write(journal));
        Files.write(directory.resolve("java-journal.pb"), VMFJournalProtobuf.write(journal));
        readDocuments(directory, "java");
        System.out.println("GraalVM verified generated snapshots and replay.");

        // The runner returns its normal exit status, including unexpected passes and failures.
        PortableRunner.main(Arrays.copyOfRange(args, 1, args.length));
    }

    private static void readDocuments(Path directory, String writer) throws IOException {
        checkCatalog(mapper().readValue(Files.readString(directory.resolve(writer + ".json")), Catalog.class));
        checkCatalog(protobuf().read(Catalog.class, Files.readAllBytes(directory.resolve(writer + ".pb"))));
        Board initial = checkpoint();
        String document = Files.readString(directory.resolve(writer + "-journal.json"));
        var binary = VMFJournalProtobuf.read(Files.readAllBytes(directory.resolve(writer + "-journal.pb")));
        if (!VMFJournalCodec.write(binary).equals(VMFJournalCodec.write(VMFJournalCodec.read(document)))) {
            throw new AssertionError("JSON and Protobuf journals differ for " + writer);
        }
        Board replayed = JournalReplayer.replay(initial, binding(), "cp", 0L, binary);
        if (!"Initial".equals(initial.getTitle()) || !"A".equals(initial.getActiveSlot().getLabel())
                || !"Updated".equals(replayed.getTitle()) || !"B".equals(replayed.getActiveSlot().getLabel())
                || replayed.getSlots().size() != 1 || replayed.getSlots().get(0) != replayed.getActiveSlot()
                || replayed.getActiveSlot().getBoard() != replayed) {
            throw new AssertionError("Incorrect replay from " + writer);
        }

        var editor = new JournalSession<>(binding(), "cp", initial, 0, VMFJournalCodec::read, VMFJournalCodec::write);
        var disk = new java.util.concurrent.atomic.AtomicReference<JournalClientState<Board>>();
        var archive = new java.util.concurrent.atomic.AtomicReference<JournalClientState<Board>>();
        JournalSession.ClientStore<Board> save = (next, unresolved) -> {
            disk.set(next);
            if (unresolved != null) archive.set(unresolved);
        };
        var peer = JournalSession.openClient(binding(), "cp", "b", new JournalClientState<>(editor.checkpoint(), null),
                VMFJournalCodec::read, VMFJournalCodec::write, save);
        editor.receive(document);
        if (!peer.recover(editor.checkpoint())) throw new AssertionError("Missed native checkpoint");
        peer.prepare(board -> board.getActiveSlot().setLabel("C"));
        peer = JournalSession.resumeClient(binding(), "cp", "b", disk.get(), VMFJournalCodec::read, VMFJournalCodec::write, save);
        peer.confirm(editor.receive(peer.pending().orElseThrow()));
        if (disk.get().pending() != null || disk.get().checkpoint().sequence() != 2 || peer.recover(editor.checkpoint())
                || !"C".equals(peer.snapshot().getActiveSlot().getLabel())) {
            throw new AssertionError("Incorrect native journal session from " + writer);
        }
        String pending = peer.prepare(board -> board.getActiveSlot().setLabel("D"));
        editor.receive(pending, board -> board.getActiveSlot().setLabel("E"));
        peer.resolvePending(editor.checkpoint());
        if (!pending.equals(archive.get().pending()) || archive.get().checkpoint().sequence() != 2
                || !"C".equals(archive.get().checkpoint().state().getActiveSlot().getLabel())
                || disk.get().pending() != null || !"E".equals(peer.snapshot().getActiveSlot().getLabel())) {
            throw new AssertionError("Incorrect native client archive from " + writer);
        }
        System.out.println("GraalVM resumed a " + writer + " journal and archived an unresolved proposal.");
    }

    private static void checkCatalog(Catalog value) {
        var items = value.getMain().getItems();
        var tool = (Tool) value.getFavorite();
        if (items.size() != 1 || items.get(0) != tool || tool.getSize() != 17 || !"gauge".equals(tool.getName())
                || value.getHighlights().size() != 2 || value.getHighlights().get(0) != tool
                || value.getHighlights().get(1) != tool || value.getSerial() != 9007199254740993L
                || !Integer.valueOf(0).equals(value.getOptional()) || !"Workshop".equals(value.getTitle())) {
            throw new AssertionError("Incorrect snapshot values or reference identity");
        }
    }

    private static ObjectMapper mapper() {
        return new ObjectMapper().registerModule(VMFJacksonModule.newInstance(VMFJacksonModule.RUNTIME_TYPE.RELEASE)
                .withModelRegistry(registry()).withModelWireTypeAliases(Catalog.class).withReferences(true));
    }

    private static VMFProtobuf protobuf() {
        return new VMFProtobuf(registry());
    }

    private static ModelRegistry registry() {
        return new ModelRegistry(List.of(Catalog.type().reflect().allTypes()));
    }

    private static Board checkpoint() {
        Board board = Board.newBuilder().withId("b").withPriority(5).withTitle("Initial").withTag("AA-17").build();
        Slot slot = Slot.newBuilder().withCode("s").withLabel("A").build();
        board.getSlots().add(slot);
        board.setActiveSlot(slot);
        return board;
    }

    private static JournalBinding binding() {
        return JournalBinding.forModel("aot.board", 1, Board.class);
    }
}
