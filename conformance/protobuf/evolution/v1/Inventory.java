package demo.stock.vmfmodel;

import eu.mihosoft.vmf.core.*;

interface Inventory {
    @DefaultValue("7") int getCount();
    @Contains Item[] getItems();
    @DefaultValue("\"untitled\"") String getName();
    @DefaultValue("\"legacy\"") String getNote();
    int getPrice();
    Item getSelected();
}

@WireExtensible
interface Item {
    @Id String getId();
}
