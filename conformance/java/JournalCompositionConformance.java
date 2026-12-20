package eu.mihosoft.vmf.conformance;

import eu.mihosoft.vmf.conformance.values.LoggingMeter;
import eu.mihosoft.vmf.conformance.values.Meter;
import eu.mihosoft.vmf.conformance.values.Rack;
import eu.mihosoft.vmf.jackson.VMFDocumentFormat;
import eu.mihosoft.vmf.jackson.VMFJournalCodec;
import eu.mihosoft.vmf.runtime.core.journal.ChangeJournal;
import eu.mihosoft.vmf.runtime.core.journal.ChangeJournal.Frame;
import eu.mihosoft.vmf.runtime.core.journal.ChangeJournal.Kind;
import eu.mihosoft.vmf.runtime.core.journal.JournalHistory;
import eu.mihosoft.vmf.runtime.core.journal.JournalBinding;
import eu.mihosoft.vmf.runtime.core.journal.JournalRecorder;
import eu.mihosoft.vmf.runtime.core.journal.JournalReplayer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@SuppressWarnings("deprecation")
final class JournalCompositionConformance {
    private static final Set<String> SAME = Set.of("b");

    public static void main(String[] args) throws IOException {
        boolean write = args[0].equals("write");
        Path directory = Path.of(args[1]);
        if (write) Files.createDirectories(directory);
        var model = JournalBinding.forModel("Rack", 1, Rack.class);
        for (boolean wire : new boolean[]{false, true}) {
            var binding = wire ? model.withWirePropertyNames() : model;
            for (int base : new int[]{0, 1}) {
                var journal = write ? compose(binding, base) : null;
                for (var format : VMFDocumentFormat.values()) {
                    String name = (write ? "java" : "csharp") + (wire ? "-wire-" : "-model-") + base;
                    Path file = directory.resolve(name + "." + format.name().toLowerCase(Locale.ROOT));
                    if (write) Files.writeString(file, VMFJournalCodec.write(journal, format));
                    verify(VMFJournalCodec.read(Files.readString(file), format), binding, wire, base);
                    // Fixed outputs from the published clients catch coordinated writer/reader drift.
                    if (write && base == 0 && args.length > 2) {
                        String fixture = (wire ? "java-wire-0." : "csharp-model-0.") + format.name().toLowerCase(Locale.ROOT);
                        verify(VMFJournalCodec.read(Files.readString(Path.of(args[2], fixture)), format), binding, wire, 0);
                    }
                }
            }
        }
        if (write) {
            checkInvalidSegments(model);
            checkMixedCreations(model.withWirePropertyNames());
        }
        System.out.println("Verified every composed journal prefix from " + (write ? "Java" : "C#") + ".");
    }

    private static Rack rack(int base) {
        var root = Rack.newBuilder().withCode("station").build();
        if (base == 1) root.getMeters().add(meter(2.5));
        return root;
    }

    private static Meter meter(double level) {
        return Meter.newBuilder().withSerial("b").withLevelMm(level).build();
    }

    private static ChangeJournal compose(JournalBinding binding, int base) throws IOException {
        var initial = rack(base);
        var working = rack(base);
        ChangeJournal a;
        try (var recorder = JournalRecorder.start(working, binding, "c" + base, base)) {
            if (base == 0) {
                working.getMeters().add(meter(2.5));
                recorder.publishFrame();
            }
            working.getMeters().get(0).setLevelMm(3.75);
            recorder.publishFrame();
            working.getMeters().clear();
            a = recorder.finish();
        }
        var boundary = JournalReplayer.replay(initial, binding, a.checkpoint(), a);
        var b = JournalRecorder.recordFrame(rack(0), binding, "c3", 3, r -> r.getMeters().add(meter(5.75)));
        String beforeA = VMFJournalCodec.write(a);
        String beforeB = VMFJournalCodec.write(b);
        var raw = new ArrayList<>(a.transactions());
        raw.addAll(b.transactions());
        reject("Reused creation ID", () -> JournalReplayer.replay(initial, binding, a.checkpoint(),
                journal(base, raw)));
        var history = new JournalHistory<Rack>(binding);
        history.addSegment("c3", boundary, b);
        history.addSegment(a.checkpoint(), initial, a);
        reject("Ambiguous", () -> history.compose(Set.of()));
        var composed = history.compose(SAME);
        check(VMFJournalCodec.write(a).equals(beforeA) && VMFJournalCodec.write(b).equals(beforeB),
                "input journals changed");
        check(initial.getMeters().size() == base && (base == 0 || initial.getMeters().get(0).getLevelMm() == 2.5)
                && boundary.getMeters().isEmpty() && history.seek(3).getMeters().isEmpty()
                && history.seek(4).getMeters().get(0).getLevelMm() == 5.75, "checkpoints changed");
        return composed;
    }

