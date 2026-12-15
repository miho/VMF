import eu.mihosoft.vmf.jackson.VMFJacksonModule;

/** The candidate side of the exchange exercises the preview factory. */
public final class CandidateExchange {
    public static void main(String[] args) throws Exception {
        SnapshotExchange.run(args, VMFJacksonModule::newInstance);
    }
}
