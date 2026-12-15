package probe.names.vmfmodel;

import eu.mihosoft.vmf.core.GetterOnly;
import eu.mihosoft.vmf.core.InterfaceOnly;

// Collide with the descriptor holder, its private catalog, and an escaped identifier.
@InterfaceOnly
interface Measurement<Properties> {
    Properties getReading();
}

interface Sample extends Measurement<Integer> {
    String getProperties();
    String get__vmfType();
    String getDefault();
    int getNew();
    String[] getSwitch();
}

@InterfaceOnly
interface KeywordRole {
    @GetterOnly String getDefault();
    @GetterOnly String get_default();
}
