package probe.stock.vmfmodel;

import eu.mihosoft.vmf.core.Container;
import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.Id;
import eu.mihosoft.vmf.core.Keyed;
import eu.mihosoft.vmf.core.Multiplicity;

// Exercise creation order, ownership, keyed containment and unique list permutations together.
interface Stock {
    @Id String getId();
    @Contains(opposite = "stock") Bin[] getBins();
}

interface Bin {
    @Id String getId();
    @Container(opposite = "bins") Stock getStock();
    @Contains(opposite = "bin") @Keyed(by = "sku") Item[] getItems();
    @Contains(opposite = "display") Item getFeatured();
    @Contains @Keyed(by = "target") Binding[] getBindings();
    @Multiplicity(kind = Multiplicity.Kind.ORDERED_SET) String[] getLabels();
    @Multiplicity(kind = Multiplicity.Kind.ORDERED_SET) Item[] getPicks();
}

interface Item {
    @Id String getId();
    String getSku();
    @Container(opposite = "items") Bin getBin();
    @Container(opposite = "featured") Bin getDisplay();
}

interface Binding {
    @Id String getId();
    Item getTarget();
}
