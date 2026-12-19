package probe.plant.vmfmodel;

import eu.mihosoft.vmf.core.*;

// Keep the field number for snapshots and the stable key for recorded operations.
@WireName(value = "gauge-record", format = WireName.JOURNAL)
interface Gauge {
    @Id String getId();

    @WireTag(2)
    @WireName(value = "level_mm", format = WireName.JSON)
    @WireName(value = "reading", format = WireName.JOURNAL)
    double getHeightMm();
}

interface Panel {
    @Id String getId();
    @Contains Gauge[] getGauges();
    String getLocation();
}
