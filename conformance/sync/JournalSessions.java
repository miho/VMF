import eu.mihosoft.vmf.jackson.VMFJournalCodec;
import eu.mihosoft.vmf.runtime.core.journal.JournalBinding;
import eu.mihosoft.vmf.sync.JournalCheckpoint;
import eu.mihosoft.vmf.sync.JournalConflictException;
import eu.mihosoft.vmf.sync.JournalSession;
import probe.workflow.Activity;
import probe.workflow.Workflow;

import java.io.IOException;

/** Exercise the Java library without an RPC channel or storage dependency. */
final class JournalSessions {
    private static final JournalBinding BINDING = JournalBinding.forModel("Workflow", 1, Workflow.class);

    static void verify() throws Exception {
        var base = Workflow.newBuilder().withId("workflow").build();
        var sender = new JournalSession<>(BINDING, "plan", base, 40, VMFJournalCodec::read, VMFJournalCodec::write);
        var initial = sender.checkpoint();
        var receiver = open(initial);
        var offline = open(initial);
        base.setId("external");
        expect(IllegalArgumentException.class, () -> sender.prepare(w -> { }));
        expect(IllegalStateException.class, sender::reject);

        Activity[] retained = new Activity[2];
        String request = sender.prepare(w -> {
            var a = Activity.newBuilder().withCode("A").withTitle("Pack").build();
            var b = Activity.newBuilder().withCode("B").withTitle("Ship").build();
            a.setNext(b);
            b.setNext(a);
            w.getSteps().add(a);
            w.getSteps().add(b);
            retained[0] = a;
        });
        retained[0].setTitle("external");
        expect(IllegalStateException.class, () -> sender.recover(initial));
        expect(IllegalStateException.class, () -> sender.receive(request));
        expect(JournalConflictException.class, () -> sender.confirm(request));
        check(sender.pending().orElseThrow().equals(request) && sender.checkpoint().state().getSteps().isEmpty());

        expect(IOException.class, () -> receiver.receive(request, w -> { }, (next, reply) -> {
            throw new IOException("disk full");
        }));
        expect(IllegalStateException.class, () -> receiver.receive(request, w -> { },
                (next, reply) -> receiver.recover(next)));
        check(receiver.sequence() == 40 && receiver.snapshot().getSteps().isEmpty());
        String reply = receiver.receive(request, w -> {
            retained[1] = w.getSteps().get(1);
            retained[1].setTitle("Dispatch");
        }, (value, document) -> {
            check(receiver.sequence() == 40 && value.sequence() == 42 && !document.isEmpty());
            value.state().getSteps().clear();
        });
        retained[1].setTitle("external");
        check(!receiver.recover(receiver.checkpoint()));
        check(receiver.receive(request, w -> { throw new AssertionError("Repeated edit"); },
                (value, text) -> { throw new AssertionError("Repeated save"); }).equals(reply));
        expect(JournalConflictException.class, () -> receiver.receive(request + " "));
        sender.confirm(reply);
        var latest = receiver.checkpoint();
        check(sender.pending().isEmpty() && !sender.recover(latest));
        check(offline.recover(latest) && !offline.recover(latest));
        latest.state().getSteps().get(1).setNext(null);
        expect(JournalConflictException.class, () -> offline.recover(latest));
        expect(JournalConflictException.class, () -> offline.recover(initial));
        var state = offline.snapshot();
        check(state.getSteps().get(0).getTitle().equals("Pack"));
        check(state.getSteps().get(1).getTitle().equals("Dispatch"));
        check(state.getSteps().get(1).getNext() == state.getSteps().get(0));

        for (var bad : java.util.List.of(
                new JournalCheckpoint<>("Other", 1, "workflow", "plan", 43, state),
                new JournalCheckpoint<>("Workflow", 2, "workflow", "plan", 43, state),
                new JournalCheckpoint<>("Workflow", 1, "other", "plan", 43, state),
                new JournalCheckpoint<>("Workflow", 1, "workflow", "other", 43, state))) {
            expect(JournalConflictException.class, () -> open(bad));
            expect(JournalConflictException.class, () -> offline.recover(bad));
        }
        expect(IllegalArgumentException.class, () -> open(at(state, -1)));
        expect(IllegalArgumentException.class, () -> open(at(state, 1L << 53)));
        var limit = open(at(state, (1L << 53) - 1));
        expect(IllegalArgumentException.class, () -> limit.prepare(w -> w.getSteps().get(0).setTitle("Too late")));
        check(limit.pending().isEmpty());
        state.getSteps().get(1).setCode("A");
        expect(IllegalArgumentException.class, () -> offline.recover(at(state, 43)));
        state.getSteps().get(1).setCode("B");
        state.getSteps().get(1).setNext(Activity.newBuilder().withCode("outside").build());
        expect(IllegalArgumentException.class, () -> offline.recover(at(state, 43)));
        state.setId("another");
        expect(IllegalArgumentException.class, () -> offline.recover(at(state, 43)));
        check(offline.sequence() == 42 && !offline.recover(sender.checkpoint()));

        String next = offline.prepare(w -> w.getSteps().get(0).setTitle("Seal"));
        expect(IllegalStateException.class, () -> offline.recover(receiver.checkpoint()));
        offline.reject();
        check(offline.pending().isEmpty() && !offline.recover(receiver.checkpoint()));
        check(next.equals(offline.prepare(w -> w.getSteps().get(0).setTitle("Seal"))));
        expect(IOException.class, () -> receiver.receive(next, w -> { }, (value, document) -> {
            throw new IOException("second commit failed");
        }));
        check(receiver.receive(request).equals(reply) && receiver.sequence() == 42);
        offline.confirm(sender.receive(next));
        check(receiver.recover(offline.checkpoint()) && receiver.sequence() == 43);
        expect(JournalConflictException.class, () -> receiver.receive(request));
        System.out.println("Java verified journal checkpoint recovery, isolation, retry and persistence failures.");
    }

    private static JournalSession<Workflow> open(JournalCheckpoint<Workflow> value) {
        return JournalSession.fromCheckpoint(BINDING, "plan", "workflow", value,
                VMFJournalCodec::read, VMFJournalCodec::write);
    }

    private static JournalCheckpoint<Workflow> at(Workflow state, long sequence) {
        return new JournalCheckpoint<>("Workflow", 1, "workflow", "plan", sequence, state);
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Unexpected journal session state");
    }

    @FunctionalInterface private interface Attempt { void run() throws Exception; }

    private static void expect(Class<? extends Exception> type, Attempt attempt) throws Exception {
        try {
            attempt.run();
        } catch (Exception failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }
}
