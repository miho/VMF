import eu.mihosoft.vmf.jackson.VMFJacksonModule;

/** The candidate side of the exchange uses the explicit snapshot selector. */
public final class CandidateExchange {
    public static void main(String[] args) throws Exception {
        SnapshotExchange.run(args, () -> VMFJacksonModule.newInstance(VMFJacksonModule.RUNTIME_TYPE.RELEASE));
    }
}
