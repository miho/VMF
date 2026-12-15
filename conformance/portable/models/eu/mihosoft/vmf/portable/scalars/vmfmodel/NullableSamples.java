package eu.mihosoft.vmf.portable.scalars.vmfmodel;

import eu.mihosoft.vmf.core.WireNullElements;

interface NullableSamples {
    @WireNullElements String[] getLabels();
    @WireNullElements Integer[] getSamples();
}
