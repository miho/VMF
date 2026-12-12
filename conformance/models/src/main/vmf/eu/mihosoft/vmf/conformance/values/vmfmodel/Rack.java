package eu.mihosoft.vmf.conformance.values.vmfmodel;

import eu.mihosoft.vcollections.VMap;
import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.Id;
import eu.mihosoft.vmf.core.WireName;

import java.util.Set;

interface Rack {
    @Id String getCode();

    @WireName(value = "channels", format = WireName.JOURNAL)
    @Contains Meter[] getMeters();
}

@WireName(value = "meter-v1", format = WireName.JOURNAL)
interface Meter {
    @Id String getSerial();

    @WireName(value = "level_mm", format = WireName.JSON)
    @WireName(value = "reading", format = WireName.JOURNAL)
    double getLevelMm();
}

@WireName(value = "logging-meter", format = WireName.JOURNAL)
interface LoggingMeter extends Meter {
    String[] getNotes();
    Set<Integer> getFlags();
    VMap<String, Long> getCounts();
    VMap<Integer, String> getLabels();
    Meter getPeer();
}