    private static void verify(ChangeJournal journal, JournalBinding binding, boolean wire, int base) {
        check(journal.baseSequence() == base && journal.checkpoint().equals("c" + base)
                && journal.transactions().size() == 4 - base, "original base and frame count");
        var creations = journal.transactions().stream().flatMap(f -> f.operations().stream())
                .flatMap(op -> op.created().stream()).toArray(ChangeJournal.Creation[]::new);
        String level = wire ? "reading" : "levelMm";
        check(creations.length == 1 - base && (base == 1 || creations[0].id().equals("b")
                && creations[0].type().equals("meter-v1") && creations[0].properties().containsKey(level)),
                "one definition, or none for an existing object");
        var last = journal.transactions().get(3 - base).operations();
        check(last.size() == 2 && last.stream().anyMatch(op -> op.kind() == Kind.LIST_ADD
                && op.property().equals(wire ? "channels" : "meters") && op.after().get(0).text().equals("b")),
                "reattach by ID");
        check(last.stream().anyMatch(op -> op.kind() == Kind.SET && op.target().equals("b")
                && op.property().equals(level) && op.before().get(0).text().equals(Double.toHexString(3.75))
                && op.after().get(0).text().equals(Double.toHexString(5.75))), "retained value precondition");
        var history = new JournalHistory<Rack>(binding);
        history.addSegment("c" + base, rack(base), journal);
        Double[] levels = {null, 2.5, 3.75, null, 5.75};
        for (int i = base; i <= 4; i++) {
            var meters = history.seek(i).getMeters();
            check(levels[i] == null ? meters.isEmpty() : meters.size() == 1
                    && meters.get(0).getSerial().equals("b") && meters.get(0).getLevelMm() == levels[i],
                    "wrong replay at sequence " + i);
        }
    }

    private static ChangeJournal journal(int base, List<Frame> frames) {
        return new ChangeJournal("Rack", 1, "station", "c" + base, base, frames);
    }

    private static void checkInvalidSegments(JournalBinding binding) {
        var add = JournalRecorder.recordFrame(rack(0), binding, "c0", 0, r -> r.getMeters().add(meter(2.5)));
        var remove = JournalRecorder.recordFrame(rack(1), binding, "c1", 1, r -> r.getMeters().clear());
        var valid = journal(0, List.of(add.transactions().get(0), remove.transactions().get(0)));
        var adjacent = new JournalHistory<Rack>(binding);
        adjacent.addSegment("c0", rack(0), add);
        adjacent.addSegment("c1", rack(1), remove);
        check(adjacent.compose(Set.of()).transactions().size() == 2, "ordinary adjacent segments");
        adjacent.addSegment("c2", rack(0), journal(2, List.of(new Frame(3, add.transactions().get(0).operations()))));
        adjacent.addSegment("c3", rack(1), journal(3, List.of()));
        var last = adjacent.compose(SAME).transactions().get(2).operations();
        check(last.size() == 1 && last.get(0).created().isEmpty(), "unchanged reattachment across rotations");

        for (int base : new int[]{1, 3}) {
            var history = new JournalHistory<Rack>(binding);
            history.addSegment("c0", rack(0), valid);
            history.addSegment("c" + base, rack(0), journal(base, List.of()));
            reject("Non-adjacent", () -> history.compose(SAME));
        }
        var mismatch = new JournalHistory<Rack>(binding);
        mismatch.addSegment("c0", rack(0), add);
        var wrong = rack(1);
        wrong.getMeters().get(0).setLevelMm(99);
        mismatch.addSegment("c1", wrong, journal(1, List.of()));
        reject("Replay differs", () -> mismatch.compose(SAME));

        var incompatible = new JournalHistory<Rack>(binding);
        incompatible.addSegment("c0", rack(0), valid);
        incompatible.addSegment("c2", rack(0), JournalRecorder.recordFrame(rack(0), binding, "c2", 2,
                r -> r.getMeters().add(LoggingMeter.newBuilder().withSerial("b").build())));
        reject("Incompatible", () -> incompatible.compose(SAME));

        var duplicate = new JournalHistory<Rack>(binding);
        duplicate.addSegment("c0", rack(0), valid);
        var introduce = add.transactions().get(0).operations();
        duplicate.addSegment("c2", rack(0), journal(2, List.of(new Frame(3, introduce),
                new Frame(4, remove.transactions().get(0).operations()), new Frame(5, introduce))));
        reject("Reused creation ID", () -> duplicate.compose(SAME));
    }

    private static void checkMixedCreations(JournalBinding binding) {
        var old = LoggingMeter.newBuilder().withSerial("b").withNotes("old").withFlags(1, 2).build();
        old.getCounts().put("one", 1L);
        old.getCounts().put("two", 2L);
        old.getLabels().put(1, "old");
        var initial = rack(0);
        initial.getMeters().add(old);
        var history = new JournalHistory<Rack>(binding);
        history.addSegment("c8", initial, JournalRecorder.recordFrame(initial.clone(), binding, "c8", 8,
                r -> r.getMeters().clear()));
        var next = JournalRecorder.recordFrame(rack(0), binding, "c9", 9, r -> {
            var peer = Meter.newBuilder().withSerial("x").build();
            var restored = LoggingMeter.newBuilder().withSerial("b").withPeer(peer)
                    .withLevelMm(4).withNotes("new", "new").withFlags(2, 3).build();
            restored.getCounts().put("two", null);
            restored.getCounts().put("one", 1L);
            restored.getLabels().put(2, "new");
            r.getMeters().add(restored);
            r.getMeters().add(peer);
            restored.setLevelMm(6);
        });
        history.addSegment("c9", rack(0), next);
        var result = JournalReplayer.replay(initial, binding, "c8", history.compose(SAME));
        var b = (LoggingMeter) result.getMeters().get(0);
        check(b.getPeer() == result.getMeters().get(1) && b.getLevelMm() == 6
                && b.getNotes().equals(List.of("new", "new")) && b.getFlags().equals(Set.of(2, 3))
                && List.copyOf(b.getCounts().keySet()).equals(List.of("two", "one")) && b.getCounts().get("two") == null
                && b.getLabels().equals(java.util.Map.of(2, "new")), "mixed creation and later edit");
    }

    private static void reject(String text, Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected rejection: " + text);
        } catch (IllegalArgumentException ex) {
            check(ex.getMessage().contains(text), ex.getMessage());
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
