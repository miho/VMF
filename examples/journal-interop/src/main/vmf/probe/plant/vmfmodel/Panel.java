package probe.plant.vmfmodel;

import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.Id;
import eu.mihosoft.vmf.core.PortableJournal;
import eu.mihosoft.vmf.core.WireName;

@WireName(value = "gauge-record", format = WireName.JOURNAL)
interface Gauge {
    @Id String getId();

    @WireName(value = "level_mm", format = WireName.JSON)
    @WireName(value = "reading", format = WireName.JOURNAL)
    double getLevelMm();
}

@PortableJournal
interface Panel {
    @Id String getId();

    @Contains Gauge[] getGauges();
}
