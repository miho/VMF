package demo.stock.vmfmodel;

import eu.mihosoft.vmf.core.*;

interface Inventory {
    @DefaultValue("true") boolean isActive();
    @DefaultValue("7") int getCount();
    @Contains Item[] getItems();
    @WireTag(3) @DefaultValue("\"display\"") String getLabel();
    // The old integer price and the removed note must both keep their numbers reserved.
    String getPrice();
    Item getSelected();
}

@WireExtensible
interface Item {
    @Id String getId();
}

interface Sensor extends Item {
    int getRange();
}
