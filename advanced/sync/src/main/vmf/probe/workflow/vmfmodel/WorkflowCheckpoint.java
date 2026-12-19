package probe.workflow.vmfmodel;

import eu.mihosoft.vmf.core.Contains;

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
