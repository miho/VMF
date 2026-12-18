package probe.workflow.vmfmodel;

import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.Id;

interface Workflow {
    @Id String getId();
    @Contains Activity[] getSteps();
}

interface Activity {
    @Id String getCode();
    String getTitle();
    Activity getNext();
}

interface CheckpointRequest {
    String getRoot();
}

// Keep the snapshot and its journal position together in one typed Protobuf message.
interface WorkflowCheckpoint {
    String getModel();
    int getVersion();
    String getRoot();
    String getCheckpoint();
    Long getSequence();
    @Contains Workflow getState();
}
