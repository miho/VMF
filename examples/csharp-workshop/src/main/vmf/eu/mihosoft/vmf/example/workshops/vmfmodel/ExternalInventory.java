package eu.mihosoft.vmf.example.workshops.vmfmodel;

import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.Multiplicity;
import eu.mihosoft.vmf.core.WireName;

interface ExternalInventory {
    @WireName("warehouse_id")
    String getWarehouseId();

    @Contains
    @Multiplicity(kind = Multiplicity.Kind.ORDERED_SET)
    @WireName("stock_items")
    StockItem[] getItems();
}

interface StockItem {
    @WireName("part_no")
    String getSku();

    @WireName("available_qty")
    int getQuantity();

    boolean getActive();
}
