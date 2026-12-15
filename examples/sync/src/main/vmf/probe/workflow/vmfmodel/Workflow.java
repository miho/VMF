package probe.workflow.vmfmodel;

import eu.mihosoft.vmf.core.Contains;

interface Workflow {
    @Contains Activity[] getSteps();
}

interface Activity {
    String getCode();
    String getTitle();
    Activity getNext();
}
