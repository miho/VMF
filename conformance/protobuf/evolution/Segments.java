import eu.mihosoft.vmf.jackson.VMFJournalCodec;
import eu.mihosoft.vmf.protobuf.VMFJournalProtobuf;
import eu.mihosoft.vmf.runtime.core.ModelValidationException;
import eu.mihosoft.vmf.runtime.core.UndoHistory;
import eu.mihosoft.vmf.runtime.core.journal.*;
import probe.board.Board;
import probe.board.Card;
import java.nio.file.Files;
import java.nio.file.Path;

final class Segments {
    private static final JournalBinding BINDING = JournalBinding.forModel("Board", 1, Board.class);

    static void run(Path dir, String mode) throws Exception {
        var root = Board.newBuilder().withId("root").withTitle("Draft").build();
        if (mode.equals("reject")) {
            for (var path : dir.toFile().listFiles()) {
                try {
                    var doc = path.getName().endsWith(".pb") ? VMFJournalProtobuf.read(Files.readAllBytes(path.toPath()))
                            : VMFJournalCodec.read(Files.readString(path.toPath()));
                    JournalReplayer.replay(root, BINDING, "start", 0, doc);
                    throw new AssertionError(path);
                } catch (IllegalArgumentException | IllegalStateException | java.io.IOException expected) {
                    if (!root.getCards().isEmpty()) throw new AssertionError(path);
                }
            }
            return;
        }
        if (mode.equals("read")) {
            for (String extension : new String[]{"json", "pb"}) {
                var current = root;
                for (int i = 0; i < 4; i++) {
                    var path = dir.resolve(i + "." + extension);
                    var doc = extension.equals("pb") ? VMFJournalProtobuf.read(Files.readAllBytes(path))
                            : VMFJournalCodec.read(Files.readString(path));
                    current = JournalReplayer.replay(current, BINDING, "start", i, doc);
                    var a = current.getCards().stream().filter(c -> c.getId().equals("a")).findFirst().orElseThrow();
                    if (current.getCards().size() != (i == 2 ? 1 : 2)
                            || !a.getTags().contains(i == 0 ? "draft" : "ready")
                            || !a.getVotes().containsKey("") || !java.util.Objects.equals(a.getVotes().get(""), i == 0 ? null : 3)
                            || !a.getLabels().get(-1).equals(i == 0 ? "old" : "new")
                            || (i == 0 ? a.getNext().getPrevious() != a : a.getNext() != null)) throw new AssertionError(path);
                }
            }
            return;
        }
        try (var rec = JournalRecorder.open(root, BINDING, "start"); var history = UndoHistory.open(root)) {
            var a = Card.newBuilder().withId("a").build();
            var b = Card.newBuilder().withId("b").build();
            a.getVotes().put("", null);
            a.getVotes().put("tail", 7);
            a.getLabels().put(-1, "old");
            a.getTags().add("draft");
            try {
                root.vmf().atomicEdit(() -> {
                    root.getCards().add(a);
                    root.setTitle("");
                    root.vmf().content().requireValid();
                });
                throw new AssertionError("Invalid title");
            } catch (ModelValidationException ex) {
                if (ex.getReport().isValid() || !root.getCards().isEmpty() || !root.getTitle().equals("Draft")
                        || history.canUndo() || rec.publishSegment().isPresent()) throw new AssertionError(ex);
            }
            root.vmf().atomicEdit(() -> {
                root.getCards().add(a);
                root.getCards().add(b);
                a.setNext(b);
                root.vmf().content().requireValid();
            });
            rec.publishFrame().orElseThrow();
            save(rec, dir, 0);
            root.vmf().atomicEdit(() -> {
                a.getVotes().put("", 3);
                a.getLabels().put(-1, "new");
                a.getTags().add("ready");
                a.setNext(null);
            });
            a.getVotes().remove("");
            if (history.undo() != UndoHistory.Result.APPLIED) throw new AssertionError("map undo");
            save(rec, dir, 1);
            root.getCards().remove(b);
            save(rec, dir, 2);
            if (history.undo() != UndoHistory.Result.APPLIED) throw new AssertionError("undo");
            save(rec, dir, 3);
            if (rec.publishSegment().isPresent() || !rec.finish().transactions().isEmpty()) throw new AssertionError("duplicate");
        }
    }

    private static void save(JournalRecorder rec, Path dir, int index) throws Exception {
        ChangeJournal doc = rec.publishSegment().orElseThrow();
        Files.writeString(dir.resolve(index + ".json"), VMFJournalCodec.write(doc));
        Files.write(dir.resolve(index + ".pb"), VMFJournalProtobuf.write(doc));
    }
}
