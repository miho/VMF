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
