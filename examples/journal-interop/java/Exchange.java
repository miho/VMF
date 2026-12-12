import com.fasterxml.jackson.databind.ObjectMapper;
import eu.mihosoft.vmf.jackson.VMFJacksonModule;
import eu.mihosoft.vmf.runtime.core.journal.ChangeJournal;
import eu.mihosoft.vmf.runtime.core.journal.JournalBinding;
import eu.mihosoft.vmf.runtime.core.journal.JournalRecorder;
import eu.mihosoft.vmf.runtime.core.journal.JournalReplayer;
import probe.plant.Gauge;
import probe.plant.Panel;

/** Record to stdout or replay a journal from stdin in an independent JVM. */
public final class Exchange {
    private static final ObjectMapper JSON = new ObjectMapper().registerModule(
            VMFJacksonModule.newInstance(VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL).withReferences(true));

    private static Panel checkpoint() {
        var panel = Panel.newBuilder().withId("panel").build();
        panel.getGauges().add(Gauge.newBuilder().withId("gauge-0").withLevelMm(0.75).build());
        return panel;
    }

    public static void main(String[] args) throws Exception {
        var defaults = JournalBinding.forModel("Panel", 1, Panel.class);
        var binding = args[1].equals("wire") ? defaults.withWirePropertyNames() : defaults;
        var base = checkpoint();
        if (args[0].equals("record")) {
            var journal = JournalRecorder.recordFrame(base, binding, "base", 0L, panel -> {
                panel.getGauges().add(Gauge.newBuilder().withId("gauge-1")
                        .withLevelMm(Double.parseDouble(args[3])).build());
                panel.getGauges().get(0).setLevelMm(Double.parseDouble(args[2]));
            });
            System.out.println(JSON.writeValueAsString(journal));
            return;
        }
        var input = JSON.readValue(System.in, ChangeJournal.class);
        boolean conflict = args[0].equals("conflict");
        if (conflict) base.getGauges().get(0).setLevelMm(1.5);
        String before = JSON.writeValueAsString(base);
        try {
            var result = JournalReplayer.replay(base, binding, "base", input);
            if (conflict || base == result) throw new IllegalStateException("Expected independent replay");
            System.out.println(JSON.writeValueAsString(result));
        } catch (IllegalArgumentException ex) {
            if (!conflict || !ex.getMessage().contains("Old value differs")) throw ex;
            System.err.println(ex.getMessage());
            System.out.println(before);
        } finally {
            if (!before.equals(JSON.writeValueAsString(base))) {
                throw new IllegalStateException("Replay modified the original checkpoint");
            }
        }
    }
}
